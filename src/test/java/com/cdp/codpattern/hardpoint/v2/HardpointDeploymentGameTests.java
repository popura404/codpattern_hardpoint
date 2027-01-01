package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.*;
import com.cdp.codpattern.app.match.deployment.api.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Edit;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Key;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Access;
import com.cdp.codpattern.app.match.management.MapManagementService;
import com.cdp.codpattern.app.match.model.RoomId;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.network.map.*;
import com.phasetranscrystal.fpsmatch.common.item.FPSMItemRegister;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.*;

import static com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action.*;
import static com.cdp.codpattern.network.map.MapAdminRequestPacket.Operation.SAVE_END_POINT;

/** Actual OPEN, negotiation, ray checks, queue and wire receipts. Stages use separate 20-tick windows. */
public final class HardpointDeploymentGameTests {
    static final DeploymentDescriptor DESCRIPTOR = HardpointProvider.INSTANCE.descriptor();
    static final Set<Access> RIGHTS = Set.of(Access.READ, Access.CREATE, Access.SAVE, Access.RESIZE);
    private final GameTestHelper test;
    private final ServerPlayer player;
    private final RoomId room;
    private final BlockPos home;
    private final DeploymentCreation creation;

    private HardpointDeploymentGameTests(GameTestHelper test, ServerPlayer player, BlockPos home, String name) {
        this.test = test;
        this.player = player;
        this.home = home;
        room = RoomId.of(HardpointAddon.GAME_TYPE, name);
        creation = new DeploymentCreation(room.gameType(), name, hit(home.offset(-1, -1, -1)),
                hit(home.offset(8, 3, 7)), null, null);
    }

    public static void check(GameTestHelper test, GameTestSequence sequence, ServerPlayer admin,
                             ServerPlayer denied, BlockPos home, String name) {
        var scenario = new HardpointDeploymentGameTests(test, admin, home, name);
        sequence.thenExecuteAfter(2, () -> scenario.permissions(denied));
        sequence.thenExecuteAfter(21, scenario::create);
        sequence.thenExecuteAfter(21, scenario::readOnly);
        sequence.thenExecuteAfter(21, scenario::zones);
        sequence.thenExecuteAfter(21, scenario::moveAndReorder);
        sequence.thenExecuteAfter(21, scenario::duplicateName);
        sequence.thenExecuteAfter(21, scenario::initial);
        sequence.thenExecuteAfter(21, scenario::teamCollision);
        sequence.thenExecuteAfter(21, scenario::invalidSpawns);
        sequence.thenExecuteAfter(21, scenario::dynamic);
        sequence.thenExecuteAfter(21, scenario::exit);
    }

    static DeploymentClientGameTests open(GameTestHelper test, ServerPlayer player, ToolSource source) {
        var client = new DeploymentClientGameTests(player, source);
        var capability = client.negotiate().get(HardpointAddon.GAME_TYPE);
        test.assertTrue(capability != null && capability.fingerprint().equals(DESCRIPTOR.fingerprint())
                        && capability.access().equals(RIGHTS), "Incomplete catalog for " + source);
        return client;
    }

    private void permissions(ServerPlayer denied) {
        var legacy = ResourceLocation.parse("codpattern_hardpoint:deployment_tool");
        test.assertTrue(!ForgeRegistries.ITEMS.containsKey(legacy), "Obsolete stack registered");
        var stack = new CompoundTag();
        stack.putString("id", legacy.toString());
        stack.putByte("Count", (byte) 1);
        stack.putByte("Slot", (byte) 0);
        var tag = new CompoundTag();
        tag.putString("selectedMap", room.mapName());
        stack.put("tag", tag);
        var entries = new ListTag();
        entries.add(stack);
        denied.getInventory().load(entries);
        var chest = new ChestBlockEntity(home, Blocks.CHEST.defaultBlockState());
        var data = new CompoundTag();
        data.put("Items", entries);
        chest.load(data);
        var dropped = new ItemEntity(EntityType.ITEM, player.serverLevel());
        var entityData = new CompoundTag();
        entityData.put("Item", stack);
        dropped.readAdditionalSaveData(entityData);
        test.assertTrue(denied.getInventory().getItem(0).isEmpty() && chest.getItem(0).isEmpty()
                        && dropped.getItem().isEmpty() && dropped.isRemoved(), "Unknown item gained a replacement");
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.of(stack));
        deniedOpen(player, ToolSource.MAIN_HAND);
        for (var source : List.of(ToolSource.KEY, ToolSource.MAIN_HAND, ToolSource.OFF_HAND)) {
            if (source.hand() != null) denied.setItemInHand(source.hand(), new ItemStack(FPSMItemRegister.MAP_DEPLOYMENT_TOOL.get()));
            deniedOpen(denied, source);
        }
        denied.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        try (var client = open(test, player, ToolSource.OFF_HAND)) {
            var original = player.getOffhandItem();
            player.setItemInHand(InteractionHand.MAIN_HAND, original);
            player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            test.assertTrue(DeploymentSessionService.authorizedSession(player) == null, "Hand swap kept authorization");
            player.setItemInHand(InteractionHand.OFF_HAND, original);
            test.assertTrue(DeploymentSessionService.authorizedSession(player) == null, "Restoring a stack revived a session");
        }
        player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint T03 removed item in inventory, chest, drop; 4 denied OPEN, swapped hand");
    }

    private void deniedOpen(ServerPlayer who, ToolSource source) {
        DeploymentSessionService.receive(who, new MapToolRequest(MapToolRequest.Action.OPEN, UUID.randomUUID(),
                1, ToolKind.DEPLOYMENT, source, null));
        test.assertTrue(DeploymentSessionService.authorizedSession(who) == null, "Unexpected grant " + source);
    }

    public static void occupied(GameTestHelper test, ServerPlayer player, RoomId room, Runnable joinAndStart) {
        try (var client = open(test, player, ToolSource.KEY)) {
            var empty = client.read(room);
            var first = empty.elements().get(0);
            var deletion = new Edit(DELETE, Key.of(DESCRIPTOR.layer(first.layer()), first), null, "", -1, Map.of(), Map.of());
            var op = UUID.randomUUID();
            var seq = client.submit("save", op, DeploymentDeltaWire.encode(delta(empty, List.of(deletion))));
            test.assertTrue(client.receipt(op, seq).error().equals("queued"), "Empty room did not queue");
            joinAndStart.run();
            client.flush();
            var result = client.receipt(op, seq);
            var view = client.read(room);
            test.assertTrue(result.error().equals("write_blocked") && view.revision().equals(empty.revision())
                    && view.elements().equals(empty.elements()), "Starting a game did not cancel the queued edit " + result);
            test.assertTrue(!view.blocked().isEmpty() && client.save(UUID.randomUUID(), delta(view, List.of(deletion)))
                            .error().equals("write_blocked") && client.read(room).equals(view),
                    "A room with team members accepted an edit");
            com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint queued edit blocked by vote and active room");
        }
    }

    private void create() {
        try (var client = open(test, player, ToolSource.MAIN_HAND)) {
            player.getMainHandItem().getOrCreateTag().putString("legacy", "keep");
            var op = UUID.randomUUID();
            var seq = client.submit("create", op, DeploymentCommands.create(creation));
            test.assertTrue(client.receipt(op, seq).error().equals("queued") && !registered(), "Create must queue");
            client.submit("open", UUID.randomUUID(), new byte[]{1, 2, 3});
            client.submit("grant", UUID.randomUUID(), new byte[0]);
            test.assertTrue(client.session().equals(DeploymentSessionService.authorizedSession(player)),
                    "Obsolete frames replaced a queued session");
            client.flush();
            var saved = client.receipt(op, seq);
            test.assertTrue(saved.success() && saved.room().equals(room) && registered(), "Creation " + saved);
            var base = client.read(room);
            test.assertTrue(base.first().equals(creation.a()) && base.second().equals(creation.b())
                    && base.revision().equals(saved.revision()) && base.elements().isEmpty(), "Marked corners lost");
            test.assertTrue(client.create(op, creation).equals(saved), "Duplicate creation receipt changed");
            var duplicate = UUID.randomUUID();
            test.assertTrue("queued".equals(client.create(duplicate, creation).error()), "Duplicate name queue");
            client.flush();
            test.assertTrue(client.status(room, duplicate, DeploymentCommands.digest(creation), true).error().equals("duplicate_map"),
                    "Duplicate map accepted");
            test.assertTrue("keep".equals(player.getMainHandItem().getOrCreateTag().getString("legacy")), "Tool NBT changed");
        }
    }

    private boolean registered() {
        return FPSMCore.getInstance().isRegistered(room.gameType(), room.mapName());
    }

    private void readOnly() {
        try (var client = new DeploymentClientGameTests(player, ToolSource.KEY)) {
            var foreign = new DeploymentHandshake.Capability(room.gameType(), "0".repeat(64), RIGHTS);
            test.assertTrue(!client.negotiate(List.of(foreign)).containsKey(room.gameType()), "Fingerprint mismatch accepted");
            denied(() -> client.read(room));
            var capability = new DeploymentHandshake.Capability(room.gameType(), DESCRIPTOR.fingerprint(), Set.of(Access.READ));
            test.assertTrue(client.negotiate(List.of(capability)).get(room.gameType()).equals(capability), "READ elevated");
            var view = client.read(room);
            denied(() -> client.create(UUID.randomUUID(), creation));
            denied(() -> client.save(UUID.randomUUID(), delta(view, List.of())));
            test.assertTrue(MapAdminRequestPacket.teleport(SAVE_END_POINT, client.session(), 1, room, view.revision(),
                    exitPoint()).process(player).code() == MapAdminResponsePacket.Code.DENIED,
                    "Deployment grant performed a management write");
            test.assertTrue(MapAdminRequestPacket.clearEndPoint(client.session(), 2, room, view.revision())
                    .process(player).code() == MapAdminResponsePacket.Code.DENIED,
                    "Deployment grant cleared an exit");
        }
    }

    private void denied(Runnable request) {
        try { request.run(); }
        catch (IllegalStateException expected) {
            test.assertTrue("denied".equals(expected.getMessage()), "Wrong rejection " + expected);
            return;
        }
        test.fail("Request exceeded its grant");
    }

    private void zones() {
        try (var client = open(test, player, ToolSource.KEY)) {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STICK));
            var view = client.read(room);
            var a = home.offset(2, -1, 4);
            var b = home.offset(5, -1, 4);
            var edits = List.of(zone("a", "Courtyard", a, a.offset(1, 0, 1)), zone("b", "North", b, b),
                    zone("tmp", "Scratch", a, a));
            var result = commit(test, client, view, edits, "");
            test.assertTrue(result.elements().size() == 3 && map().deployment().zones().get(1).contains(b.above()),
                    "Same-block zone or incomplete layout rejected");
            var roof = home.offset(8, 3, 7);
            commit(test, client, result, List.of(zone("high", "Rooftop", roof, roof)), "outside_range");
        }
    }

    private void moveAndReorder() {
        try (var client = open(test, player, ToolSource.OFF_HAND)) {
            var view = client.read(room);
            var layer = DESCRIPTOR.layer("zone");
            var b = home.offset(6, -1, 4);
            var move = zone("b", "North", b, b.offset(1, 0, 1));
            var rename = zone("b", "Bridge", b, b.offset(1, 0, 1));
            var next = commit(test, client, view, List.of(Edit.put(MOVE, layer, move.value(), move.hits()),
                    Edit.put(EDIT, layer, rename.value(), Map.of()),
                    new Edit(REORDER, move.key(), null, "a", -1, Map.of(), Map.of()),
                    new Edit(DELETE, Key.of(layer, view.elements().get(2)), null, "", -1, Map.of(), Map.of())), "");
            test.assertTrue(next.elements().stream().map(Element::id).toList().equals(List.of("b", "a"))
                    && map().deployment().zones().stream().map(z -> z.name()).toList().equals(List.of("Bridge", "Courtyard")),
                    "Zone names, order or identity lost");
        }
    }

    private void initial() {
        try (var client = open(test, player, ToolSource.KEY)) {
            var view = client.read(room);
            var red = point("r", "red", home.offset(1, 0, 1));
            var blue = point("b1", "blue", home.offset(6, 0, 1));
            commit(test, client, view, List.of(red, blue), "");
            test.assertTrue(map().deployment().dynamicSpawns().isEmpty(), "New map inherited dynamic spawns");
        }
    }

    private void duplicateName() {
        try (var client = open(test, player, ToolSource.KEY)) {
            var view = client.read(room);
            var old = view.elements().get(1);
            var duplicate = new Element(old.id(), old.layer(), old.scope(), old.anchors(), old.yaw(), old.pitch(),
                    Map.of("name", List.of("  bRIDGE ")));
            rejectField(client, view, Edit.put(EDIT, DESCRIPTOR.layer(old.layer()), duplicate, Map.of()),
                    "duplicate_name", "name");
        }
    }

    private void teamCollision() {
        try (var client = open(test, player, ToolSource.MAIN_HAND)) {
            var view = client.read(room);
            var spot = home.offset(1, 0, 1);
            var blue = new Element("b1", "initial", "blue", Map.of("pos", spot), 0, 0, Map.of());
            rejectField(client, view, Edit.put(MOVE, DESCRIPTOR.layer("initial"), blue, Map.of("pos", hit(spot.below()))),
                    "duplicate_spawn", "pos");
        }
    }

    private void rejectField(DeploymentClientGameTests client, DeploymentView view, Edit edit, String code, String field) {
        var op = UUID.randomUUID();
        var seq = client.submit("save", op, DeploymentDeltaWire.encode(delta(view, List.of(edit))));
        test.assertTrue(client.receipt(op, seq).error().equals("queued"), "Invalid field bypassed queue");
        client.flush();
        var receipt = client.receipt(op, seq);
        var issues = client.problems(op);
        test.assertTrue(receipt.error().equals("invalid_target") && issues.stream().anyMatch(i ->
                        i.code().equals(code) && i.severity() == DeploymentProblem.Severity.ERROR
                                && i.element().equals(edit.key().id()) && i.field().equals(field))
                        && client.read(room).equals(view), "Failed field diagnosis " + receipt + " " + issues);
        com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint unchanged after {} {}.{}", code, edit.key().id(), field);
    }

    private void invalidSpawns() {
        try (var client = open(test, player, ToolSource.MAIN_HAND)) {
            var view = client.read(room);
            var position = home.offset(1, 0, 2);
            var point = point("west", "shared", position);
            var level = player.serverLevel();
            level.setBlockAndUpdate(position, Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true));
            try {
                commit(test, client, view, List.of(point), "clearance");
            } finally {
                level.setBlockAndUpdate(position, Blocks.AIR.defaultBlockState());
            }
            test.assertTrue(map().deployment().dynamicSpawns().isEmpty(), "Unsafe spawn changed the map");
        }
    }

    private void dynamic() {
        try (var client = open(test, player, ToolSource.OFF_HAND)) {
            var view = client.read(room);
            var west = point("west", "shared", home.offset(1, 0, 2));
            var east = point("east", "shared", home.offset(6, 0, 2));
            var forged = new Edit(ADD, west.key(), west.value(), "", -1, Map.of(), Map.of("pos", UUID.randomUUID()));
            commit(test, client, view, List.of(forged), "invalid_target");
            var saved = commit(test, client, view, List.of(west, east), "");
            test.assertTrue(saved.elements().size() == 6, "Missing spawns or zones");
        }
    }

    private void exit() {
        try (var client = new DeploymentClientGameTests(player, ToolSource.KEY, ToolKind.MANAGEMENT)) {
            test.assertTrue(client.negotiate().get(room.gameType()).access().equals(Set.of(Access.READ)),
                    "Management acquired write capability");
            denied(() -> client.read(room));
            var result = MapAdminRequestPacket.teleport(SAVE_END_POINT, client.session(), 2, room,
                    MapManagementService.revision(player.server, room), exitPoint()).process(player);
            test.assertTrue(result.code() == MapAdminResponsePacket.Code.OK
                    && map().matchEndTeleportPoint().map(p -> p.getPosition().equals(home)).orElse(false), "Set exit " + result);
            var revision = MapManagementService.revision(player.server, room);
            var missing = MapAdminRequestPacket.teleport(SAVE_END_POINT, client.session(), 3, room, revision, null)
                    .process(player);
            test.assertTrue(missing.code() == MapAdminResponsePacket.Code.ERROR && missing.result().equals("invalid_target")
                    && map().matchEndTeleportPoint().isPresent(), "Missing point cleared the override " + missing);
            var cleared = MapAdminRequestPacket.clearEndPoint(client.session(), 4, room, revision).process(player);
            test.assertTrue(cleared.code() == MapAdminResponsePacket.Code.OK && cleared.result().equals("saved")
                    && map().matchEndTeleportPoint().isEmpty(), "Clear exit " + cleared);
        }
        com.mojang.logging.LogUtils.getLogger().info("PASS Hardpoint T01/T02/T04 keyboard, main, off hand, create and replay, duplicate name, "
                + "3 layers, order, movement, rename, deletion, unsafe and forged points, READ and management isolation");
    }

    private HardpointMap map() {
        return (HardpointMap) FPSMCore.getInstance().getMapByTypeWithName(room.gameType(), room.mapName()).orElseThrow();
    }

    private MapAdminData.EndPoint exitPoint() {
        return new MapAdminData.EndPoint(player.level().dimension().location().toString(), home, 37, 0);
    }

    private DeploymentPicking.Hit hit(BlockPos block) {
        return trace(test, block);
    }

    static DeploymentPicking.Hit trace(GameTestHelper test, BlockPos block) {
        var hit = DeploymentPicking.trace(test.getLevel(), block.getCenter().add(0, 3, 0), new Vec3(0, -1, 0));
        test.assertTrue(hit.valid() && block.equals(hit.block()), "Unexpected trace " + hit + " for " + block);
        return hit;
    }

    private Edit zone(String id, String name, BlockPos first, BlockPos second) {
        var item = new Element(id, "zone", "global", Map.of("first", first, "second", second),
                0, 0, Map.of("name", List.of(name)));
        return Edit.put(ADD, DESCRIPTOR.layer("zone"), item, Map.of("first", hit(first), "second", hit(second)));
    }

    private Edit point(String id, String scope, BlockPos position) {
        var layer = DESCRIPTOR.layer(scope.equals("shared") ? "dynamic" : "initial");
        var item = new Element(id, layer.id(), scope, Map.of("pos", position), 0, 0, Map.of());
        return Edit.put(ADD, layer, item, Map.of("pos", hit(position.below())));
    }

    static DeploymentDelta delta(DeploymentView view, List<Edit> edits) {
        return new DeploymentDelta(view.room(), view.revision(), view.fingerprint(), null, edits);
    }

    static DeploymentView commit(GameTestHelper test, DeploymentClientGameTests client, DeploymentView view,
                                 List<Edit> edits, String expectedError) {
        return commit(test, client, view, edits, expectedError, UUID.randomUUID());
    }

    static DeploymentView commit(GameTestHelper test, DeploymentClientGameTests client, DeploymentView view,
                                 List<Edit> edits, String expectedError, UUID op) {
        var delta = delta(view, edits);
        var seq = client.submit("save", op, DeploymentDeltaWire.encode(delta));
        var queued = client.receipt(op, seq);
        test.assertTrue("queued".equals(queued.error()), "Queue rejected " + queued);
        client.flush();
        var saved = client.receipt(op, seq);
        test.assertTrue(saved.error().equals(expectedError), "Expected [" + expectedError + "] got " + saved);
        var after = client.read(view.room());
        test.assertTrue(expectedError.isEmpty() ? saved.success() && after.revision().equals(saved.revision())
                : after.equals(view), "Unexpected revision after " + saved);
        return after;
    }
}
