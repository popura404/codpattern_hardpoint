package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentValidator.Purpose;
import com.cdp.codpattern.app.match.deployment.api.DeploymentWriter.*;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.app.match.persistence.MapDefinitionCodec;
import com.cdp.codpattern.hardpoint.storage.HardpointDefinition;
import com.cdp.codpattern.hardpoint.storage.HardpointLegacyBatchTest;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage.MapData;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;

import java.util.*;

public final class HardpointDefinitionTest {
    private static final String REV = "r1";
    private static final HardpointEdit EDIT = HardpointEdit.INSTANCE;

    private static JsonObject legacy() {
        return JsonParser.parseString("""
                {
                  "schemaVersion":1, "gameType":"hardpoint", "mapName":"test", "levelName":"minecraft:overworld",
                  "areaData":{"Position1":[80,80,80],"Position2":[0,60,0],"nested":[1,2]},
                  "matchEndTeleportPoint":{"Dimension":"minecraft:the_nether","Position":[1,32,3],"Yaw":17,"secret":42},
                  "redSpawns":[{"Position":[1,64,1],"Dimension":"minecraft:overworld","Yaw":719,"hidden":42}],
                  "blueSpawns":[{"Position":[2,64,1],"Dimension":"minecraft:overworld","Yaw":180}],
                  "zones":[
                    {"name":"A","area":{"Position1":[6,64,6],"Position2":[5,64,5],"custom":"X"},"foreign":12},
                    {"name":"B","area":{"Position1":[6,64,6],"Position2":[5,64,5],"custom":"Y"},"foreign":13}
                  ], "future":{"nested":[{"flags":9007199254740993}]}
                }
                """).getAsJsonObject();
    }

    private static Base base(JsonObject source) {
        return new Base(RoomId.of("hardpoint", "test"), REV, "minecraft:overworld", source, source.deepCopy(),
                HardpointProvider.elements(MapData.read(source), REV));
    }

    private static Candidate result(List<Element> list, String layer, String scope) {
        return new Candidate(new BlockPos(80,80,80), new BlockPos(0,60,0), list,
                Set.of(layer), Set.of(), Set.of(new ScopeKey(layer, scope)), Map.of());
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        // This is a standalone JVM codec fixture. Forge bootstraps the real registries in GameTest.
        net.minecraft.SharedConstants.tryDetectVersion();
        var flag = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        flag.setBoolean(null, true);
        require(!net.minecraft.core.registries.BuiltInRegistries.REGISTRY.keySet().isEmpty(), "registries");
        var source = legacy();
        HardpointLegacyBatchTest.verify(source);
        var read = MapData.read(source);
        require(read.deployment().dynamicSpawns().size() == 2, "missing supplies shared points");
        require(read.zones().get(0).contains(new BlockPos(6, 65, 6)), "same height includes feet");
        require(!read.zones().get(0).contains(new BlockPos(6, 66, 6)), "flat zone excludes next layer");
        var original = MapDefinitionCodec.encode(MapData.CODEC, read);
        HardpointDefinition.requireSame(source, original);
        var empty = source.deepCopy();
        empty.add("dynamicSpawns", new JsonArray());
        require(MapData.read(empty).deployment().dynamicSpawns().isEmpty(), "explicit empty remains empty");
        var old = base(source);
        var rows = new ArrayList<>(old.elements());
        Collections.swap(rows, 4, 5);
        var b = rows.get(4);
        rows.set(4, new Element(b.id(), b.layer(), b.scope(), b.anchors(), 0, 0, Map.of("name", List.of("C"))));
        var reorder = result(rows, "zone", "global");
        var prepared = EDIT.prepare(old, reorder);
        require(EDIT.validate(prepared, reorder, Purpose.SAVE).isEmpty(), "valid order");
        require(EDIT.validate(prepared, reorder, Purpose.START).isEmpty(), "configured");
        var updated = prepared.persisted();
        var first = updated.getAsJsonArray("zones").get(0).getAsJsonObject();
        require(first.get("name").getAsString().equals("C") && first.get("foreign").getAsInt() == 13
                && first.getAsJsonObject("area").get("custom").getAsString().equals("Y"), "same corner identity");
        require(!updated.has("dynamicSpawns"), "untouched legacy omission");
        require(HardpointProvider.elements(MapData.read(updated), "r2").get(4).id().equals(b.id()), "ID across revisions");
        HardpointDefinition.requireSame(source, original);
        var renamed = MapDefinitionCodec.withName(updated, "other");
        HardpointDefinition.POLICY.preserveExtensions(updated, renamed);
        HardpointDefinition.requireSame(renamed, MapDefinitionCodec.encode(MapData.CODEC, MapData.read(renamed)));
        require(updated.get("future").toString().contains("9007199254740993"), "opaque large integer");
        var shortBox = new Candidate(new BlockPos(80,64,80), reorder.second(), rows, Set.of(), Set.of());
        require(!EDIT.validate(prepared, shortBox, Purpose.SAVE).isEmpty(), "flat upper boundary");
        rows.set(4, new Element(b.id(), b.layer(), b.scope(), b.anchors(), 0, 0, Map.of("name", List.of("a"))));
        var duplicate = result(rows, "zone", "global");
        require(EDIT.validate(EDIT.prepare(old, duplicate), duplicate, Purpose.SAVE).stream()
                .anyMatch(issue -> issue.code().equals("duplicate_name") && !issue.element().isEmpty()), "duplicate names");
        rows = new ArrayList<>(old.elements());
        var oldRed = rows.get(0);
        rows.set(0, new Element(oldRed.id(), oldRed.layer(), oldRed.scope(), Map.of("pos", new BlockPos(5,64,5)),
                oldRed.yaw(), 0, Map.of()));
        var move = result(rows, "initial", "red");
        var moved = EDIT.prepare(old, move).persisted();
        var red = moved.getAsJsonArray("redSpawns").get(0).getAsJsonObject();
        require(red.get("hidden").getAsInt() == 42 && red.get("Yaw").getAsInt() == 719, "opaque point, original yaw");
        require(MapData.read(moved).deployment().dynamicSpawns().get(0).getPosition().getX() == 1, "stable shared default");
        var clear = result(old.elements().stream().filter(e -> !e.layer().equals("dynamic")).toList(), "dynamic", "shared");
        var cleared = EDIT.prepare(old, clear);
        require(cleared.persisted().getAsJsonArray("dynamicSpawns").size() == 0, "shared clear");
        require(EDIT.validate(cleared, clear, Purpose.SAVE).isEmpty()
                && !EDIT.validate(cleared, clear, Purpose.START).isEmpty(), "draft vs start");
        var malformed = source.deepCopy();
        malformed.getAsJsonArray("redSpawns").get(0).getAsJsonObject().addProperty("Pitch", "bad");
        rejects(() -> MapData.read(malformed));
        rejects(() -> HardpointDefinition.POLICY.preserveExtensions(source, updated));
        rejects(() -> EDIT.prepare(new Base(old.room(), REV, old.dimension(), source, empty, old.elements()), reorder));
        System.out.println("Hardpoint definition: legacy/empty, reorder, IDs, unknown fields, safe drafts and conflicts passed");
        measure();
    }

    private static void measure() {
        var source = legacy();
        for (String name : HardpointDefinition.ARRAYS) {
            var rows = new JsonArray();
            int limit = name.equals("dynamicSpawns") ? 128 : 64;
            for (int i=0; i<limit; i++) {
                if (name.equals("zones")) {
                    var zone = source.getAsJsonArray("zones").get(0).deepCopy().getAsJsonObject();
                    zone.addProperty("name", "Zone" + i);
                    rows.add(zone);
                } else {
                    var point = new JsonObject();
                    point.addProperty("Dimension", "minecraft:overworld");
                    point.addProperty("Yaw", i);
                    var pos = new JsonArray();
                    pos.add(i % 64);
                    pos.add(64);
                    pos.add((name.equals("redSpawns") ? 2 : 3) + i / 64);
                    point.add("Position", pos);
                    rows.add(point);
                }
            }
            source.add(name, rows);
        }
        var baseline = base(source);
        var work = new ArrayList<>(baseline.elements());
        require(work.size() == 320, "maximum workload");
        Collections.reverse(work.subList(256,320));
        var delta = result(work, "zone", "global");
        for (int run=1; run<=3; run++) {
            long[] samples = new long[100];
            for (int i=-20; i<samples.length; i++) {
                long start = System.nanoTime();
                var prepared = EDIT.prepare(baseline, delta);
                require(EDIT.validate(prepared, delta, Purpose.SAVE).isEmpty()
                        && EDIT.validate(prepared, delta, Purpose.START).isEmpty(), "maximum");
                if (i>=0) samples[i] = (System.nanoTime()-start)/1000;
            }
            System.out.println("Hardpoint CPU us samples " + run + " " + Arrays.toString(samples));
            Arrays.sort(samples);
            System.out.printf("Hardpoint CPU us run %d, 320 elements prepare+validate, n=100 p50=%d p95=%d p99=%d max=%d%n",
                    run, samples[49], samples[94], samples[98], samples[99]);
        }
        source.getAsJsonArray("dynamicSpawns").add(new JsonObject());
        rejects(() -> MapData.read(source));
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
    private static void rejects(Runnable action) {
        try { action.run(); } catch (RuntimeException expected) { return; }
        throw new AssertionError("Expected rejection");
    }
}
