package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.*;
import com.cdp.codpattern.app.match.deployment.api.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.deploy.HardpointGameTests;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage;
import com.cdp.codpattern.network.map.DeploymentCommands;
import com.cdp.codpattern.network.map.DeploymentDeltaWire;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.cdp.codpattern.hardpoint.v2.HardpointDeploymentGameTests.*;

public final class HardpointConcurrentGameTests {
    private HardpointConcurrentGameTests() {}

    private record Request(ServerPlayer player, DeploymentClientGameTests client, UUID id, DeploymentDelta delta,
                           long sequence) {
        DeploymentResult status(DeploymentClientGameTests session) {
            return session.status(delta.room(), id, DeploymentCommands.digest(delta), false);
        }
    }

    public static void check(GameTestHelper test, GameTestSequence sequence, ServerPlayer owner, String name,
                             Map<UUID, ServerPlayer> online) {
        var room = RoomId.of(HardpointAddon.GAME_TYPE, name);
        var level = test.getLevel();
        var server = level.getServer();
        var file = ServerMapStorage.get(server).paths().map(HardpointStorage.DIRECTORY, name).resolve("map.json");
        var writers = new ArrayList<Request>();
        var revoked = new AtomicBoolean(true);
        sequence.thenExecuteAfter(21, () -> {
            var sources = List.of(ToolSource.KEY, ToolSource.MAIN_HAND, ToolSource.OFF_HAND,
                    ToolSource.KEY, ToolSource.MAIN_HAND, ToolSource.OFF_HAND, ToolSource.KEY, ToolSource.OFF_HAND);
            for (int i = 0; i < sources.size(); i++) {
                var admin = HardpointGameTests.player(level, "hp-writer-" + i, i == 5 ? revoked::get : () -> true);
                admin.setPos(owner.position());
                online.put(admin.getUUID(), admin);
                level.addNewPlayer(admin);
                var client = open(test, admin, sources.get(i));
                var before = client.read(room);
                var red = before.elements().stream().filter(e -> e.scope().equals("red")).findFirst().orElseThrow();
                var moved = new Element(red.id(), red.layer(), red.scope(), red.anchors(), red.yaw() + i + 10, 0, red.fields());
                var layer = DESCRIPTOR.layer(red.layer());
                var range = new DeploymentRange(before.first(), before.second().above(), null, null);
                var delta = new DeploymentDelta(room, before.revision(), before.fingerprint(), range,
                        List.of(DeploymentDelta.Edit.put(Action.ROTATE, layer, moved, Map.of())));
                var op = UUID.randomUUID();
                var seq = client.submit("save", op, DeploymentDeltaWire.encode(delta));
                writers.add(new Request(admin, client, op, delta, seq));
                test.assertTrue("queued".equals(client.receipt(op, seq).error())
                        && "queued".equals(client.save(op, delta).error()), "Queue + immediate replay");
                test.assertTrue(client.save(op, delta(before, delta.edits())).error().equals("replay"),
                        "Same operation with different bytes");
                if (i == 4) admin.setItemInHand(InteractionHand.MAIN_HAND, admin.getMainHandItem().copy());
                if (i == 5) revoked.set(false);
                if (i == 6) DeploymentSessionService.logout(new PlayerEvent.PlayerLoggedOutEvent(admin));
                if (i == 7) DeploymentSessionService.death(new LivingDeathEvent(admin, admin.damageSources().generic()));
            }
        });
        sequence.thenExecuteAfter(21, () -> {
            try {
                var first = writers.get(0);
                DeploymentResult winner = null;
                for (int i = 0; i < writers.size(); i++) {
                    var attempt = writers.get(i);
                    if (i >= 4) {
                        test.assertTrue(DeploymentSessionService.authorizedSession(attempt.player()) == null,
                                "Stack replacement, revocation, logout and death must cancel pending writes");
                    } else {
                        var result = attempt.client().receipt(attempt.id(), attempt.sequence());
                        test.assertTrue(i == 0 ? result.success() : result.error().equals("stale"),
                                "One winner, three revision conflicts " + result);
                        if (i == 0) winner = result;
                        test.assertTrue(result.equals(attempt.status(attempt.client())), "Receipt lookup mismatch");
                    }
                    test.assertTrue(!attempt.client().hasUnconsumedReceipt(attempt.id()),
                            "Duplicate callback or canceled write produced a receipt");
                    attempt.client().close();
                    DeploymentSessionService.logout(new PlayerEvent.PlayerLoggedOutEvent(attempt.player()));
                    if (i >= 4) {
                        revoked.set(true);
                        try (var renewed = open(test, attempt.player(), ToolSource.KEY)) {
                            test.assertTrue(attempt.status(renewed).error().equals("unknown_result"),
                                    "Canceled operation published a receipt");
                        }
                    }
                }
                try (var renewed = open(test, first.player(), ToolSource.OFF_HAND)) {
                    var receipt = first.status(renewed);
                    test.assertTrue(receipt.success() && receipt.equals(winner), "Reconnect must recover receipt " + receipt);
                    var current = renewed.read(room);
                    test.assertTrue(current.revision().equals(receipt.revision())
                            && current.second().equals(first.delta().range().second())
                            && current.elements().contains(first.delta().edits().get(0).value()), "Atomic rotation and height");
                    var summary = MapManagementService.deploymentSummary(server, room, receipt.revision());
                    test.assertTrue(summary.status().equals("ready") && summary.counts().stream().map(DeploymentSummary.Count::count)
                            .toList().equals(List.of(1, 1, 2, 2)), "Deployment summary " + summary);
                    var saved = contents(file);
                    var unsafe = new DeploymentRange(current.first().above(3), current.second(), null, null);
                    var delta = new DeploymentDelta(room, current.revision(), current.fingerprint(), unsafe, List.of());
                    var op = UUID.randomUUID();
                    test.assertTrue("queued".equals(renewed.save(op, delta).error()), "Range rejection bypassed the queue");
                    renewed.flush();
                    var rejected = renewed.status(room, op, DeploymentCommands.digest(delta), false);
                    test.assertTrue(rejected.error().equals("outside_range"), "Shrink must detect points outside range " + rejected);
                    test.assertTrue(contents(file).equals(saved) && MapManagementService.revision(server, room)
                            .equals(receipt.revision()), "Rejected shrink changed file or revision");
                }
                com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint T05 8 writers, 1 publication, 3 stale, 4 cancellations (stack, permission, logout and death events), "
                        + "duplicate replay and mismatched bytes, reconnect, mixed resize + rotate, rejected shrink");
            } finally {
                for (var writer : writers) {
                    DeploymentSessionService.logout(new PlayerEvent.PlayerLoggedOutEvent(writer.player()));
                    online.remove(writer.player().getUUID());
                    level.removePlayerImmediately(writer.player(), Entity.RemovalReason.DISCARDED);
                }
            }
        });
    }

    private static String contents(Path file) {
        try { return Files.readString(file); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
}
