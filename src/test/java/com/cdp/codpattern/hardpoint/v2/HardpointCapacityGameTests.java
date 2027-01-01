package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Edit;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Key;
import com.cdp.codpattern.app.match.deployment.api.DeploymentSummary;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.management.MapMutationService;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.deploy.HardpointGameTests;
import com.cdp.codpattern.network.map.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.*;

import static com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action.*;
import static com.cdp.codpattern.hardpoint.v2.HardpointDeploymentGameTests.*;

@GameTestHolder(HardpointAddon.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HardpointCapacityGameTests {
    private HardpointCapacityGameTests() {}

    @GameTest(template = "empty", batch = "hardpoint_capacity", timeoutTicks = 240)
    public static void maximumLayoutAndPartitionEdits(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var server = level.getServer();
        test.assertTrue(server instanceof GameTestServer, "Isolated test required");
        var home = test.absolutePos(BlockPos.ZERO).atY(level.getMaxBuildHeight() - 75);
        var room = RoomId.of(HardpointAddon.GAME_TYPE, "hp-max-" + UUID.randomUUID().toString().substring(0, 8));
        var admin = HardpointGameTests.player(level, "hp-max", true);
        var online = HardpointGameTests.onlinePlayers(server.getPlayerList());
        online.put(admin.getUUID(), admin);
        admin.setPos(home.getX() + .5, home.getY() + 1, home.getZ() + .5);
        level.addNewPlayer(admin);
        var sequence = test.startSequence();
        var pads = new ArrayList<DeploymentPicking.Hit>();
        for (int x = 0; x < 17; x++) for (int z = 0; z < 8; z++) {
            var p = home.offset(x, 0, z);
            level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
            pads.add(trace(test, p));
        }
        sequence.thenExecuteAfter(3, () -> {
            try (var client = open(test, admin, ToolSource.OFF_HAND)) {
                var data = new DeploymentCreation(room.gameType(), room.mapName(), pads.get(0),
                        pads.get(pads.size() - 1), home.getY(), home.getY() + 4);
                var op = UUID.randomUUID();
                test.assertTrue("queued".equals(client.create(op, data).error()), "Capacity creation not queued");
                client.flush();
                test.assertTrue(client.status(room, op, DeploymentCommands.digest(data), true).success(), "Capacity creation failed");
            }
        });
        sequence.thenExecuteAfter(21, () -> {
            try (var client = open(test, admin, ToolSource.KEY)) {
                var view = client.read(room);
                var edits = new ArrayList<Edit>();
                for (int i = 0; i < 128; i++) {
                    var hit = pads.get(i);
                    edits.add(point("initial", i < 64 ? "red" : "blue", hit, i));
                    edits.add(point("dynamic", "shared", hit, i));
                    if (i < 64) {
                        var zone = new Element("zone-" + UUID.randomUUID(), "zone", "global",
                                Map.of("first", hit.block(), "second", hit.block()), 0, 0, Map.of("name", List.of("Hill " + i)));
                        edits.add(Edit.put(ADD, DESCRIPTOR.layer("zone"), zone, Map.of("first", hit, "second", hit)));
                    }
                }
                var encoded = DeploymentDeltaWire.encode(delta(view, edits));
                var saved = commit(test, client, view, edits, "");
                var snapshot = DeploymentPayload.encode(saved);
                test.assertTrue(saved.elements().size() == 320 && encoded.length > DeploymentFrame.LIMIT
                        && snapshot.length > DeploymentFrame.LIMIT, "Missing elements or missing multi-frame coverage");
                var summary = MapManagementService.deploymentSummary(server, room, saved.revision());
                test.assertTrue(summary.status().equals("ready") && summary.counts().stream().map(DeploymentSummary.Count::count)
                        .toList().equals(List.of(64, 64, 128, 64)), "Maximum counts " + summary);
                commit(test, client, saved, List.of(point("initial", "red", pads.get(128), 180)), "too_large");
                com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint 320 elements, max+1 denied, delta={} snapshot={}",
                        encoded.length, snapshot.length);
            }
        });
        sequence.thenExecuteAfter(21, () -> {
            try (var client = open(test, admin, ToolSource.MAIN_HAND)) {
                var view = client.read(room);
                var old = view.elements().get(128);
                var layer = DESCRIPTOR.layer("dynamic");
                var hit = pads.get(128);
                var moved = new Element(old.id(), "dynamic", "shared", Map.of("pos", hit.block().above()),
                        old.yaw(), old.pitch(), Map.of());
                var rotated = new Element(old.id(), "dynamic", "shared", moved.anchors(), -91, 23, Map.of());
                var changed = commit(test, client, view, List.of(Edit.put(MOVE, layer, moved, Map.of("pos", hit)),
                        Edit.put(ROTATE, layer, rotated, Map.of()), clear("initial", "red", 64)), "");
                test.assertTrue(changed.elements().contains(rotated) && changed.elements().size() == 256
                        && changed.elements().subList(0, 64).equals(view.elements().subList(64, 128)),
                        "Red clear affected blue or shared move/rotate lost its identity");
                var initial = DESCRIPTOR.layer("initial");
                var retained = commit(test, client, changed, List.of(clear("zone", "global", 64),
                        clear("dynamic", "shared", 128), new Edit(DELETE, Key.of(initial, changed.elements().get(0)),
                                null, "", -1, Map.of(), Map.of())), "");
                test.assertTrue(retained.elements().equals(view.elements().subList(65, 128)), "Wrong team or count after deletes");
                test.assertTrue(MapMutationService.delete(server, room, retained.revision()).outcome()
                        == MapMutationService.Outcome.DELETED, "Capacity fixture archive failed");
                com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint T07 dynamic movement and rotation, 3 scoped clears, delete");
            } finally {
                DeploymentSessionService.logout(new PlayerEvent.PlayerLoggedOutEvent(admin));
                online.remove(admin.getUUID());
                level.removePlayerImmediately(admin, Entity.RemovalReason.DISCARDED);
            }
            test.succeed();
        });
    }

    private static Edit point(String layer, String scope, DeploymentPicking.Hit hit, int yaw) {
        var spawn = new Element("hp-" + UUID.randomUUID(), layer, scope, Map.of("pos", hit.block().above()), yaw, 0, Map.of());
        return Edit.put(ADD, DESCRIPTOR.layer(layer), spawn, Map.of("pos", hit));
    }

    private static Edit clear(String layer, String scope, int expected) {
        return new Edit(CLEAR, new Key(DESCRIPTOR.layer(layer).section(), layer, scope, ""),
                null, "", expected, Map.of(), Map.of());
    }
}
