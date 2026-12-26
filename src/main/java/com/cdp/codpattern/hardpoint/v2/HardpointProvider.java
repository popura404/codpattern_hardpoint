package com.cdp.codpattern.hardpoint.v2;

import com.cdp.codpattern.app.match.deployment.api.*;
import com.cdp.codpattern.app.match.deployment.api.DeploymentData.Element;
import com.cdp.codpattern.app.match.deployment.api.DeploymentDescriptor.*;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.hardpoint.storage.*;
import com.google.gson.JsonObject;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;

import java.nio.charset.StandardCharsets;
import java.util.*;

enum HardpointProvider implements DeploymentProvider, DeploymentReader {
    INSTANCE;

    static final ResourceLocation TOOL = ResourceLocation.fromNamespaceAndPath(HardpointAddon.MOD_ID, "deployment_tool");
    private static final Set<Access> ACCESS = EnumSet.allOf(Access.class);
    private static final DeploymentDescriptor DESCRIPTOR = new DeploymentDescriptor(
            HardpointAddon.GAME_TYPE, ResourceLocation.fromNamespaceAndPath(HardpointAddon.MOD_ID, "hardpoint"),
            1, true, true, List.of(
                    spawns("initial", Scope.TEAM, List.of("red", "blue"), HardpointDeployment.MAX_SPAWNS),
                    spawns("dynamic", Scope.SHARED, List.of("shared"), HardpointDeployment.MAX_SPAWNS * 2),
                    hills()), ACCESS,
            List.of(new DeploymentToolBinding(TOOL, TOOL, Set.of(InteractionHand.MAIN_HAND), ACCESS)));

    private static Layer spawns(String id, Scope scope, List<String> teams, int max) {
        return new Layer("spawns", id, scope, teams, Shape.POINT, Cardinality.MANY, max,
                Map.of("pos", Pick.STANDING), List.of(),
                EnumSet.of(Action.ADD, Action.MOVE, Action.ROTATE, Action.DELETE, Action.CLEAR),
                id.equals("initial") ? "redSpawns,blueSpawns" : "dynamicSpawns", "");
    }

    private static Layer hills() {
        var anchors = new LinkedHashMap<String, Pick>();
        anchors.put("first", Pick.BLOCK);
        anchors.put("second", Pick.BLOCK);
        return new Layer("rotation", "zone", Scope.GLOBAL, List.of("global"), Shape.BOX,
                Cardinality.ORDERED, HardpointDeployment.MAX_ZONES, anchors,
                List.of(new Field("name", Kind.TEXT, true, "", 1, 32, List.of(), "")),
                EnumSet.of(Action.ADD, Action.MOVE, Action.EDIT, Action.DELETE, Action.REORDER, Action.CLEAR),
                "zones", "");
    }

    @Override public DeploymentDescriptor descriptor() { return DESCRIPTOR; }
    @Override public DeploymentReader reader() { return this; }
    @Override public Optional<DeploymentWriter> writer() { return Optional.of(HardpointEdit.INSTANCE); }
    @Override public Optional<DeploymentValidator> validator() { return Optional.of(HardpointEdit.INSTANCE); }

    @Override public DeploymentPickPolicy picking() {
        return (level, layer, anchor, pos, hit) -> {
            if (layer.shape() == Shape.POINT && level instanceof net.minecraft.server.level.ServerLevel server
                    && !HardpointDeployment.isSafeAt(server, new SpawnPointData(server.dimension(), pos, 0, 0)))
                return "unsafe";
            return "";
        };
    }

    @Override public List<Element> read(Context ctx) {
        var map = (HardpointMap) ctx.map();
        return elements(HardpointStorage.INSTANCE.capturePayload(map), ctx.revision());
    }

    @Override public DeploymentSummary summary(Context ctx) {
        var map = (HardpointMap) ctx.map();
        var data = map.deployment();
        return new DeploymentSummary(List.of(
                new DeploymentSummary.Count("initial", "red", data.redSpawns().size()),
                new DeploymentSummary.Count("initial", "blue", data.blueSpawns().size()),
                new DeploymentSummary.Count("dynamic", "shared", data.dynamicSpawns().size()),
                new DeploymentSummary.Count("zone", "global", data.zones().size())),
                // Opening a detail page must not load chunks. Start and the instrument's
                // explicit validation command still perform full terrain safety checks.
                data.missing().isEmpty() ? "ready" : "not_ready");
    }

    static String layer(String array) {
        return switch (array) {
            case "redSpawns", "blueSpawns" -> "initial";
            case "dynamicSpawns" -> "dynamic";
            case "zones" -> "zone";
            default -> throw new IllegalArgumentException("Unknown Hardpoint array " + array);
        };
    }
    static String scope(String array) {
        return switch (array) {
            case "redSpawns" -> "red";
            case "blueSpawns" -> "blue";
            case "dynamicSpawns" -> "shared";
            case "zones" -> "global";
            default -> throw new IllegalArgumentException("Unknown Hardpoint array " + array);
        };
    }

    static String id(JsonObject row, String revision, String array, int index) {
        if (row.has(HardpointDefinition.ID)) return row.get(HardpointDefinition.ID).getAsString();
        String identity = revision + "|" + array + "|" + index;
        return "hp-" + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
    }

    static List<Element> elements(HardpointStorage.MapData source, String revision) {
        var result = new ArrayList<Element>();
        var deployment = source.deployment();
        var doc = source.document();
        for (String array : HardpointDefinition.ARRAYS) {
            var rows = HardpointDefinition.rows(doc, array, deployment);
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i).getAsJsonObject();
                result.add(element(deployment, array, i, id(row, revision, array, i)));
            }
        }
        return List.copyOf(result);
    }

    static Element element(HardpointDeployment deployment, String array, int row, String id) {
        if (array.equals("zones")) {
            var zone = deployment.zones().get(row);
            return new Element(id, "zone", "global",
                    Map.of("first", zone.area().pos1(), "second", zone.area().pos2()),
                    0, 0, Map.of("name", List.of(zone.name())));
        }
        var point = switch (array) {
            case "redSpawns" -> deployment.redSpawns().get(row);
            case "blueSpawns" -> deployment.blueSpawns().get(row);
            case "dynamicSpawns" -> deployment.dynamicSpawns().get(row);
            default -> throw new IllegalArgumentException("Unknown Hardpoint array");
        };
        // Old instruments stored unbounded player yaw. Keep the original number unless edited.
        return new Element(id, layer(array), scope(array), Map.of("pos", point.getPosition()),
                Math.abs(point.getYaw()) <= 360 ? point.getYaw() : Mth.wrapDegrees(point.getYaw()),
                Mth.clamp(point.getPitch(), -90, 90), Map.of());
    }
}
