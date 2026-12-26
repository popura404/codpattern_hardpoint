package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.DeploymentCreation;
import com.cdp.codpattern.app.match.deployment.DeploymentPicking;
import com.cdp.codpattern.app.match.deployment.DeploymentPicking.Hit;
import com.cdp.codpattern.app.match.deployment.DeploymentResult;
import com.cdp.codpattern.app.match.deployment.api.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Edit;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDelta.Key;
import com.cdp.codpattern.app.match.management.EndTeleportService;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.HardpointModeModule;
import com.cdp.codpattern.hardpoint.deploy.HardpointInstrument;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.hardpoint.storage.HardpointDefinition.Change;
import com.cdp.codpattern.hardpoint.storage.HardpointDeployment;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.BiFunction;

import static com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.Action.*;
import static com.cdp.codpattern.hardpoint.v2.HardpointProvider.*;

/** The map editor and the Ctrl+right-click instrument submit to the same host queue. */
public final class HardpointV2 extends HardpointModeModule implements HardpointInstrument {
    @Override public List<DeploymentProvider> deploymentProviders() { return List.of(HardpointProvider.INSTANCE); }
    @Override public Optional<HardpointInstrument> instrument() { return Optional.of(this); }

    @Override public DeploymentResult create(ServerPlayer p, UUID op, String name, Hit first, Hit second,
                                              Consumer<DeploymentResult> callback) {
        var request = new DeploymentCreation(HardpointAddon.GAME_TYPE, name, first, second, null, null);
        return submit(p, callback, (handle, done) -> DeploymentAccess.create(p, handle, op, request, done));
    }

    @Override public DeploymentResult save(ServerPlayer player, UUID op, HardpointMap map, String revision,
                                           HardpointDeployment after, Change change, Hit first, Hit second,
                                           Consumer<DeploymentResult> callback) {
        return submit(player, callback, (handle, done) ->
                save(player, handle, op, map, revision, after, change, first, second, done));
    }

    private static DeploymentResult submit(ServerPlayer player, Consumer<DeploymentResult> callback,
            BiFunction<DeploymentAccess.Handle, Consumer<DeploymentResult>, DeploymentResult> request) {
        var token = DeploymentAccess.open(player, TOOL, InteractionHand.MAIN_HAND);
        if (token.isEmpty()) return DeploymentResult.fail("rate_limited");
        var handle = token.get();
        boolean queued = false;
        try {
            var result = request.apply(handle, receipt -> {
                try { callback.accept(receipt); }
                finally { DeploymentAccess.close(player, handle); }
            });
            queued = "queued".equals(result.error());
            return result;
        } finally {
            if (!queued) DeploymentAccess.close(player, handle);
        }
    }

    private static DeploymentResult save(ServerPlayer player, DeploymentAccess.Handle handle, UUID op,
            HardpointMap map, String revision, HardpointDeployment after, Change change, Hit first, Hit second,
            Consumer<DeploymentResult> callback) {
        var room = map.roomId();
        if (map.getMapTeams().hasMembers()) return DeploymentResult.fail("write_blocked");
        after.validateChange(map, map.deployment());
        if (change.array().equals("matchEndTeleportPoint")) {
            // The management service also permits an exit outside the arena or in another dimension.
            if (after.endPoint().isPresent() && (first == null || !DeploymentPicking.verify(player, first, true).isEmpty()))
                return DeploymentResult.fail("unsafe");
            var result = after.endPoint().isPresent()
                    ? EndTeleportService.save(player, room, revision, after.endPoint().get())
                    : EndTeleportService.clear(player, room, revision);
            return result.code().equals("saved") || result.code().equals("unchanged")
                    ? new DeploymentResult(room, result.settings().revision(), "") : DeploymentResult.fail(result.code());
        }
        if (player.serverLevel() != map.getServerLevel()) return DeploymentResult.fail("wrong_dimension");
        DeploymentView view;
        try {
            view = DeploymentAccess.read(player, handle, room);
        } catch (IllegalStateException unavailable) {
            if ("rate_limited".equals(unavailable.getMessage())) return DeploymentResult.fail("rate_limited");
            throw unavailable;
        }
        if (!view.blocked().isEmpty()) return DeploymentResult.fail("write_blocked");
        if (!view.revision().equals(revision)) return DeploymentResult.fail("stale");
        String array = change.array();
        var layer = HardpointProvider.INSTANCE.descriptor().layer(layer(array));
        var rows = HardpointEdit.group(view.elements(), new DeploymentWriter.ScopeKey(layer.id(), scope(array)));
        Element old = change.from() < 0 ? null : rows.get(change.from());
        var edits = new ArrayList<Edit>();
        if (change.to() < 0) {
            edits.add(new Edit(DELETE, Key.of(layer, old), null, "", -1, Map.of(), Map.of()));
        } else if (old != null && change.to() != change.from()) {
            var remaining = new ArrayList<>(rows);
            remaining.remove(change.from());
            String relative = change.to() == remaining.size() ? "" : remaining.get(change.to()).id();
            edits.add(new Edit(REORDER, Key.of(layer, old), null, relative, -1, Map.of(), Map.of()));
        } else {
            var id = old == null ? "hp-" + UUID.randomUUID() : old.id();
            var target = element(after, array, change.to(), id);
            var key = Key.of(layer, target);
            if (old == null || !old.anchors().equals(target.anchors())) {
                var proofs = new LinkedHashMap<String, UUID>();
                for (var anchor : layer.anchors().keySet()) {
                    var pos = target.anchors().get(anchor);
                    if (old != null && pos.equals(old.anchors().get(anchor))) continue;
                    var hit = anchor.equals("second") ? second : first;
                    if (hit == null || !DeploymentPicking.verify(player, hit, false).isEmpty()
                            || !pos.equals(DeploymentPicking.target(layer.anchors().get(anchor), hit, null)))
                        return DeploymentResult.fail("invalid_target");
                    proofs.put(anchor, DeploymentAccess.toolPoint(player, handle, room, layer.id(), anchor, pos).proof());
                }
                var moved = old == null ? target
                        : new Element(id, layer.id(), old.scope(), target.anchors(), old.yaw(), old.pitch(), old.fields());
                edits.add(new Edit(old == null ? ADD : MOVE, key, moved, "", -1, Map.of(), proofs));
            }
            if (old != null && !old.fields().equals(target.fields())) edits.add(Edit.put(EDIT, layer, target, Map.of()));
            if (old != null && (target.yaw() != old.yaw() || target.pitch() != old.pitch()))
                edits.add(Edit.put(ROTATE, layer, target, Map.of()));
        }
        if (edits.isEmpty()) return new DeploymentResult(room, revision, "", "no_changes");
        return DeploymentAccess.save(player, handle, op,
                new DeploymentDelta(room, revision, view.fingerprint(), null, edits), callback);
    }
}
