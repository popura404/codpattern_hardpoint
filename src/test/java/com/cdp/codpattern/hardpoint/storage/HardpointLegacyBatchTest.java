package com.cdp.codpattern.hardpoint.storage;

import com.cdp.codpattern.config.storage.MapStorageRegistration;
import com.cdp.codpattern.hardpoint.storage.HardpointStorage.MapData;
import com.google.gson.JsonObject;
import java.util.List;

public final class HardpointLegacyBatchTest {
    private static final String EXIT = "matchEndTeleportPoint";

    private HardpointLegacyBatchTest() {}

    public static void verify(JsonObject initial) {
        if (!HardpointDefinition.POLICY.requireUnchangedBatchDefinition())
            throw new AssertionError("Batch protection is disabled");
        var registration = new MapStorageRegistration("hardpoint", "codpattern_hardpoint", "hardpoint",
                List.of(), HardpointDefinition.POLICY, null);
        var absent = initial.deepCopy();
        absent.remove(EXIT);
        var moved = initial.deepCopy();
        moved.getAsJsonObject(EXIT).addProperty("Yaw", 31);
        var changed = initial.deepCopy();
        changed.getAsJsonObject(EXIT).addProperty("custom", 99);
        for (var state : List.of(initial, absent, moved, changed)) {
            var snapshot = MapData.read(state);
            for (var disk : List.of(initial, absent, moved, changed)) {
                try {
                    var candidate = registration.prepareDefinition(snapshot.mapName(), disk, snapshot.document());
                    // Compare both round-tripped documents just like the host's opted-in bulk writer.
                    HardpointDefinition.requireSame(MapData.read(disk).document(), MapData.read(candidate).document());
                    if (disk != state) throw new AssertionError("Bulk save accepted external exit edits");
                } catch (IllegalStateException conflict) {
                    if (disk == state || !"Hardpoint source changed on disk".equals(conflict.getMessage())) throw conflict;
                }
            }
        }
        // The independent management path may still move, clear and set the destination.
        HardpointDefinition.requireSame(moved, registration.prepareDefinition("test", initial, moved));
        HardpointDefinition.requireSame(absent, registration.prepareDefinition("test", moved, absent));
        HardpointDefinition.requireSame(initial, registration.prepareDefinition("test", absent, initial));
        System.out.println("Hardpoint legacy bulk: accepted 4 unchanged snapshots, rejected 12 external exit edits; explicit edits passed");
    }
}
