package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentValidator;
import com.cdp.codpattern.app.match.deployment.api.DeploymentWriter;
import com.cdp.codpattern.hardpoint.storage.HardpointDefinition;
import com.cdp.codpattern.hardpoint.storage.HardpointDeployment;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage.MapData;
import com.cdp.codpattern.hardpoint.storage.HardpointZone;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.phasetranscrystal.fpsmatch.core.data.AreaData;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointKind;
import net.minecraft.core.BlockPos;

import java.util.*;

import static com.cdp.codpattern.hardpoint.v2.HardpointProvider.*;

enum HardpointEdit implements DeploymentWriter, DeploymentValidator {
    INSTANCE;

    @Override public Prepared prepare(Base base, Candidate after) {
        // Native runtime retains the full, unmodified source, including optional fields.
        // Any discrepancy means a file changed outside the selected live instance.
        HardpointDefinition.requireSame(base.persisted(), base.runtime());
        var previous = MapData.read(base.persisted());
        if (!previous.mapName().equals(base.room().mapName()) || !previous.levelName().toString().equals(base.dimension())
                || !elements(previous, base.revision()).equals(base.elements()))
            throw new IllegalArgumentException("Hardpoint baseline mismatch");
        var source = previous.document();
        var area = new AreaData(after.first(), after.second());
        if (!area.equals(previous.areaData())) HardpointDefinition.area(source.getAsJsonObject("areaData"), area);
        var deployment = previous.deployment();
        // Resolve the default from the untouched native document, before writing either team.
        boolean freezeDefault = !source.has("dynamicSpawns") && after.touchedLayers().contains("initial");
        if (freezeDefault) source.add("dynamicSpawns", HardpointDefinition.rows(source, "dynamicSpawns", deployment));
        for (String array : HardpointDefinition.ARRAYS) {
            var key = new ScopeKey(layer(array), scope(array));
            var old = group(base.elements(), key);
            var next = group(after.elements(), key);
            boolean touched = after.touchedScopes().contains(key)
                    || after.touchedScopes().isEmpty() && after.touchedLayers().contains(key.layer());
            if (!touched && !old.equals(next)) throw new IllegalArgumentException("Unexpected Hardpoint layer change");
            if (!touched && !(freezeDefault && array.equals("dynamicSpawns"))) continue;
            var rows = HardpointDefinition.rows(source, array, deployment);
            var byId = new HashMap<String, Integer>();
            for (int i = 0; i < old.size(); i++) {
                if (byId.put(old.get(i).id(), i) != null) throw new IllegalArgumentException("Duplicate Hardpoint ID");
            }
            var changed = new JsonArray();
            for (var item : next) {
                var idx = byId.get(item.id());
                var original = idx == null ? null : old.get(idx);
                var row = idx == null ? new JsonObject() : rows.get(idx).getAsJsonObject();
                row.addProperty(HardpointDefinition.ID, item.id());
                if (!item.equals(original)) {
                    if (array.equals("zones")) {
                        if (original == null || !item.anchors().equals(original.anchors())) {
                            var box = row.has("area") ? row.getAsJsonObject("area") : new JsonObject();
                            HardpointDefinition.area(box, new AreaData(item.anchors().get("first"), item.anchors().get("second")));
                            row.add("area", box);
                        }
                        if (original == null || !item.fields().equals(original.fields()))
                            row.addProperty("name", item.fields().get("name").get(0).strip());
                    } else {
                        if (original == null) {
                            row.addProperty("Dimension", base.dimension());
                            if (array.equals("dynamicSpawns"))
                                row.addProperty("Kind", SpawnPointKind.DYNAMIC_CANDIDATE.serializedName());
                        }
                        if (original == null || !item.anchors().equals(original.anchors()))
                            row.add("Position", BlockPos.CODEC.encodeStart(JsonOps.INSTANCE,
                                    item.anchors().get("pos")).result().orElseThrow());
                        if (original == null || item.yaw() != original.yaw()) row.addProperty("Yaw", item.yaw());
                        if (original == null || item.pitch() != original.pitch()) row.addProperty("Pitch", item.pitch());
                    }
                }
                changed.add(row);
            }
            source.add(array, changed);
        }
        return new Prepared(source, source.deepCopy());
    }

    static List<Element> group(List<Element> elements, ScopeKey key) {
        return elements.stream().filter(e -> e.layer().equals(key.layer()) && e.scope().equals(key.scope())).toList();
    }

    @Override public List<Issue> validate(Prepared prepared, Candidate after, Purpose purpose) {
        var problems = new ArrayList<Issue>();
        if (purpose == Purpose.START) {
            var data = MapData.read(prepared.persisted());
            var layout = data.deployment();
            for (String key : layout.missing()) problems.add(issue(key, "", ""));
            return problems;
        }
        var names = new HashSet<String>();
        var initial = new HashSet<BlockPos>();
        var shared = new HashSet<BlockPos>();
        var bounds = new AreaData(after.first(), after.second()).getBlockInclusiveAABB();
        for (var item : after.elements()) {
            if (item.layer().equals("zone")) {
                var raw = item.fields().get("name").get(0);
                var name = raw.strip();
                if (!HardpointZone.validName(raw))
                    problems.add(issue("invalid_name", item.id(), "name"));
                if (!names.add(name.toLowerCase(Locale.ROOT))) problems.add(issue("duplicate_name", item.id(), "name"));
                var area = HardpointZone.captureArea(new AreaData(item.anchors().get("first"), item.anchors().get("second")));
                if (!bounds.contains(area.pos1().getCenter()) || !bounds.contains(area.pos2().getCenter()))
                    problems.add(issue("outside", item.id(), "second"));
            } else {
                var pos = item.anchors().get("pos");
                if (!bounds.contains(pos.getCenter())) problems.add(issue("outside", item.id(), "pos"));
                if (!(item.layer().equals("dynamic") ? shared : initial).add(pos))
                    problems.add(issue("duplicate_spawn", item.id(), "pos"));
            }
        }
        if (problems.isEmpty()) {
            HardpointDefinition.requireSame(prepared.runtime(), prepared.persisted());
            MapData.read(prepared.persisted());
        }
        return List.copyOf(problems);
    }

    private static Issue issue(String key, String element, String field) {
        return new Issue(key, HardpointDeployment.PREFIX + key, List.of(), element, field);
    }
}
