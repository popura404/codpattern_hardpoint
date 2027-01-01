package com.cdp.codpattern.hardpoint.storage;

import com.cdp.codpattern.app.match.management.MapDefinitionComparison;
import com.cdp.codpattern.config.storage.MapStorageRegistration;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage.MapData;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointKind;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Keeps the native document intact across deployment, management and bulk checks. */
public final class HardpointDefinition {
    public static final String ID = "cdpHardpointId";
    public static final List<String> ARRAYS = List.of("redSpawns", "blueSpawns", "dynamicSpawns", "zones");
    private static final String EXIT = "matchEndTeleportPoint";
    private HardpointDefinition() {}

    public static final MapStorageRegistration.DefinitionPolicy POLICY = new MapStorageRegistration.DefinitionPolicy() {
        @Override public boolean requireUnchangedBatchDefinition() { return true; }
        @Override public void accept(JsonObject definition) { MapData.read(definition); }
        @Override public void preserveExtensions(JsonObject previous, JsonObject encoded) {
            // Auto-save and management own neither geometry nor private metadata.
            var expected = previous.deepCopy();
            expected.add("mapName", encoded.get("mapName"));
            if (encoded.has(EXIT)) {
                var exit = encoded.getAsJsonObject(EXIT);
                if (expected.has(EXIT)) {
                    // writeEnd preserves the loaded extensions. Merging an extra disk key here
                    // would hide an external change from the host's batch comparison.
                    var original = expected.getAsJsonObject(EXIT);
                    var proposed = exit.deepCopy();
                    POINT_KEYS.forEach(original::remove);
                    POINT_KEYS.forEach(proposed::remove);
                    requireSame(original, proposed);
                }
                expected.add(EXIT, exit);
            } else expected.remove(EXIT);
            requireSame(expected, encoded);
        }
    };

    private static final List<String> POINT_KEYS = List.of("Dimension", "Position", "Kind", "Yaw", "Pitch");

    public static void requireSame(JsonObject expected, JsonObject actual) {
        if (!MapDefinitionComparison.compare(expected, actual).matches())
            throw new IllegalStateException("Hardpoint source changed on disk");
    }

    // DFU optional fields silently default on malformed values. Validate present fields first.
    static void check(JsonObject data) {
        if (integer(data.get("schemaVersion")) != 1) throw new IllegalArgumentException("Hardpoint schema");
        box(data.getAsJsonObject("areaData"));
        if (data.has(EXIT)) point(data.getAsJsonObject(EXIT));
        var ids = new HashSet<String>();
        for (String key : ARRAYS) {
            if (key.equals("dynamicSpawns") && !data.has(key)) continue;
            var list = data.getAsJsonArray(key);
            if (list == null || list.size() > (key.equals("dynamicSpawns") ? 128 : 64))
                throw new IllegalArgumentException("Missing or oversized " + key);
            for (var item : list) {
                var row = item.getAsJsonObject();
                if (row.has(ID)) {
                    String id = string(row.get(ID));
                    if (id.isBlank() || id.length() > 128 || !ids.add(id))
                        throw new IllegalArgumentException("Invalid Hardpoint identity");
                }
                if (key.equals("zones")) {
                    string(row.get("name"));
                    box(row.getAsJsonObject("area"));
                } else point(row);
            }
        }
    }

    private static String string(JsonElement e) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Expected string");
        return e.getAsString();
    }

    private static int integer(JsonElement e) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Non-numeric coordinate");
        return e.getAsBigDecimal().intValueExact();
    }

    private static void position(JsonArray values) {
        if (values == null || values.size() != 3) throw new IllegalArgumentException("Invalid position");
        values.forEach(HardpointDefinition::integer);
    }

    private static void box(JsonObject data) {
        position(data.getAsJsonArray("Position1"));
        position(data.getAsJsonArray("Position2"));
    }

    private static void point(JsonObject point) {
        ResourceLocation.parse(string(point.get("Dimension")));
        if (point.has("Position")) position(point.getAsJsonArray("Position"));
        for (String key : List.of("Yaw", "Pitch")) {
            if (key.equals("Pitch") && !point.has(key)) continue;
            var value = point.get(key);
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                    || !Float.isFinite(value.getAsFloat())) throw new IllegalArgumentException("Invalid " + key);
        }
        if (point.has("Kind"))
            SpawnPointKind.valueOf(string(point.get("Kind")).trim().toUpperCase(Locale.ROOT));
    }

    public static void area(JsonObject box, AreaData area) {
        box.add("Position1", BlockPos.CODEC.encodeStart(JsonOps.INSTANCE, area.pos1()).result().orElseThrow());
        box.add("Position2", BlockPos.CODEC.encodeStart(JsonOps.INSTANCE, area.pos2()).result().orElseThrow());
    }

    static void writeEnd(JsonObject document, Optional<SpawnPointData> exit) {
        if (exit.isEmpty()) {
            document.remove(EXIT);
            return;
        }
        var row = document.has(EXIT) ? document.getAsJsonObject(EXIT) : new JsonObject();
        POINT_KEYS.forEach(row::remove);
        encodePoint(exit.get()).entrySet().forEach(entry -> row.add(entry.getKey(), entry.getValue()));
        document.add(EXIT, row);
    }

    public static JsonObject encodePoint(SpawnPointData value) {
        return SpawnPointData.CODEC.encodeStart(JsonOps.INSTANCE, value).result().orElseThrow().getAsJsonObject();
    }

    public static JsonArray rows(JsonObject document, String key, HardpointDeployment deployment) {
        if (document.has(key)) return document.getAsJsonArray(key);
        if (!"dynamicSpawns".equals(key)) throw new IllegalArgumentException("Missing " + key);
        // Freeze the old default only on editing a contributing spawn array. No private
        // metadata or persistent ID from a team spawn belongs to a derived shared point.
        var result = new JsonArray();
        deployment.dynamicSpawns().forEach(point -> result.add(encodePoint(point)));
        return result;
    }
}
