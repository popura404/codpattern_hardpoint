package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.management.EndTeleportService;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.management.MapMutationService;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.deploy.HardpointGameTests;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.hardpoint.storage.HardpointDefinition;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;

@GameTestHolder(HardpointAddon.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HardpointManagementGameTests {
    private static final String MODE = HardpointAddon.GAME_TYPE;
    private static final String EXIT = "matchEndTeleportPoint";

    private HardpointManagementGameTests() {}

    @GameTest(template = "empty", batch = "hardpoint_management", timeoutTicks = 180)
    public static void exitLifecycleAndRename(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var server = level.getServer();
        test.assertTrue(server instanceof GameTestServer, "Disposable GameTest world required");
        var home = test.absolutePos(BlockPos.ZERO).atY(level.getMaxBuildHeight() - 45);
        var admin = HardpointGameTests.player(level, "hp-operator", true);
        var online = HardpointGameTests.onlinePlayers(server.getPlayerList());
        online.put(admin.getUUID(), admin);
        admin.setPos(home.getX() + .5, home.getY(), home.getZ() + .5);
        level.addNewPlayer(admin);
        var failed = new ArrayList<String>();
        try {
            for (String change : List.of("add", "remove", "move")) {
                if (!managementConflict(admin, home, change)) failed.add("conflict-" + change);
            }
            if (!refresh(admin, home)) failed.add("exit-baseline");
            if (!failedWrite(admin, home)) failed.add("exit-write-failure");
            test.assertTrue(failed.isEmpty(), "Hardpoint management regressions " + failed);
            LogUtils.getLogger().info("PASS Hardpoint exit baseline, failed write, nine stale operations preserve external points");
            LogUtils.getLogger().info("PASS Hardpoint batch preserves baseline and bytes after move, clear and replacement");
        } finally {
            online.remove(admin.getUUID());
            level.removePlayerImmediately(admin, Entity.RemovalReason.DISCARDED);
        }
        test.succeed();
    }

    private static HardpointMap seed(ServerPlayer admin, BlockPos home, String suffix, boolean withExit) throws IOException {
        var room = RoomId.of(MODE, "hp-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 8));
        var dimension = admin.level().dimension();
        var point = new SpawnPointData(dimension, home, 37, 0);
        var doc = new HardpointStorage.MapData(1, MODE, room.mapName(), dimension.location(),
                new AreaData(home.offset(-2, -2, -2), home.offset(8, 4, 6)),
                withExit ? Optional.of(point) : Optional.empty(), List.of(), List.of(), Optional.of(List.of()), List.of()).document();
        if (withExit) doc.getAsJsonObject(EXIT).addProperty("oldPrivate", 17);
        doc.addProperty("rootPrivate", 42);
        var file = path(admin, room);
        Files.createDirectories(file.getParent());
        Files.writeString(file, doc.toString(), StandardOpenOption.CREATE_NEW);
        var core = FPSMCore.getInstance();
        core.getFPSMDataManager().readData();
        return (HardpointMap) core.getMapByTypeWithName(MODE, room.mapName()).orElseThrow();
    }

    private static Path path(ServerPlayer admin, RoomId room) {
        return ServerMapStorage.get(admin.server).paths().map(MODE, room.mapName()).resolve("map.json");
    }

    private static JsonObject read(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    private static String revision(ServerPlayer admin, RoomId room) {
        return MapManagementService.detail(admin.server, room).orElseThrow().revision();
    }

    private static boolean managementConflict(ServerPlayer admin, BlockPos home, String change) throws IOException {
        var map = seed(admin, home, change, !change.equals("add"));
        var cached = map.originalDefinition();
        var room = map.roomId();
        var file = path(admin, room);
        var before = Files.readString(file);
        var original = revision(admin, room);
        var external = read(file);
        if (change.equals("remove")) {
            external.remove(EXIT);
        } else {
            var next = HardpointDefinition.encodePoint(new SpawnPointData(admin.level().dimension(), home.east(2), 37, 0));
            if (change.equals("move")) next.addProperty("oldPrivate", 17);
            external.add(EXIT, next);
        }
        var modified = external.toString();
        Files.writeString(file, modified);
        var fresh = revision(admin, room);
        var destination = RoomId.of(MODE, room.mapName() + "-new");
        var output = path(admin, destination);
        var renamed = MapMutationService.rename(admin.server, room, fresh, destination.mapName());
        boolean preserved = Files.exists(file) && Files.readString(file).equals(modified);
        boolean target = Files.exists(output);
        LogUtils.getLogger().info("Hardpoint external exit {} revisionChanged={} result={} preserved={} target={} external={} renamed={}",
                change, !original.equals(fresh), renamed.outcome(), preserved, target, external.get(EXIT),
                target ? read(output).get(EXIT) : null);
        if (original.equals(fresh) || renamed.outcome() != MapMutationService.Outcome.STALE || !preserved || target
                || FPSMCore.getInstance().getMapByTypeWithName(MODE, room.mapName()).orElseThrow() != map
                || MapManagementService.isRegistered(admin.server, destination)) return false;
        var saved = EndTeleportService.save(admin, room, revision(admin, room),
                new SpawnPointData(admin.level().dimension(), home.east(), 44, 0));
        boolean afterSave = modified.equals(Files.readString(file)) && cached == map.originalDefinition()
                && map.matchEndTeleportPoint().equals(cached.matchEndTeleportPoint());
        // Even CLEAR of a runtime-empty point must detect a point added on disk.
        var cleared = EndTeleportService.clear(admin, room, revision(admin, room));
        boolean afterClear = modified.equals(Files.readString(file)) && cached == map.originalDefinition()
                && map.matchEndTeleportPoint().equals(cached.matchEndTeleportPoint());
        LogUtils.getLogger().info("Hardpoint external exit {} save={} clear={} preserved={} cached={}", change,
                saved.code(), cleared.code(), afterSave && afterClear, cached == map.originalDefinition());
        if (afterSave && afterClear) Files.writeString(file, before);
        return saved.code().equals("stale") && cleared.code().equals("stale") && afterSave && afterClear;
    }

    private static boolean refresh(ServerPlayer admin, BlockPos home) throws IOException {
        var map = seed(admin, home, "refresh", true);
        var room = map.roomId();
        var file = path(admin, room);
        var moved = EndTeleportService.save(admin, room, revision(admin, room),
                new SpawnPointData(admin.level().dimension(), home.east(2), 18, 0));
        var updated = read(file);
        boolean retained = moved.code().equals("saved") && updated.getAsJsonObject(EXIT).get("oldPrivate").getAsInt() == 17
                && updated.equals(map.originalDefinition().document()) && stableBatch(map, file);
        var clear = EndTeleportService.clear(admin, room, revision(admin, room));
        boolean clean = !read(file).has(EXIT) && !map.originalDefinition().document().has(EXIT)
                && map.matchEndTeleportPoint().isEmpty() && stableBatch(map, file);
        var saved = EndTeleportService.save(admin, room, revision(admin, room),
                new SpawnPointData(admin.level().dimension(), home.east(), 44, 0));
        var doc = read(file);
        LogUtils.getLogger().info("Hardpoint exit lifecycle clear={} cachedClear={} save={} exit={}",
                clear.code(), clean, saved.code(), doc.get(EXIT));
        return retained && clear.code().equals("saved") && clean && saved.code().equals("saved")
                && !doc.getAsJsonObject(EXIT).has("oldPrivate") && doc.get("rootPrivate").getAsInt() == 42
                && map.originalDefinition().document().equals(doc) && HardpointStorage.INSTANCE.captureDefinition(map).equals(doc)
                && map.matchEndTeleportPoint().orElseThrow().getPosition().equals(home.east()) && stableBatch(map, file);
    }

    private static boolean stableBatch(HardpointMap map, Path file) throws IOException {
        var baseline = map.originalDefinition();
        var bytes = Files.readAllBytes(file);
        var report = FPSMCore.getInstance().getFPSMDataManager().saveAll();
        return report.failures().isEmpty() && report.savedMaps() > 0 && map.originalDefinition() == baseline
                && baseline.matchEndTeleportPoint().equals(map.matchEndTeleportPoint())
                && Arrays.equals(bytes, Files.readAllBytes(file));
    }

    private static boolean failedWrite(ServerPlayer admin, BlockPos home) throws IOException {
        var map = seed(admin, home, "failure", true);
        var original = map.originalDefinition();
        var file = path(admin, map.roomId());
        var before = Files.readString(file);
        var external = read(file);
        external.addProperty("rootPrivate", 43);
        Files.writeString(file, external.toString());
        try {
            map.setMatchEndTeleportPoint(null);
            try {
                HardpointStorage.INSTANCE.save(map, FPSMCore.getInstance().getFPSMDataManager());
                return false;
            } catch (IllegalStateException expected) {
                return map.originalDefinition() == original && Files.readString(file).equals(external.toString())
                        && original.document().getAsJsonObject(EXIT).get("oldPrivate").getAsInt() == 17;
            }
        } finally {
            map.setMatchEndTeleportPoint(original.matchEndTeleportPoint().orElseThrow());
            Files.writeString(file, before);
        }
    }
}
