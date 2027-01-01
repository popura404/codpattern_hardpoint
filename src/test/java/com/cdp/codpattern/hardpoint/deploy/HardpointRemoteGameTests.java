package com.cdp.codpattern.hardpoint.deploy;

import com.cdp.codpattern.app.match.deployment.DeploymentPicking;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.app.match.runtime.termination.ForceEndCoordinator;
import com.cdp.codpattern.app.match.runtime.termination.RoomTerminationService;
import com.cdp.codpattern.app.match.service.ModeRoomInteractionService;
import com.cdp.codpattern.config.backpack.BackpackConfigRepository;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.hardpoint.storage.HardpointDeployment;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage;
import com.cdp.codpattern.hardpoint.storage.HardpointZone;
import com.cdp.codpattern.hardpoint.v2.HardpointProvider;
import com.mojang.logging.LogUtils;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;

@GameTestHolder(HardpointAddon.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HardpointRemoteGameTests {
    private static final RoomId ROOM = RoomId.of(HardpointAddon.GAME_TYPE, "hp-remote-vote");
    private static final String STAGE = System.getProperty("hardpoint.test.stage", "full");

    private HardpointRemoteGameTests() {}

    @GameTest(template = "empty", batch = "hardpoint_remote", timeoutTicks = 240)
    public static void voteFromLobby(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var server = level.getServer();
        test.assertTrue(server instanceof GameTestServer, "Isolated GameTest world required");
        var lobby = test.absolutePos(BlockPos.ZERO).atY(level.getMaxBuildHeight() - 45);
        var arena = new BlockPos(1028, lobby.getY(), 1028);
        var shared = arena.east(16);
        var core = FPSMCore.getInstance();
        if (!"resume".equals(STAGE)) seed(level, arena, shared);
        var map = (HardpointMap) core.getMapByTypeWithName(ROOM.gameType(), ROOM.mapName()).orElseThrow();
        boolean cold = !loaded(level, arena);
        if ("resume".equals(STAGE)) test.assertTrue(cold && !loaded(level, shared),
                "The restarted initial and shared chunks must begin unloaded");
        var revision = MapManagementService.detail(server, ROOM).orElseThrow().revision();
        var summary = MapManagementService.deploymentSummary(server, ROOM, revision);
        test.assertTrue("ready".equals(summary.status()) && summary.counts().size() == 4,
                "Remote deployment summary reflects complete geometry");
        if (cold) {
            var provider = HardpointProvider.INSTANCE;
            test.assertTrue(!loaded(level, arena) && !loaded(level, shared)
                    && "unloaded".equals(DeploymentPicking.standing(level, arena, map.getMapArea()))
                    && "unloaded".equals(provider.picking().check(level, provider.descriptor().layer("initial"), "pos", arena, null))
                    && "unloaded".equals(provider.picking().check(level, provider.descriptor().layer("dynamic"), "pos", shared, null))
                    && !loaded(level, arena) && !loaded(level, shared),
                    "Editing and summary must not load either destination chunk");
        }

        var red = HardpointGameTests.player(level, "hp-distant-red", true);
        var blue = HardpointGameTests.player(level, "hp-distant-blue", false);
        var players = List.of(red, blue);
        var online = HardpointGameTests.onlinePlayers(server.getPlayerList());
        try {
            for (var player : players) {
                var pos = player == red ? lobby : lobby.south();
                platform(level, pos);
                player.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
                online.put(player.getUUID(), player);
                level.addNewPlayer(player);
                player.setRespawnPosition(level.dimension(), pos, 0, true, false);
                HardpointGameTests.equip(player);
                test.assertTrue(ModeRoomInteractionService.joinRoom(player, ROOM.encode(), player == red ? "red" : "blue").success()
                        && map.roomHandle().readyPort().orElseThrow().setPlayerReady(player, true), "Ready from a distant lobby");
            }
            BackpackConfigRepository.save();
            var votes = map.roomHandle().votePort().orElseThrow();
            if (cold) test.assertTrue(!loaded(level, arena) && !loaded(level, shared), "Both chunks remained unloaded until START");
            else {
                // A full solid support passes the original collision test. Magma must still fail the extra safety check.
                var dynamic = map.deployment().dynamicSpawns().stream().filter(p -> p.getPosition().equals(shared))
                        .findFirst().orElseThrow();
                for (var target : List.of(map.deployment().redSpawns().get(0), dynamic)) {
                    var feet = target.getPosition();
                    level.setBlockAndUpdate(feet.below(), Blocks.MAGMA_BLOCK.defaultBlockState());
                    try {
                        test.assertTrue(HardpointDeployment.isSafeAt(level, target)
                                && !votes.initiateStartVote(red.getUUID()) && map.activeStartVoteId().isEmpty(),
                                "A hazardous full block is not a safe spawn at " + feet);
                    } finally {
                        platform(level, feet);
                    }
                }
            }
            test.assertTrue(votes.initiateStartVote(red.getUUID()) && loaded(level, arena) && loaded(level, shared),
                    "START must read the actual destination and allow a safe distant arena");
            long vote = map.activeStartVoteId().orElseThrow();
            for (var player : players) votes.submitVoteResponse(player.getUUID(), vote, true);
            var ticks = new HardpointGameTests.MatchTicks(map);
            test.assertTrue("COUNTDOWN".equals(ticks.phase(red)) && red.blockPosition().equals(lobby), "Countdown stays in lobby");
            ticks.advance(200);
            test.assertTrue("WARMUP".equals(ticks.phase(red)) && red.blockPosition().equals(arena)
                    && blue.blockPosition().equals(arena.east(5)), "Both players reach their remote initial spawns");
            ticks.advance(400);
            test.assertTrue("PLAYING".equals(ticks.phase(red)), "Remote room reaches play");
            var generation = RoomTerminationService.get(server).generation(ROOM);
            var end = MapManagementService.forceEnd(server.createCommandSourceStack(), ROOM, generation);
            test.assertTrue(end.outcome() == ForceEndCoordinator.Outcome.COMPLETED && "WAITING".equals(ticks.phase(red)),
                    "Remote room recovers to waiting");
            LogUtils.getLogger().info("PASS Hardpoint distant vote stage={} cold={} PLAYING and recovery, initial and shared chunks", STAGE, cold);
        } finally {
            for (var player : players) {
                if (core.getMapByPlayerWithSpec(player).isPresent()) ModeRoomInteractionService.leaveRoom(player);
                if (online.remove(player.getUUID()) != null) level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            }
        }
        test.succeed();
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    private static void platform(ServerLevel level, BlockPos feet) {
        level.setBlockAndUpdate(feet.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(feet, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(feet.above(), Blocks.AIR.defaultBlockState());
    }

    private static void seed(ServerLevel level, BlockPos arena, BlockPos shared) throws IOException {
        var red = new SpawnPointData(level.dimension(), arena, 0, 0);
        var blue = new SpawnPointData(level.dimension(), arena.east(5), 0, 0);
        var extra = new SpawnPointData(level.dimension(), shared, 0, 0);
        platform(level, red.getPosition());
        platform(level, blue.getPosition());
        platform(level, shared);
        var data = new HardpointStorage.MapData(1, ROOM.gameType(), ROOM.mapName(), level.dimension().location(),
                new AreaData(arena.offset(-1, -2, -1), shared.offset(1, 4, 5)), Optional.empty(),
                List.of(red), List.of(blue), Optional.of(List.of(red, blue, extra)), List.of(
                new HardpointZone("west", new AreaData(arena, arena.south())),
                new HardpointZone("east", new AreaData(arena.east(5), arena.east(5).south()))));
        var file = ServerMapStorage.get(level.getServer()).paths().map(ROOM.gameType(), ROOM.mapName()).resolve("map.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, data.document().toString(), StandardOpenOption.CREATE_NEW);
        FPSMCore.getInstance().getFPSMDataManager().readData();
    }
}
