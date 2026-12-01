package com.talhanation.recruits.entities.ai.commander.battle;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import net.minecraft.world.entity.LivingEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Who fights whom. Every soldier gets the nearest fitting enemy instead of the old round robin, which sent them
 * across the whole field.
 * <ul>
 *     <li>At most {@link #MAX_MELEE_PER_TARGET} soldiers on foot on one enemy, the others take the next one.</li>
 *     <li>Archers and cavalry rather go for archers and siege engineers.</li>
 *     <li>Who has a living enemy close by keeps him - no switching every two seconds.</li>
 * </ul>
 * Cost: soldiers x enemies distances, about 90 000 with 300 against 300, every two seconds.
 */
public final class TargetAssigner {
    private static final int MAX_MELEE_PER_TARGET = 3;
    /** A soldier keeps an enemy he already fights this close (blocks, squared). */
    private static final double KEEP_SQR = 12.0D * 12.0D;
    /** Archers do not choose enemies further away than this (blocks, squared). */
    private static final double RANGED_REACH_SQR = 56.0D * 56.0D;
    /** A preferred enemy counts as this much nearer (blocks). */
    private static final double PRIORITY_BONUS = 16.0D;

    private TargetAssigner() {
    }

    /**
     * @param own      the soldiers who take part
     * @param enemies  whom they fight
     * @param monsters only monsters: everybody simply takes the nearest
     */
    public static void assign(List<AbstractRecruitEntity> own, List<LivingEntity> enemies, boolean monsters) {
        if (own.isEmpty() || enemies.isEmpty()) return;

        // there is no friendly fire by default: archers also shoot into a melee
        int size = enemies.size();
        ArmyRole[] roles = new ArmyRole[size];
        for (int i = 0; i < size; i++) roles[i] = ArmyRole.of(enemies.get(i));

        Map<LivingEntity, Integer> melee = new HashMap<>();
        for (AbstractRecruitEntity recruit : own) {
            LivingEntity current = recruit.getTarget();
            if (current != null && !ArmyRole.of(recruit).shoots()) melee.merge(current, 1, Integer::sum);
        }

        for (AbstractRecruitEntity recruit : own) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role == ArmyRole.SIEGE || role == ArmyRole.SUPPORT) continue;

            if (keepsTarget(recruit, role, enemies, melee)) continue;

            LivingEntity best = null;
            double bestScore = Double.MAX_VALUE;
            // every enemy has his three already: the nearest one anyway, a soldier under a commander does not
            // look for enemies himself and would stand around otherwise
            LivingEntity nearest = null;
            double nearestSqr = Double.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                LivingEntity enemy = enemies.get(i);
                double distanceSqr = recruit.distanceToSqr(enemy);
                double score = Math.sqrt(distanceSqr);

                if (role.shoots()) {
                    if (distanceSqr > RANGED_REACH_SQR) continue;
                } else if (role.isMelee() && melee.getOrDefault(enemy, 0) >= MAX_MELEE_PER_TARGET) {
                    if (distanceSqr < nearestSqr) {
                        nearestSqr = distanceSqr;
                        nearest = enemy;
                    }
                    continue;
                }
                if (!monsters && (role.shoots() || role.isMounted()) && roles[i].isPriorityTarget()) score -= PRIORITY_BONUS;

                if (score < bestScore) {
                    bestScore = score;
                    best = enemy;
                }
            }
            if (best == null) best = nearest;
            if (best == null) continue; // archers: nobody in reach

            LivingEntity old = recruit.getTarget();
            if (old != null && !role.shoots()) melee.merge(old, -1, Integer::sum);
            if (!role.shoots()) melee.merge(best, 1, Integer::sum);
            recruit.setTarget(best);
        }
    }

    private static boolean keepsTarget(AbstractRecruitEntity recruit, ArmyRole role, List<LivingEntity> enemies, Map<LivingEntity, Integer> melee) {
        LivingEntity current = recruit.getTarget();
        if (current == null || !current.isAlive() || !enemies.contains(current)) return false;
        if (recruit.distanceToSqr(current) > KEEP_SQR) return false;
        return !role.isMelee() || melee.getOrDefault(current, 0) <= MAX_MELEE_PER_TARGET;
    }
}
