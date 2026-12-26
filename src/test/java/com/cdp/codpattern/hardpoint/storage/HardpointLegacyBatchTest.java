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
            throw new AssertionError("Batch protection is disabled on the extended host");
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
                    HardpointDefinition.publishLegacy(snapshot, () -> registration.prepareDefinition(
                            snapshot.mapName(), disk, snapshot.document()));
                    if (disk != state) throw new AssertionError("Legacy bulk save accepted external exit edits");
                } catch (IllegalStateException conflict) {
                    if (disk == state || !"Hardpoint source changed on disk".equals(conflict.getMessage())) throw conflict;
                }
            }
        }
        // Even after rejection, normal management writes must not inherit the bulk guard.
        HardpointDefinition.requireSame(moved, registration.prepareDefinition("test", initial, moved));
        HardpointDefinition.requireSame(absent, registration.prepareDefinition("test", moved, absent));
        HardpointDefinition.requireSame(initial, registration.prepareDefinition("test", absent, initial));
        System.out.println("Hardpoint legacy bulk: accepted 4 unchanged snapshots, rejected 12 external exit edits; explicit edits passed");
    }
}
