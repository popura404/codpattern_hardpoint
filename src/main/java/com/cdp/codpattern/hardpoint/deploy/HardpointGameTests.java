package com.cdp.codpattern.hardpoint.deploy;

import com.cdp.codpattern.app.match.GameModeRegistry;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.management.MapMutationService;
import com.cdp.codpattern.app.match.runtime.termination.ForceEndCoordinator;
import com.cdp.codpattern.app.match.runtime.termination.RoomTerminationService;
import com.cdp.codpattern.app.match.model.DeathContext;
import com.cdp.codpattern.app.match.model.JoinRoomRequest;
import com.cdp.codpattern.app.match.model.ModeRoomTickContext;
import com.cdp.codpattern.app.match.model.ModeRuntimeStateSnapshot;
import com.cdp.codpattern.app.match.port.ModeRoomReadPort;
import com.cdp.codpattern.app.match.service.ModeRoomInteractionService;
import com.cdp.codpattern.app.refit.service.AttachmentPresetRequestService;
import com.cdp.codpattern.app.tdm.service.TdmSettlementTiming;
import com.cdp.codpattern.config.backpack.BackpackConfig;
import com.cdp.codpattern.config.backpack.BackpackConfigRepository;
import com.cdp.codpattern.config.path.ConfigPath;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.hardpoint.storage.HardpointDeployment;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage;
import com.mojang.authlib.GameProfile;
import com.phasetranscrystal.fpsmatch.common.item.tool.ToolInteractionAction;
import com.phasetranscrystal.fpsmatch.common.item.tool.ToolInteractionHit;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.api.event.common.GunFireEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@GameTestHolder(HardpointAddon.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HardpointGameTests {
    private HardpointGameTests() { }

    @GameTest(template = "empty", timeoutTicks = 480)
    public static void deployReorderReloadAndPlay(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        test.assertTrue(level.getServer() instanceof GameTestServer, "Run on an isolated GameTest server");
        test.assertTrue(HardpointAddon.MODE.instrument().isPresent() != Boolean.getBoolean("hardpoint.test.original"),
                "Unexpected host API generation");
        var core = FPSMCore.getInstance();
        String mode = HardpointAddon.GAME_TYPE;
        test.assertTrue(GameModeRegistry.canonicalize("hp").equals(mode), "The lobby must discover Hardpoint");
        String name = "hp-test-" + UUID.randomUUID().toString().substring(0, 8);
        BlockPos home = test.absolutePos(BlockPos.ZERO).atY(level.getMaxBuildHeight() - 54);
        for (int x = -2; x <= 9; x++) {
            for (int z = -2; z <= 8; z++) {
                var feet = home.offset(x, 0, z);
                level.setBlockAndUpdate(feet.below(), Blocks.STONE.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(feet.above(y), Blocks.AIR.defaultBlockState());
            }
        }
        var red = player(level, "hp-red", true);
        var blue = player(level, "hp-blue", false);
        var online = onlinePlayers(level.getServer().getPlayerList());
        var sequence = test.startSequence();
        move(red, home);
        level.addNewPlayer(red);
        level.setBlockAndUpdate(home.offset(8, 3, 7), Blocks.STONE.defaultBlockState());
        sequence.thenExecuteAfter(2, () -> {
            var tool = new ItemStack(HardpointDeploymentTool.ITEM.get());
            tool.getOrCreateTag().putString("legacy", "keep");
            red.setItemInHand(InteractionHand.MAIN_HAND, tool);
            blue.setItemInHand(InteractionHand.MAIN_HAND, tool.copy());
            test.assertTrue(HardpointEditor.open(blue) == null, "Map editing requires operator permission");
            mark(red, home.offset(-1, -1, -1), false);
            mark(red, home.offset(8, 3, 7), true);
            test.assertTrue(HardpointEditor.current(red).first != null && HardpointEditor.current(red).second != null,
                    "Both solid corners must be marked");
            act(red, HardpointEditor.Action.CREATE, name);
            test.assertTrue((HardpointEditor.current(red).queued != null) == HardpointAddon.MODE.instrument().isPresent(),
                    "Only a V2 host may queue creation");
        });
        sequence.thenExecuteAfter(21, () -> {
            var view = HardpointEditor.open(red);
            test.assertTrue(name.equals(view.mapName()), "Create from the two marked map corners: " + view.feedback().getString());
            draw(red, home.offset(2, 0, 4), "Courtyard");
        });
        sequence.thenExecuteAfter(21, () -> {
            act(red, HardpointEditor.Action.NEXT_ZONE, "");
            draw(red, home.offset(6, 0, 4), "Bridge");
        });
        sequence.thenExecuteAfter(21, () -> act(red, HardpointEditor.Action.UP, ""));
        sequence.thenExecuteAfter(21, () -> {
            var view = HardpointEditor.open(red);
            test.assertTrue(view.zones().equals(List.of("Bridge", "Courtyard")),
                    "Zone order " + view.zones() + " " + view.feedback().getString());
            setSpawn(red, "RED", home.offset(1, 0, 1));
        });
        sequence.thenExecuteAfter(21, () -> setSpawn(red, "BLUE", home.offset(6, 0, 1)));
        BlockPos westRespawn = home.offset(1, 0, 2), eastRespawn = home.offset(6, 0, 2);
        var openTrapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true);
        sequence.thenExecuteAfter(21, () -> {
            level.setBlockAndUpdate(westRespawn, openTrapdoor);
            setSpawn(red, "DYNAMIC", westRespawn);
        });
        sequence.thenExecuteAfter(21, () -> {
            var original = (HardpointMap) core.getMapByTypeWithName(mode, name).orElseThrow();
            test.assertTrue(original.deployment().dynamicSpawns().isEmpty(),
                    "The deployment tool must reject an open trapdoor at foot level");
            level.setBlockAndUpdate(westRespawn, Blocks.AIR.defaultBlockState());
            setSpawn(red, "DYNAMIC", westRespawn);
        });
        sequence.thenExecuteAfter(21, () -> setSpawn(red, "DYNAMIC", eastRespawn));
        sequence.thenExecuteAfter(21, () -> {
            setSpawn(red, "EXIT", home);
            var active = (HardpointMap) core.getMapByTypeWithName(mode, name).orElseThrow();
            test.assertTrue(active.matchEndTeleportPoint().map(e -> e.getPosition().equals(home)).orElse(false),
                    "Set exit " + HardpointEditor.open(red).feedback().getString());
            var result = act(red, HardpointEditor.Action.DELETE, "");
            test.assertTrue(active.matchEndTeleportPoint().isEmpty(), "Clear exit " + result.feedback().getString());
        });
        if (HardpointAddon.MODE.instrument().isPresent()) {
            com.cdp.codpattern.hardpoint.v2.HardpointConcurrentGameTests.check(test, sequence, red, name);
        }
        sequence.thenExecuteAfter(21, () -> {
            test.assertTrue("keep".equals(red.getMainHandItem().getOrCreateTag().getString("legacy")), "Tool NBT");
            try {
                play(test, home, name, red, blue, online);
            } catch (java.io.IOException error) {
                throw new IllegalStateException(error);
            }
        });
    }

    private static void play(GameTestHelper test, BlockPos home, String name, ServerPlayer red, ServerPlayer blue,
                             Map<UUID, ServerPlayer> online) throws java.io.IOException {
        var level = test.getLevel();
        var core = FPSMCore.getInstance();
        String mode = HardpointAddon.GAME_TYPE;
        var file = ServerMapStorage.get(level.getServer()).paths().map(HardpointStorage.DIRECTORY, name).resolve("map.json");
        try {
            BlockPos first = home.offset(2, 0, 4), second = home.offset(6, 0, 4);
            BlockPos westRespawn = home.offset(1, 0, 2), eastRespawn = home.offset(6, 0, 2);
            var original = (HardpointMap) core.getMapByTypeWithName(mode, name).orElseThrow();
            var openTrapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true);
            level.setBlockAndUpdate(westRespawn.above(), openTrapdoor);
            test.assertTrue(original.deployment().problems(original).contains(HardpointDeployment.PREFIX + "unsafe"),
                    "Map validation must detect an open trapdoor added above a saved spawn");
            level.setBlockAndUpdate(westRespawn.above(), Blocks.AIR.defaultBlockState());
            test.assertTrue(original.deployment().problems(original).isEmpty(), "Drawn map must pass deployment checks");
            test.assertTrue(original.deployment().dynamicSpawns().size() == 2, "Tool keeps a separate shared respawn pool");
            core.unregisterMap(original);
            HardpointStorage.INSTANCE.retire(original);
            // Simulate a third-party writer on this disposable GameTest map, while unloaded.
            var fixture = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            fixture.addProperty("external", 9007199254740995L);
            fixture.getAsJsonArray("zones").get(0).getAsJsonObject().getAsJsonObject("area").addProperty("custom", "retained");
            Files.writeString(file, fixture.toString());
            core.getFPSMDataManager().readData();
            var map = (HardpointMap) core.getMapByTypeWithName(mode, name).orElseThrow();
            test.assertTrue(map != original && map.deployment().equals(original.deployment()), "Saved corners and order must survive reload");
            com.cdp.codpattern.hardpoint.room.HardpointRespawnGameTests.check(test, map, red, blue, home);

            red.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            blue.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            move(red, home);
            move(blue, home.offset(0, 0, 1));
            for (var p : List.of(red, blue)) {
                p.setRespawnPosition(level.dimension(), home.offset(-2, 0, 1), 37f, true, false);
                online.put(p.getUUID(), p);
                if (p != red) level.addNewPlayer(p);
                var bags = BackpackConfigRepository.loadOrCreatePlayer(p.getUUID().toString(), ConfigPath.SERVERBACKPACK.getPath(p.server));
                var bag = new BackpackConfig.Backpack("Hardpoint test");
                bag.setItem_MAP("primary", BackpackConfig.itemDataP2);
                bags.getBackpacks_MAP().put(1, bag);
                bags.setSelectedBackpack(1);
                var floor = p.blockPosition().below();
                var originalFloor = level.getBlockState(floor);
                try {
                    level.setBlockAndUpdate(floor, Blocks.AIR.defaultBlockState());
                    var team = p == red ? "red" : "blue";
                    var admission = map.roomHandle().lifecyclePort().checkTransferAdmission(p, JoinRoomRequest.team(team));
                    test.assertTrue(admission.success() && !map.hasRegisteredMember(p),
                            "Airborne admission check must preserve the roster");
                    test.assertTrue(ModeRoomInteractionService.joinRoom(p, map.roomId().encode(), team).success()
                            && map.hasRegisteredMember(p), "Players can join while airborne");
                } finally {
                    level.setBlockAndUpdate(floor, originalFloor);
                }
                test.assertTrue(map.roomHandle().readyPort().orElseThrow().setPlayerReady(p, true), "Ready control");
            }
            BackpackConfigRepository.save();
            var votes = map.roomHandle().votePort().orElseThrow();
            test.assertTrue(votes.initiateStartVote(red.getUUID()), "Start through the normal vote");
            long voteId = map.activeStartVoteId().orElseThrow();
            for (var p : List.of(red, blue)) votes.submitVoteResponse(p.getUUID(), voteId, true);
            var ticks = new MatchTicks(map);
            var room = (ModeRoomReadPort) map.roomHandle().summaryPort();
            test.assertTrue("COUNTDOWN".equals(ticks.phase(red)) && ticks.snapshot(red).remainingTimeTicks() == 200
                    && !ticks.snapshot(red).playerValues().containsKey("nextIndex"), "Vote starts the lobby countdown");
            ticks.advance(199);
            test.assertTrue(red.blockPosition().equals(home) && red.getInventory().getItem(0).isEmpty()
                    && red.getAttributeValue(Attributes.MOVEMENT_SPEED) > 0 && !room.canDealDamage(),
                    "Stay in the lobby without a kit or movement lock until the countdown ends");
            ticks.advance(1);
            test.assertTrue("WARMUP".equals(ticks.phase(red)) && ticks.snapshot(red).remainingTimeTicks() == 400
                    && red.blockPosition().equals(home.offset(1, 0, 1)) && blue.blockPosition().equals(home.offset(6, 0, 1)),
                    "At blackout move both teams to their own spawns");
            test.assertTrue("tacz:ak47".equals(red.getInventory().getItem(0).getOrCreateTag().getString("GunId")),
                    "CDP must issue the actual selected primary");
            var gun = red.getInventory().getItem(0);
            var before = gun.copy();
            var shot = IGunOperator.fromLivingEntity(red).shoot(red::getXRot, red::getYRot, 0L);
            test.assertTrue(shot == ShootResult.FORGE_EVENT_CANCEL && ItemStack.matches(gun, before),
                    "Preparation must prevent firing the issued gun before its ammo changes");
            assertCombatActions(test, red, true);
            ticks.advance(399);
            test.assertTrue(red.getAttributeValue(Attributes.MOVEMENT_SPEED) == 0 && !room.canDealDamage()
                    && ticks.score(red) == 0, "Preparation keeps movement and combat locked");
            test.assertTrue(!ticks.snapshot(red).playerValues().containsKey("minimapMinX"), "No minimap during preparation");
            ticks.advance(1);
            test.assertTrue("PLAYING".equals(ticks.phase(red)) && red.getAttributeValue(Attributes.MOVEMENT_SPEED) > 0
                    && room.canDealDamage(), "Movement and combat unlock together at match start");
            assertCombatActions(test, red, false);
            var arena = ticks.snapshot(red).playerValues();
            test.assertTrue(arena.get("minimapMinX").value().equals(Integer.toString(home.getX() - 1))
                    && arena.get("minimapMinZ").value().equals(Integer.toString(home.getZ() - 1))
                    && arena.get("minimapMaxX").value().equals(Integer.toString(home.getX() + 9))
                    && arena.get("minimapMaxZ").value().equals(Integer.toString(home.getZ() + 8)),
                    "Use the full deployed arena including the last blocks, independent of hill rotation");
            move(red, second);
            ticks.advance(99);
            test.assertTrue(!ticks.snapshot(red).playerValues().containsKey("pointIndex")
                    && ticks.snapshot(red).playerValues().get("nextIndex").value().equals("1") && ticks.score(red) == 0,
                    "Players can approach P1 for five seconds before scoring");
            ticks.advance(1);
            test.assertTrue(ticks.snapshot(red).playerValues().get("pointIndex").value().equals("1")
                    && ticks.snapshot(red).remainingTimeTicks() == 5900
                    && ticks.snapshot(red).playerValues().get("pointRemainingTicks").value().equals("1200"),
                    "P1 opens with its own full sixty seconds");
            test.assertTrue(AttachmentPresetRequestService.prepare(red, UUID.randomUUID(), 1, "primary").isEmpty(),
                    "Opening a CDP refit preview in combat must not replace live equipment");
            move(red, second);
            ticks.advance(40);
            test.assertTrue(ticks.score(red) == 2, "First hill is the one moved to the top");
            move(blue, second.offset(1, 0, 0));
            ticks.advance(40);
            test.assertTrue(ticks.score(red) == 2 && ticks.score(blue) == 0, "Both teams in the zone must stop scoring");
            move(blue, home);
            ticks.advance(1120);
            test.assertTrue(ticks.score(red) == 58, "Contested seconds must count towards the sixty-second rotation");
            ticks.advance(20);
            test.assertTrue(ticks.score(red) == 58, "Standing on the old hill must stop scoring");
            var redBags = BackpackConfigRepository.loadOrCreatePlayer(red.getUUID().toString(), ConfigPath.SERVERBACKPACK.getPath(red.server));
            var nextBag = new BackpackConfig.Backpack("Next spawn");
            nextBag.setItem_MAP("primary", BackpackConfig.itemDataP3);
            redBags.getBackpacks_MAP().put(2, nextBag);
            redBags.setSelectedBackpack(2);
            BackpackConfigRepository.save();
            map.roomHandle().kitDistributionPort().orElseThrow().onBackpackSelected(red, 2);
            var death = new DeathContext(red.damageSources().playerAttack(blue), blue, Optional.of(blue));
            map.roomHandle().combatEventPort().orElseThrow().onPlayerDeath(red, death);
            move(red, first);
            ticks.advance(59);
            test.assertTrue(red.isSpectator() && ticks.score(red) == 58 && ticks.score(blue) == 0,
                    "Elimination and a spectating player on the point must award no objective points");
            level.setBlockAndUpdate(westRespawn, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(eastRespawn, Blocks.STONE.defaultBlockState());
            ticks.advance(1);
            test.assertTrue(red.isSpectator() && room.isPlayingPhase(), "Blocked spawn candidates must not end the match");
            level.setBlockAndUpdate(eastRespawn, Blocks.AIR.defaultBlockState());
            ticks.advance(20);
            test.assertTrue(!red.isSpectator() && red.blockPosition().equals(eastRespawn)
                    && "tacz:m4a1".equals(red.getInventory().getItem(0).getOrCreateTag().getString("GunId")),
                    "A respawn uses a shared safe point and issues the newly selected CDP backpack");
            level.setBlockAndUpdate(westRespawn, Blocks.AIR.defaultBlockState());
            // Finish through the real map tick port using the configured, cyclic order.
            for (int tick = 0; tick < 4000 && ticks.phase(red).equals("PLAYING"); tick++) {
                var snapshot = map.roomHandle().runtimeStatePort().orElseThrow().runtimeStateSnapshot(red);
                move(red, snapshot.playerValues().get("pointName").value().equals("Courtyard") ? first : second);
                ticks.advance(1);
            }
            test.assertTrue("ENDED".equals(ticks.phase(red)) && ticks.score(red) == 250 && ticks.score(blue) == 0,
                    "Reaching 250 must freeze the final match score");
            var finalValues = map.roomHandle().runtimeStatePort().orElseThrow().runtimeStateSnapshot(red).playerValues();
            test.assertTrue(!finalValues.containsKey("minimapMinX"), "No minimap during settlement");
            test.assertTrue(finalValues.get("winner").value().equals("red")
                    && finalValues.get("hold." + red.getUUID()).value().equals("250"), "Actual winner and objective time in settlement");
            ticks.advance(TdmSettlementTiming.TOTAL_TICKS);
            test.assertTrue("WAITING".equals(ticks.phase(red)) && ticks.score(red) == 0, "Room must be ready for a rematch");
            for (var p : List.of(red, blue)) {
                assertOriginalSpawn(test, p, home);
                test.assertTrue(ModeRoomInteractionService.joinRoom(p, map.roomId().encode(), p == red ? "red" : "blue").success(),
                        "Players can rejoin after the completed match");
                test.assertTrue(map.roomHandle().readyPort().orElseThrow().setPlayerReady(p, true), "Ready for a second match");
            }
            test.assertTrue(votes.initiateStartVote(red.getUUID()), "Vote again in the same room");
            long rematch = map.activeStartVoteId().orElseThrow();
            votes.submitVoteResponse(red.getUUID(), rematch, true);
            ticks.advance(1);
            test.assertTrue("START_VOTE".equals(ticks.phase(red)), "One vote must not start the countdown");
            votes.submitVoteResponse(blue.getUUID(), rematch, true);
            ticks.advance(200);
            test.assertTrue(ModeRoomInteractionService.leaveRoom(blue).success()
                    && blue.getAttributeValue(Attributes.MOVEMENT_SPEED) > 0, "Leaving during preparation restores movement");
            assertOriginalSpawn(test, blue, home);
            ticks.advance(1);
            test.assertTrue("ENDED".equals(ticks.phase(red)) && ticks.snapshot(red).playerValues().get("winner").value().equals("red")
                    && ticks.snapshot(red).playerValues().get("endReason").value().equals("forfeit")
                    && red.getAttributeValue(Attributes.MOVEMENT_SPEED) > 0 && ticks.score(red) == 0,
                    "A preparation forfeit must unlock the remaining team and preserve the tied scores");
            ticks.advance(TdmSettlementTiming.TOTAL_TICKS);
            for (var p : List.of(red, blue)) {
                test.assertTrue(ModeRoomInteractionService.joinRoom(p, map.roomId().encode(), p == red ? "red" : "blue").success(),
                        "Rejoin for forced termination");
                test.assertTrue(map.roomHandle().readyPort().orElseThrow().setPlayerReady(p, true), "Ready for third match");
            }
            test.assertTrue(votes.initiateStartVote(red.getUUID()), "Vote before administrative end");
            long third = map.activeStartVoteId().orElseThrow();
            for (var p : List.of(red, blue)) votes.submitVoteResponse(p.getUUID(), third, true);
            ticks.advance(605);
            test.assertTrue("PLAYING".equals(ticks.phase(red)), "Third match in progress");
            var source = level.getServer().createCommandSourceStack();
            var generation = RoomTerminationService.get(level.getServer()).generation(map.roomId());
            var stale = MapManagementService.forceEnd(source, map.roomId(), UUID.randomUUID());
            test.assertTrue(stale.outcome() == ForceEndCoordinator.Outcome.STALE && room.isPlayingPhase(),
                    "Wrong generation cannot force-end an active match");
            var forced = MapManagementService.forceEnd(source, map.roomId(), generation);
            test.assertTrue(forced.outcome() == ForceEndCoordinator.Outcome.COMPLETED && "WAITING".equals(ticks.phase(red)),
                    "Force-end must clean up the live room " + forced);
            for (var p : List.of(red, blue)) {
                assertOriginalSpawn(test, p, home);
                test.assertTrue(map.hasRegisteredMember(p) && p.getAttributeValue(Attributes.MOVEMENT_SPEED) > 0,
                        "Force-end must retain members in an unlocked waiting room");
                map.onPlayerLoggedOut(p);
                test.assertTrue(!map.hasRegisteredMember(p), "Logout must release the original seat");
                assertOriginalSpawn(test, p, home);
            }
            var server = level.getServer();
            var renamed = MapMutationService.rename(server, map.roomId(),
                    MapManagementService.revision(server, map.roomId()), name + "-new");
            test.assertTrue(renamed.outcome() == MapMutationService.Outcome.RENAMED, "Rename idle room " + renamed);
            var newRoom = renamed.newRoom();
            var next = (HardpointMap) core.getMapByTypeWithName(mode, newRoom.mapName()).orElseThrow();
            test.assertTrue(next != map && next.deployment().equals(map.deployment()) && !Files.exists(file),
                    "Rename must replace the live map with the same typed deployment");
            fixture.addProperty("mapName", newRoom.mapName());
            var destination = ServerMapStorage.get(server).paths().map(HardpointStorage.DIRECTORY, newRoom.mapName()).resolve("map.json");
            com.cdp.codpattern.hardpoint.storage.HardpointDefinition.requireSame(fixture,
                    com.google.gson.JsonParser.parseString(Files.readString(destination)).getAsJsonObject());
            var staleDelete = MapMutationService.delete(server, newRoom, "stale");
            test.assertTrue(staleDelete.outcome() == MapMutationService.Outcome.STALE && Files.exists(destination),
                    "Stale delete must be rejected");
            var removed = MapMutationService.delete(server, newRoom, MapManagementService.revision(server, newRoom));
            test.assertTrue(removed.outcome() == MapMutationService.Outcome.DELETED && !Files.exists(destination)
                    && !core.isRegistered(mode, newRoom.mapName()), "Archive " + removed);
            System.out.println("Hardpoint passed: instrument, exit + clear, reload, normal 250, forfeit, forced end, "
                    + "recovery, logout, rename, unknown fields, stale delete and archive"
                    + ", expansion=" + HardpointAddon.MODE.instrument().isPresent());
        } finally {
            for (var p : List.of(red, blue)) {
                if (core.getMapByPlayerWithSpec(p).isPresent()) ModeRoomInteractionService.leaveRoom(p);
                if (online.remove(p.getUUID()) != null) level.removePlayerImmediately(p, Entity.RemovalReason.DISCARDED);
            }
            core.getMapByTypeWithName(mode, name).ifPresent(map -> {
                core.unregisterMap(map);
                HardpointStorage.INSTANCE.retire(map);
            });
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
        }
        test.succeed();
    }

    private static void assertOriginalSpawn(GameTestHelper test, ServerPlayer p, BlockPos home) {
        test.assertTrue(home.offset(-2, 0, 1).equals(p.getRespawnPosition()) && p.isRespawnForced()
                && p.getRespawnAngle() == 37f && p.getRespawnDimension().equals(test.getLevel().dimension()),
                "Original respawn position, dimension, forced flag and yaw must survive a match");
    }

    private static void assertCombatActions(GameTestHelper test, ServerPlayer player, boolean preparing) {
        var fire = new GunFireEvent(player, player.getMainHandItem(), LogicalSide.SERVER);
        test.assertTrue(MinecraftForge.EVENT_BUS.post(fire) == preparing, "Queued TaCZ rounds must follow the phase");
        var original = player.getOffhandItem().copy();
        try {
            var eggs = new ItemStack(Items.EGG, 2);
            player.setItemInHand(InteractionHand.OFF_HAND, eggs);
            var used = player.gameMode.useItem(player, player.serverLevel(), eggs, InteractionHand.OFF_HAND);
            test.assertTrue(eggs.getCount() == (preparing ? 2 : 1) && used.consumesAction() != preparing,
                    "Preparing blocks a throw without consuming it, playing allows the same throw");
        } finally {
            player.setItemInHand(InteractionHand.OFF_HAND, original);
        }
    }

    private static void draw(ServerPlayer admin, BlockPos pos, String name) {
        mark(admin, pos.below(), false);
        mark(admin, pos.offset(1, -1, 1), true);
        act(admin, HardpointEditor.Action.SAVE, name);
    }

    private static void setSpawn(ServerPlayer admin, String team, BlockPos pos) {
        act(admin, HardpointEditor.Action.FIELD, team);
        mark(admin, pos.below(), false);
    }

    private static HardpointView act(ServerPlayer admin, HardpointEditor.Action action, String value) {
        return HardpointEditor.act(admin, HardpointEditor.open(admin).session(), action, value);
    }

    private static void mark(ServerPlayer admin, BlockPos clicked, boolean second) {
        move(admin, clicked.above());
        var trace = com.cdp.codpattern.app.match.deployment.DeploymentPicking.trace(admin.serverLevel(),
                admin.getEyePosition(), new net.minecraft.world.phys.Vec3(0, -1, 0));
        if (!trace.block().equals(clicked) || !trace.valid())
            System.out.println("Hardpoint mark expected " + clicked + ", got " + trace);
        HardpointDeploymentTool.ITEM.get().handleWorldInteraction(admin, admin.getMainHandItem(),
                second ? ToolInteractionAction.RIGHT_CLICK_BLOCK : ToolInteractionAction.LEFT_CLICK_BLOCK,
                ToolInteractionHit.fromClicked(clicked, Direction.UP));
    }

    private static void move(ServerPlayer player, BlockPos feet) {
        player.moveTo(feet.getX() + .5, feet.getY(), feet.getZ() + .5, 0, 0);
    }

    private static final class MatchTicks {
        private final HardpointMap map;
        private long time;
        MatchTicks(HardpointMap map) { this.map = map; time = map.getServerLevel().getGameTime(); }
        void advance(int count) {
            var level = map.getServerLevel();
            for (int i = 0; i < count; i++) map.roomHandle().tickPort().orElseThrow().tick(
                    new ModeRoomTickContext(level.getServer(), level, map.roomId(), ++time));
        }
        ModeRuntimeStateSnapshot snapshot(ServerPlayer p) {
            return map.roomHandle().runtimeStatePort().orElseThrow().runtimeStateSnapshot(p);
        }
        String phase(ServerPlayer p) { return snapshot(p).phaseKey(); }
        int score(ServerPlayer p) {
            String key = p.getScoreboardName().equals("hp-red") ? "redScore" : "blueScore";
            return Integer.parseInt(map.roomHandle().runtimeStatePort().orElseThrow().runtimeStateSnapshot(p).playerValues().get(key).value());
        }
    }

    public static ServerPlayer player(ServerLevel level, String name, boolean admin) {
        var p = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), name)) {
            @Override public boolean hasPermissions(int level) { return admin && level <= 2; }
        };
        var connection = new Connection(PacketFlow.SERVERBOUND) {
            @Override public boolean isConnected() { return true; }
            @Override public void send(Packet<?> packet) { }
            @Override public void send(Packet<?> packet, PacketSendListener listener) { }
        };
        p.connection = new ServerGamePacketListenerImpl(level.getServer(), connection, p) {
            @Override public void teleport(double x, double y, double z, float yaw, float pitch) { p.moveTo(x, y, z, yaw, pitch); }
            @Override public void teleport(double x, double y, double z, float yaw, float pitch, Set<RelativeMovement> flags) {
                p.moveTo(x, y, z, yaw, pitch);
            }
        };
        return p;
    }

    /** Supply the same online UUID lookup CDP uses on a dedicated server without creating remote clients. */
    @SuppressWarnings("unchecked")
    private static Map<UUID, ServerPlayer> onlinePlayers(PlayerList list) throws IllegalAccessException {
        for (var field : PlayerList.class.getDeclaredFields()) {
            String type = field.getGenericType().getTypeName();
            if (Map.class.isAssignableFrom(field.getType()) && type.contains("java.util.UUID") && type.contains("ServerPlayer")) {
                field.setAccessible(true);
                return (Map<UUID, ServerPlayer>) field.get(list);
            }
        }
        throw new IllegalStateException("Missing online player lookup");
    }
}
