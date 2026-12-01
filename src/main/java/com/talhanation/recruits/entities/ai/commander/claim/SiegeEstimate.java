package com.talhanation.recruits.entities.ai.commander.claim;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.ai.commander.battle.ArmyRole;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.entities.ai.commander.battle.ForceEstimator;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/**
 * How likely a siege succeeds, and why.
 * <pre>
 * must:  army at least 1.5 x the siege threshold
 *        an open way in, or a catapult with enough explosion pots for the wall (3 per block of thickness)
 *        food for the army (carried, or an upkeep to fetch it from)
 * R_eff  = R x wall factor          R: own strength against the defenders, who count 1.5 times behind their walls
 *                                   wall factor: open 1.0, breach 0.8, no breach 0.5
 * P      = R_eff^3 / (1 + R_eff^3)  (the logistic curve 1 / (1 + e^(-3 ln R_eff)))
 * </pre>
 * If the expected losses would leave fewer soldiers than the threshold, P is at most 0.3: the army could win the
 * fight and still not hold the siege.
 */
public final class SiegeEstimate {
    public enum Level { HIGH, MEDIUM, LOW }

    /** The defenders fight from their claim. */
    private static final double DEFENDER_BONUS = 1.5D;

    public final double chance;
    public final Level level;
    /** A must is missing: the attack cannot be ordered. */
    public final boolean blocked;
    /** The main reason for the estimate, shown to the owner. */
    public final Component reason;

    private SiegeEstimate(double chance, Level level, boolean blocked, Component reason) {
        this.chance = chance;
        this.level = level;
        this.blocked = blocked;
        this.reason = reason;
    }

    public int percent() {
        return (int) Math.round(this.chance * 100.0D);
    }

    /**
     * @param own          the soldiers who are here, and the commander
     * @param seen         defenders the army can see: their kind and state are known
     * @param estimated    how many defenders the commander believes there are (with the error of the scouting)
     * @param wall         what the scouting found out about the way in
     * @param wallAmmo     explosion pots of all engineers on a catapult
     * @param catapults    engineers sitting on a catapult
     * @param hasFood      somebody carries food or there is an upkeep
     * @param threshold    attackers needed in the claim for a siege
     */
    public static SiegeEstimate compute(List<LivingEntity> own, List<LivingEntity> seen, int estimated, WallScout wall,
                                        int wallAmmo, int catapults, boolean hasFood, int threshold, CommanderRisk risk) {
        int soldiers = 0;
        for (LivingEntity unit : own) {
            if (unit instanceof AbstractRecruitEntity && ArmyRole.of(unit) != ArmyRole.SUPPORT) soldiers++;
        }

        if (soldiers < Math.ceil(threshold * 1.5D)) {
            return blocked(Component.translatableWithFallback("chat.recruits.text.commander_siege_reason_army",
                    "too few soldiers: %s, at least %s are needed", soldiers, (int) Math.ceil(threshold * 1.5D)));
        }
        if (wall.getAccess() == WallScout.Access.CLOSED) {
            return blocked(Component.translatableWithFallback("chat.recruits.text.commander_siege_reason_closed",
                    "no gate, no gap, and the wall cannot be broken"));
        }
        if (wall.getAccess() == WallScout.Access.BREACH) {
            int needed = wall.getThickness() * WallScout.SHOTS_PER_BLOCK;
            if (catapults == 0) {
                return blocked(Component.translatableWithFallback("chat.recruits.text.commander_siege_reason_no_catapult",
                        "the claim is walled and no engineer sits on a catapult"));
            }
            if (wallAmmo < needed) {
                return blocked(Component.translatableWithFallback("chat.recruits.text.commander_siege_reason_ammo",
                        "too few explosion pots for a wall %s blocks thick: %s of %s", wall.getThickness(), wallAmmo, needed));
            }
        }
        if (!hasFood) {
            return blocked(Component.translatableWithFallback("chat.recruits.text.commander_siege_reason_food",
                    "no food and no upkeep"));
        }

        // own strength against the defenders: those seen as they are, the others as plain infantry
        double ownStrength = ForceEstimator.strength(own, true, 1.0D);
        double seenAverage = 1.0D;
        if (!seen.isEmpty()) {
            double sum = 0.0D;
            for (LivingEntity defender : seen) sum += ForceEstimator.enemyUnit(defender, ArmyRole.of(defender));
            seenAverage = sum / seen.size();
        }
        int defenders = Math.max(estimated, seen.size());
        double enemyStrength = seenAverage * defenders * defenders * DEFENDER_BONUS;
        double ratio = enemyStrength <= 0.0D ? 100.0D : ownStrength / enemyStrength;

        double wallFactor = switch (wall.getAccess()) {
            case OPEN -> 1.0D;
            case BREACH -> 0.8D;
            case CLOSED -> 0.5D;
        };
        double effective = ratio * wallFactor;
        double cubed = effective * effective * effective;
        double chance = cubed / (1.0D + cubed);

        Component reason = Component.translatableWithFallback("chat.recruits.text.commander_siege_reason_ratio",
                "about %s defenders, ratio of strength %s", defenders, String.format("%.1f", effective));

        // can the army still hold the siege after its losses?
        double losses = soldiers * Math.min(0.9D, 0.5D / Math.max(0.01D, effective));
        if (soldiers - losses < threshold && chance > 0.3D) {
            chance = 0.3D;
            reason = Component.translatableWithFallback("chat.recruits.text.commander_siege_reason_losses",
                    "about %s defenders; after the expected losses too few would be left to hold the siege", defenders);
        }
        return new SiegeEstimate(chance, level(chance, risk), false, reason);
    }

    private static SiegeEstimate blocked(Component reason) {
        return new SiegeEstimate(0.0D, Level.LOW, true, reason);
    }

    /** Where high and medium begin, by the risk setting. */
    private static Level level(double chance, CommanderRisk risk) {
        double high = switch (risk) {
            case CAUTIOUS -> 0.75D;
            case NORMAL -> 0.60D;
            case RISKY -> 0.45D;
        };
        double medium = switch (risk) {
            case CAUTIOUS -> 0.45D;
            case NORMAL -> 0.35D;
            case RISKY -> 0.25D;
        };
        if (chance >= high) return Level.HIGH;
        if (chance >= medium) return Level.MEDIUM;
        return Level.LOW;
    }
}
