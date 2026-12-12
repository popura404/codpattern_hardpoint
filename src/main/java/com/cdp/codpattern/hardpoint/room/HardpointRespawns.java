package com.cdp.codpattern.hardpoint.room;

import com.cdp.codpattern.hardpoint.storage.HardpointDeployment;
import com.phasetranscrystal.fpsmatch.core.data.SpawnPointData;
import com.phasetranscrystal.fpsmatch.core.map.SpawnSafetyValidator;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;

/** Ranks shared points with the same safety rules for both teams. */
final class HardpointRespawns {
    private static final int DEATH_MEMORY_TICKS = 160;
    private final ArrayDeque<Death> deaths = new ArrayDeque<>();

    private record Death(String team, Vec3 position, long tick) {}
    private record Candidate(SpawnPointData point, boolean exposed, double score) {}

    void death(String team, ServerPlayer player) {
        deaths.addLast(new Death(team, player.position(), player.serverLevel().getGameTime()));
        if (deaths.size() > 48) deaths.removeFirst();
    }

    void clear() { deaths.clear(); }

    List<SpawnPointData> rank(ServerPlayer player, String team, List<SpawnPointData> points,
                              List<ServerPlayer> friends, List<ServerPlayer> enemies, AABB hill) {
        var level = player.serverLevel();
        long tick = level.getGameTime();
        while (!deaths.isEmpty() && tick - deaths.getFirst().tick() >= DEATH_MEMORY_TICKS) deaths.removeFirst();
        return points.stream()
                .filter(point -> HardpointDeployment.isSafeAt(level, point)
                        && SpawnSafetyValidator.isSafe(level, player, point))
                .map(point -> score(level, point, team, friends, enemies, hill, tick))
                .sorted(Comparator.comparing(Candidate::exposed).thenComparing(Comparator.comparingDouble(Candidate::score).reversed()))
                .map(Candidate::point).toList();
    }

    private Candidate score(ServerLevel level, SpawnPointData point, String team, List<ServerPlayer> friends,
                            List<ServerPlayer> enemies, AABB hill, long tick) {
        Vec3 position = Vec3.atBottomCenterOf(point.getPosition());
        double nearestEnemy = 40;
        boolean seen = false;
        for (ServerPlayer enemy : enemies) {
            double distance = enemy.position().distanceTo(position);
            nearestEnemy = Math.min(nearestEnemy, distance);
            if (distance <= 32 && (canSee(level, enemy, position.add(0, 1.62, 0))
                    || canSee(level, enemy, position.add(0, .9, 0)))) seen = true;
        }

        double anchor = 0;
        for (ServerPlayer friend : friends) {
            double distance = friend.position().distanceTo(position);
            anchor = Math.max(anchor, Math.max(0, 14 - Math.abs(distance - 9)));
        }

        double danger = 0;
        for (Death death : deaths) {
            if (!death.team().equals(team)) continue;
            double remaining = 1 - (tick - death.tick()) / (double) DEATH_MEMORY_TICKS;
            danger = Math.max(danger, remaining * Math.max(0, 16 - position.distanceTo(death.position())));
        }
        double objectiveDistance = hill == null ? 0 : Math.sqrt(hill.distanceToSqr(position));
        boolean insideHill = hill != null && hill.contains(position);
        double score = nearestEnemy * 1.8 + anchor - danger * 1.4
                - Math.abs(objectiveDistance - 18) * .2 - (insideHill ? 20 : 0) - (seen ? 28 : 0);
        return new Candidate(point, insideHill || seen || nearestEnemy < 8, score);
    }

    private static boolean canSee(ServerLevel level, ServerPlayer enemy, Vec3 point) {
        return level.clip(new ClipContext(enemy.getEyePosition(), point, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, enemy)).getType() == HitResult.Type.MISS;
    }
}
