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

/** Lossless document boundary shared by the old instrument and the V2 provider. */
public final class HardpointDefinition {
    public static final String ID = "cdpHardpointId";
    public static final List<String> ARRAYS = List.of("redSpawns", "blueSpawns", "dynamicSpawns", "zones");
    private static final String EXIT = "matchEndTeleportPoint";
    private static final ThreadLocal<JsonObject> LEGACY_BASE = new ThreadLocal<>();

    private HardpointDefinition() {}

    public static final MapStorageRegistration.DefinitionPolicy POLICY = new MapStorageRegistration.DefinitionPolicy() {
        // The original 0.11.0b interface has no such method. Keep the same implementation loadable there.
        public boolean requireUnchangedBatchDefinition() { return true; }
        @Override public void accept(JsonObject definition) { MapData.read(definition); }
        @Override public void preserveExtensions(JsonObject previous, JsonObject encoded) {
            var baseline = LEGACY_BASE.get();
            if (baseline != null) {
                requireSame(baseline, previous);
                return;
            }
            // Auto-save and management own neither geometry nor private metadata.
            var expected = previous.deepCopy();
            expected.add("mapName", encoded.get("mapName"));
            if (encoded.has(EXIT)) {
                var exit = encoded.getAsJsonObject(EXIT);
                if (expected.has(EXIT)) {
                    var original = expected.getAsJsonObject(EXIT);
                    for (String key : original.keySet()) {
                        if (POINT_KEYS.contains(key)) continue;
                        if (!exit.has(key)) exit.add(key, original.get(key));
                        else if (!MapDefinitionComparison.compare(original.get(key), exit.get(key)).matches())
                            throw new IllegalStateException("Exit extension changed on disk");
                    }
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

    static void publishLegacy(MapData previous, Runnable write) {
        if (LEGACY_BASE.get() != null) throw new IllegalStateException("Nested legacy save");
        LEGACY_BASE.set(previous.document());
        try { write.run(); } finally { LEGACY_BASE.remove(); }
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

    /** Source and destination indices are captured by the original instrument, before mutation. */
    public record Change(String array, int from, int to) {}

    static MapData legacy(MapData before, MapData after, Change change) {
        var doc = before.document();
        String key = change.array();
        if (EXIT.equals(key)) {
            writeEnd(doc, after.matchEndTeleportPoint());
        } else {
            if (!ARRAYS.contains(key)) throw new IllegalArgumentException("Unknown layer");
            if (!key.equals("zones") && !doc.has("dynamicSpawns"))
                doc.add("dynamicSpawns", rows(doc, "dynamicSpawns", before.deployment()));
            var old = doc.getAsJsonArray(key);
            var target = after.document().getAsJsonArray(key);
            var order = new java.util.ArrayList<JsonElement>(old.asList());
            var row = change.from() < 0 ? new JsonObject() : order.remove(change.from()).getAsJsonObject();
            if (change.to() >= 0) {
                var replacement = target.get(change.to()).getAsJsonObject();
                if (key.equals("zones")) {
                    var area = row.has("area") ? row.getAsJsonObject("area") : new JsonObject();
                    area(area, after.zones().get(change.to()).area());
                    row.add("area", area);
                    row.add("name", replacement.get("name"));
                } else {
                    POINT_KEYS.forEach(row::remove);
                    replacement.entrySet().forEach(entry -> row.add(entry.getKey(), entry.getValue()));
                }
                order.add(change.to(), row);
            }
            var updated = new JsonArray();
            order.forEach(updated::add);
            doc.add(key, updated);
        }
        var result = MapData.read(doc);
        if (!result.deployment().equals(after.deployment())) throw new IllegalArgumentException("Invalid instrument edit");
        return result;
    }
}
