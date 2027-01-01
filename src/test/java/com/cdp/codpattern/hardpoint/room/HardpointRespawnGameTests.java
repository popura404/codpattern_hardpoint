package com.cdp.codpattern.hardpoint.room;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import java.util.List;

/** Scenario geometry: two safe, same-height points five blocks apart. */
public final class HardpointRespawnGameTests {
    private HardpointRespawnGameTests() {}

    public static void check(GameTestHelper test, HardpointMap map, ServerPlayer red, ServerPlayer blue, BlockPos home) {
        var candidates = map.deployment().dynamicSpawns();
        var west = candidates.get(0);
        var east = candidates.get(1);
        var pool = new HardpointRespawns();
        blue.setPos(Vec3.atBottomCenterOf(home.offset(0, 0, 2)));
        red.setPos(Vec3.atBottomCenterOf(home));
        test.assertTrue(pool.rank(red, "red", candidates, List.of(), List.of(blue), null)
                .equals(List.of(east, west)), "Enemy pressure should disfavor nearby candidates");
        blue.setPos(Vec3.atBottomCenterOf(home.offset(9, 0, 2)));
        test.assertTrue(pool.rank(red, "red", List.of(east, west), List.of(blue), List.of(), null)
                .equals(List.of(west, east)), "The ally anchor should favor a point near its target distance");
        test.assertTrue(pool.rank(red, "red", candidates, List.of(), List.of(), new AABB(west.getPosition()))
                .equals(List.of(east, west)), "Prefer candidates outside the active hill");
        pool.death("red", red);
        test.assertTrue(pool.rank(red, "red", candidates, List.of(), List.of(), null)
                .equals(List.of(east, west)), "Avoid recent friendly deaths");
        pool.clear();
    }
}
