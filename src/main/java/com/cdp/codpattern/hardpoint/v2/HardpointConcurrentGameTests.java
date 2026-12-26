package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.DeploymentRange;
import com.cdp.codpattern.app.match.deployment.DeploymentResult;
import com.cdp.codpattern.app.match.deployment.api.DeploymentAccess;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action;
import com.cdp.codpattern.app.match.deployment.api.DeploymentSummary;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.config.storage.ServerMapStorage;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.deploy.HardpointGameTests;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Exercise the public gateway via real server ticks, without access to host internals. */
public final class HardpointConcurrentGameTests {
    private HardpointConcurrentGameTests() {}

    private record Request(ServerPlayer player, DeploymentAccess.Handle handle, UUID id, DeploymentDelta delta,
                           List<DeploymentResult> receipts) {}

    public static void check(GameTestHelper test, GameTestSequence sequence, ServerPlayer owner, String name) {
        var room = RoomId.of(HardpointAddon.GAME_TYPE, name);
        var level = test.getLevel();
        var server = level.getServer();
        var file = ServerMapStorage.get(server).paths().map(HardpointStorage.DIRECTORY, name).resolve("map.json");
        var writers = new ArrayList<Request>();
        sequence.thenExecuteAfter(21, () -> {
            for (int i = 0; i < 5; i++) {
                var admin = HardpointGameTests.player(level, "hp-writer-" + i, true);
                admin.setItemInHand(InteractionHand.MAIN_HAND, owner.getMainHandItem().copy());
                admin.setPos(owner.position());
                level.addNewPlayer(admin);
                var handle = DeploymentAccess.open(admin, HardpointProvider.TOOL, InteractionHand.MAIN_HAND).orElseThrow();
                var before = DeploymentAccess.read(admin, handle, room);
                var red = before.elements().stream().filter(e -> e.scope().equals("red")).findFirst().orElseThrow();
                var moved = new Element(red.id(), red.layer(), red.scope(), red.anchors(), red.yaw() + i + 10, 0, red.fields());
                var layer = HardpointProvider.INSTANCE.descriptor().layer(red.layer());
                var range = new DeploymentRange(before.first(), before.second().above(), null, null);
                var delta = new DeploymentDelta(room, before.revision(), before.fingerprint(), range,
                        List.of(DeploymentDelta.Edit.put(Action.ROTATE, layer, moved, Map.of())));
                var r = new Request(admin, handle, UUID.randomUUID(), delta, new ArrayList<>());
                writers.add(r);
                for (int request = 0; request < 2; request++) {
                    var result = DeploymentAccess.save(admin, handle, r.id(), delta, r.receipts()::add);
                    test.assertTrue(result.error().equals("queued"), "Queue + immediate replay " + result);
                }
                if (i == 4) admin.getMainHandItem().getOrCreateTag().putInt("changed", 1);
            }
        });
        var rejected = new ArrayList<DeploymentResult>();
        var saved = new ArrayList<String>();
        sequence.thenExecuteAfter(21, () -> {
            var first = writers.get(0);
            for (int i = 0; i < writers.size(); i++) {
                var attempt = writers.get(i);
                if (i == 4) {
                    test.assertTrue(attempt.receipts().isEmpty(), "Modified NBT must cancel the queued write");
                    continue;
                }
                test.assertTrue(attempt.receipts().size() == 1, "One callback per operation " + attempt.receipts());
                var result = attempt.receipts().get(0);
                test.assertTrue(i == 0 ? result.success() : result.error().equals("stale"),
                        "One winner, three revision conflicts " + result);
                DeploymentAccess.close(attempt.player(), attempt.handle());
            }
            var renewed = DeploymentAccess.open(first.player(), HardpointProvider.TOOL, InteractionHand.MAIN_HAND).orElseThrow();
            var receipt = DeploymentAccess.status(first.player(), renewed, room, first.id(), DeploymentAccess.digest(first.delta()));
            test.assertTrue(receipt.equals(first.receipts().get(0)), "Reconnect must recover receipt " + receipt);
            var current = DeploymentAccess.read(first.player(), renewed, room);
            test.assertTrue(current.revision().equals(receipt.revision()) && current.second().equals(first.delta().range().second())
                    && current.elements().contains(first.delta().edits().get(0).value()), "Atomic rotation and height");
            var summary = MapManagementService.deploymentSummary(server, room, receipt.revision());
            test.assertTrue(summary.status().equals("ready") && summary.counts().stream().map(DeploymentSummary.Count::count)
                    .toList().equals(List.of(1, 1, 2, 2)), "Deployment summary " + summary);
            saved.add(contents(file));
            var unsafe = new DeploymentRange(current.first().above(3), current.second(), null, null);
            var delta = new DeploymentDelta(room, current.revision(), current.fingerprint(), unsafe, List.of());
            var result = DeploymentAccess.save(first.player(), renewed, UUID.randomUUID(), delta, rejected::add);
            test.assertTrue("queued".equals(result.error()), "Range rejection should be checked on the queue " + result);
        });
        sequence.thenExecuteAfter(21, () -> {
            try {
                test.assertTrue(rejected.size() == 1 && rejected.get(0).error().equals("outside_range"),
                        "Shrink must detect points outside range " + rejected);
                test.assertTrue(contents(file).equals(saved.get(0)) && MapManagementService.revision(server, room)
                        .equals(writers.get(0).receipts().get(0).revision()), "Rejected shrink changed file or revision");
                System.out.println("Hardpoint: 4 writers, 1 publication, 3 stale, 1 NBT cancellation, duplicate replay, "
                        + "reconnected session, mixed resize + rotate, preserved file on invalid shrink");
            } finally {
                for (var writer : writers) {
                    com.cdp.codpattern.app.match.deployment.DeploymentSessionService.logout(
                            new net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent(writer.player()));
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
