package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.DeploymentSessionService;
import com.cdp.codpattern.app.match.deployment.ToolSource;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Edit;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Key;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.deploy.HardpointGameTests;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.hardpoint.storage.*;
import com.cdp.codpattern.network.map.DeploymentCommands;
import com.cdp.codpattern.network.map.DeploymentDeltaWire;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;

import static com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action.*;
import static com.cdp.codpattern.hardpoint.v2.HardpointDeploymentGameTests.*;

/** Native historical layouts installed only in a disposable test world. Resume never creates missing maps. */
@GameTestHolder(HardpointAddon.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HardpointLegacyGameTests {
    private static final String MODE = HardpointAddon.GAME_TYPE;
    private static final String STAGE = System.getProperty("hardpoint.test.stage", "full");
    private static final String EXIT = "matchEndTeleportPoint";

    private HardpointLegacyGameTests() {}

    @GameTest(template = "empty", batch = "hardpoint_legacy", timeoutTicks = 200)
    public static void historicalLayouts(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var server = level.getServer();
        test.assertTrue(server instanceof GameTestServer && Set.of("full", "edit", "resume").contains(STAGE),
                "Isolated fixture with a valid stage required");
        var home = test.absolutePos(BlockPos.ZERO).atY(level.getMaxBuildHeight() - 66);
        var online = HardpointGameTests.onlinePlayers(server.getPlayerList());
        var identity = Path.of("hp-history.owner");
        if (!STAGE.equals("resume")) Files.writeString(identity, UUID.randomUUID().toString(), StandardOpenOption.CREATE_NEW);
        var admin = HardpointGameTests.player(level,
                new GameProfile(UUID.fromString(Files.readString(identity)), "hp-history"), () -> true);
        admin.setPos(home.getX() + .5, home.getY(), home.getZ() + .5);
        online.put(admin.getUUID(), admin);
        level.addNewPlayer(admin);
        var sequence = test.startSequence();
        for (boolean omitted : List.of(true, false)) {
            var room = RoomId.of(MODE, omitted ? "hp-old-omitted" : "hp-old-empty");
            var file = ServerMapStorage.get(server).paths().map(MODE, room.mapName()).resolve("map.json");
            var copy = Path.of(room.mapName() + ".expected.json");
            if (!STAGE.equals("resume")) {
                for (int x = 0; x < 8; x++) {
                    level.setBlockAndUpdate(home.offset(x, -1, 0), Blocks.STONE.defaultBlockState());
                }
                Files.createDirectories(file.getParent());
                Files.writeString(file, fixture(admin, room, home, omitted).toString(), StandardOpenOption.CREATE_NEW);
                FPSMCore.getInstance().getFPSMDataManager().readData();
            }
            sequence.thenExecuteAfter(21, () -> {
                try {
                    if (!STAGE.equals("resume")) {
                        change(test, admin, room, file, omitted);
                        Files.writeString(copy, Files.readString(file), StandardOpenOption.CREATE_NEW);
                    }
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            sequence.thenExecuteAfter(21, () -> {
                try {
                    verify(test, admin, room, file, copy, omitted);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
        }
        sequence.thenExecuteAfter(21, () -> {
            var manager = FPSMCore.getInstance().getFPSMDataManager();
            var report = manager.saveAll();
            test.assertTrue(report.failures().isEmpty() && report.savedMaps() >= 2, "Bulk save failed " + report);
            for (var name : List.of("hp-old-omitted", "hp-old-empty")) {
                try {
                    var file = ServerMapStorage.get(server).paths().map(MODE, name).resolve("map.json");
                    test.assertTrue(Files.mismatch(file, Path.of(name + ".expected.json")) == -1, "Bulk save rewrote " + name);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            DeploymentSessionService.logout(new PlayerEvent.PlayerLoggedOutEvent(admin));
            online.remove(admin.getUUID());
            level.removePlayerImmediately(admin, Entity.RemovalReason.DISCARDED);
            com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint legacy stage=" + STAGE
                    + " maps=2 dynamic missing vs [], independent IDs, private fields, root, exit, batch bytes, durable receipts");
            test.succeed();
        });
    }

    private static JsonObject fixture(ServerPlayer admin, RoomId room, BlockPos home, boolean omitted) {
        var dimension = admin.level().dimension();
        var a = home.offset(1, 0, 0);
        var b = home.offset(2, 0, 0);
        var footprint = new AreaData(home.offset(5, -1, 0), home.offset(6, -1, 0));
        var doc = new HardpointStorage.MapData(1, MODE, room.mapName(), dimension.location(),
                new AreaData(home.offset(-1, -1, -1), home.offset(8, 4, 5)),
                Optional.of(new SpawnPointData(dimension, home, 37, 0)),
                List.of(new SpawnPointData(dimension, a, 719, -3)), List.of(new SpawnPointData(dimension, b, 160, 0)),
                Optional.of(List.of()), List.of(new HardpointZone("One", footprint),
                new HardpointZone("Two", footprint))).document();
        doc.addProperty("external", 9007199254740995L);
        doc.getAsJsonObject(EXIT).addProperty("extension", true);
        doc.getAsJsonObject("areaData").addProperty("opaque", "bounds");
        doc.getAsJsonArray("redSpawns").get(0).getAsJsonObject().addProperty("private", 17);
        doc.getAsJsonArray("blueSpawns").get(0).getAsJsonObject().addProperty("private", 19);
        int n = 0;
        for (var z : doc.getAsJsonArray("zones")) {
            var row = z.getAsJsonObject();
            row.addProperty(HardpointDefinition.ID, "zone-" + n);
            row.getAsJsonObject("area").addProperty("extra", "area-" + n++);
        }
        if (omitted) doc.remove("dynamicSpawns");
        return doc;
    }

    private static void change(GameTestHelper test, ServerPlayer admin, RoomId room, Path file, boolean omitted)
            throws IOException {
        var raw = Files.readString(file);
        var source = com.google.gson.JsonParser.parseString(raw).getAsJsonObject();
        test.assertTrue(source.has("dynamicSpawns") != omitted, "Wrong legacy fixture shape");
        try (var client = open(test, admin, ToolSource.KEY)) {
            var view = client.read(room);
            test.assertTrue(raw.equals(Files.readString(file)), "Browsing changed native bytes");
            var red = view.elements().get(0);
            var pos = red.anchors().get("pos").east(2);
            var moved = new Element(red.id(), "initial", "red", Map.of("pos", pos), red.yaw(), red.pitch(), red.fields());
            var shared = view.elements().stream().filter(e -> e.layer().equals("dynamic")).toList();
            var second = view.elements().stream().filter(e -> e.id().equals("zone-1")).findFirst().orElseThrow();
            var renamed = new Element(second.id(), "zone", "global", second.anchors(), 0, 0, Map.of("name", List.of("Moved")));
            var zones = DESCRIPTOR.layer("zone");
            var edits = List.of(Edit.put(MOVE, DESCRIPTOR.layer("initial"), moved,
                            Map.of("pos", trace(test, pos.below()))),
                    Edit.put(EDIT, zones, renamed, Map.of()),
                    new Edit(REORDER, Key.of(zones, renamed), null, "zone-0", -1, Map.of(), Map.of()));
            var operation = UUID.randomUUID();
            var next = commit(test, client, view, edits, "", operation);
            Files.write(Path.of(room.mapName() + ".receipt"),
                    List.of(operation.toString(), DeploymentCommands.digest(delta(view, edits)), next.revision()),
                    StandardOpenOption.CREATE_NEW);
            test.assertTrue(next.elements().contains(moved) && next.elements().contains(renamed)
                            && next.elements().stream().filter(e -> e.layer().equals("dynamic")).toList().equals(shared),
                    "Legacy move changed the derived shared pool");
            var after = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            for (var field : List.of("blueSpawns", "areaData", "external", EXIT))
                test.assertTrue(source.get(field).toString().equals(after.get(field).toString()), "Changed " + field);
            if (omitted) {
                var before = Files.readString(file);
                try {
                    var rotated = new Element(red.id(), "initial", "red", moved.anchors(), 42, 0, Map.of());
                    var delta = delta(next, List.of(Edit.put(ROTATE, DESCRIPTOR.layer("initial"), rotated, Map.of())));
                    var op = UUID.randomUUID();
                    var seq = client.submit("save", op, DeploymentDeltaWire.encode(delta));
                    test.assertTrue(client.receipt(op, seq).error().equals("queued"), "External edit race not queued");
                    after.getAsJsonObject(EXIT).addProperty("outside", 42);
                    Files.writeString(file, after.toString());
                    client.flush();
                    var rejection = client.receipt(op, seq);
                    test.assertTrue(Set.of("stale", "source_conflict").contains(rejection.error())
                                    && Files.readString(file).equals(after.toString()),
                            "Queued edit overwrote external changes " + rejection);
                    com.mojang.logging.LogUtils.getLogger().info(
                            "PASS Hardpoint external conflict {}. Next bulk save must report a conflict.", rejection.error());
                    var report = FPSMCore.getInstance().getFPSMDataManager().saveAll();
                    test.assertTrue(report.failures().size() == 1
                                    && report.failures().stream().anyMatch(f -> f.mode().equals(MODE) && f.map().equals(room.mapName()))
                                    && Files.readString(file).equals(after.toString()),
                            "Bulk writer concealed or overwrote an external exit edit");
                    com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint expected bulk conflict, preserved external bytes");
                } finally {
                    Files.writeString(file, before);
                }
            }
        }
    }

    private static void verify(GameTestHelper test, ServerPlayer admin, RoomId room, Path file, Path copy,
                               boolean omitted) throws IOException {
        test.assertTrue(Files.mismatch(file, copy) == -1, "Historical definition differs from saved bytes");
        var map = (HardpointMap) FPSMCore.getInstance().getMapByTypeWithName(MODE, room.mapName()).orElseThrow();
        var doc = HardpointStorage.INSTANCE.captureDefinition(map);
        HardpointDefinition.requireSame(com.google.gson.JsonParser.parseString(Files.readString(copy)).getAsJsonObject(), doc);
        var shared = doc.getAsJsonArray("dynamicSpawns");
        var red = doc.getAsJsonArray("redSpawns").get(0).getAsJsonObject();
        var first = doc.getAsJsonArray("zones").get(0).getAsJsonObject();
        test.assertTrue(red.get("private").getAsInt() == 17 && red.get("Yaw").getAsInt() == 719
                        && first.get(HardpointDefinition.ID).getAsString().equals("zone-1")
                        && first.getAsJsonObject("area").get("extra").getAsString().equals("area-1")
                        && map.deployment().zones().get(0).name().equals("Moved")
                        && shared.size() == (omitted ? 2 : 0), "Unexpected native projection");
        if (omitted) {
            var derived = shared.get(0).getAsJsonObject();
            test.assertTrue(!derived.has("private") && derived.get("Yaw").getAsInt() == 719
                            && !derived.get(HardpointDefinition.ID).equals(red.get(HardpointDefinition.ID))
                            && map.deployment().dynamicSpawns().get(0).getPosition().east(2)
                            .equals(map.deployment().redSpawns().get(0).getPosition()), "Wrong pre-edit copy");
        }
        try (var client = open(test, admin, ToolSource.OFF_HAND)) {
            var expected = Files.readAllLines(Path.of(room.mapName() + ".receipt"));
            var op = UUID.fromString(expected.get(0));
            var receipt = client.status(room, op, expected.get(1), false);
            test.assertTrue(receipt.success() && receipt.room().equals(room) && receipt.revision().equals(expected.get(2)),
                    "Durable receipt not recoverable " + receipt);
            var view = client.read(room);
            test.assertTrue(view.elements().equals(HardpointProvider.elements(HardpointStorage.MapData.read(doc), view.revision())),
                    "Reopened snapshot differs from native projection");
        }
    }
}
