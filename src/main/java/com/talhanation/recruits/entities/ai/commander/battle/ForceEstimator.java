package com.talhanation.recruits.entities.ai.commander.battle;

import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/**
 * How strong two armies are against each other.
 * <pre>
 * one soldier   q = health share x (1 + armor / 20) x role weight x morale factor
 * an army       S = average q x N^2          (Lanchester: numbers count twice)
 * the ratio     R = S own / S enemy           R = 2: twice as strong
 * </pre>
 * The morale factor follows the effects morale has in the fight (see {@code AbstractRecruitEntity#applyMoralEffects}),
 * so the estimate matches what really happens. Of enemy recruits it is read from those effects, the way anybody
 * looking at them could see it.
 */
public final class ForceEstimator {
    /** The higher army's archers shoot further and better. */
    private static final double HIGH_GROUND_BONUS = 1.15D;
    /** From this much higher on (blocks) a side counts as higher. */
    private static final double HIGH_GROUND_HEIGHT = 3.0D;

    private ForceEstimator() {
    }

    /** One soldier of the own army: his morale is known exactly. */
    public static double ownUnit(LivingEntity entity, ArmyRole role) {
        double morale = 1.0D;
        if (entity instanceof AbstractRecruitEntity recruit) morale = moraleFactor(recruit.getMorale());
        return base(entity, role) * morale;
    }

    /** One enemy: his morale only as far as it shows. */
    public static double enemyUnit(LivingEntity entity, ArmyRole role) {
        return base(entity, role) * visibleMoraleFactor(entity);
    }

    private static double base(LivingEntity entity, ArmyRole role) {
        // a player counts as one soldier, whatever he wears or holds
        if (entity instanceof net.minecraft.world.entity.player.Player) return 1.0D;
        double health = entity.getHealth() / Math.max(1.0F, entity.getMaxHealth());
        double armor = 1.0D + entity.getArmorValue() / 20.0D;
        double weight = role.weight;
        if (role.shoots() && !hasAmmo(entity)) weight = 0.3D;
        return health * armor * weight;
    }

    /** An archer without arrows is worth little - but only where arrows are used up at all. */
    private static boolean hasAmmo(LivingEntity entity) {
        if (!(entity instanceof AbstractRecruitEntity recruit)) return true;
        if (!RecruitsServerConfig.RangedRecruitsNeedArrowsToShoot.get()) return true;
        return recruit.getInventory().hasAnyMatching(stack -> stack.is(ItemTags.ARROWS));
    }

    public static double moraleFactor(float morale) {
        if (morale < 20.0F) return 0.35D;
        if (morale < 40.0F) return 0.7D;
        if (morale >= 90.0F) return 1.25D;
        return 1.0D;
    }

    private static double visibleMoraleFactor(LivingEntity entity) {
        if (!(entity instanceof AbstractRecruitEntity)) return 1.0D;
        MobEffectInstance weakness = entity.getEffect(MobEffects.WEAKNESS);
        if (weakness != null) return weakness.getAmplifier() >= 3 ? 0.35D : 0.7D;
        if (entity.hasEffect(MobEffects.DAMAGE_BOOST) && entity.hasEffect(MobEffects.DAMAGE_RESISTANCE)) return 1.25D;
        return 1.0D;
    }

    /** S of an army: average q times the number squared. */
    public static double strength(List<? extends LivingEntity> units, boolean own, double rangedBonus) {
        if (units.isEmpty()) return 0.0D;
        double sum = 0.0D;
        for (LivingEntity unit : units) {
            ArmyRole role = ArmyRole.of(unit);
            double q = own ? ownUnit(unit, role) : enemyUnit(unit, role);
            if (role.shoots()) q *= rangedBonus;
            sum += q;
        }
        double average = sum / units.size();
        return average * units.size() * units.size();
    }

    /**
     * R, own against enemy strength. The side that stands clearly higher gets a bonus for its archers.
     * @return a big number when the enemy has nobody left, 0 when the own army has nobody
     */
    public static double ratio(List<? extends LivingEntity> own, List<? extends LivingEntity> enemies) {
        double heightDiff = averageY(own) - averageY(enemies);
        double ownBonus = heightDiff >= HIGH_GROUND_HEIGHT ? HIGH_GROUND_BONUS : 1.0D;
        double enemyBonus = heightDiff <= -HIGH_GROUND_HEIGHT ? HIGH_GROUND_BONUS : 1.0D;

        double ownStrength = strength(own, true, ownBonus);
        double enemyStrength = strength(enemies, false, enemyBonus);
        if (enemyStrength <= 0.0D) return ownStrength > 0.0D ? 100.0D : 1.0D;
        return ownStrength / enemyStrength;
    }

    private static double averageY(List<? extends LivingEntity> units) {
        if (units.isEmpty()) return 0.0D;
        double sum = 0.0D;
        for (LivingEntity unit : units) sum += unit.getY();
        return sum / units.size();
    }
}
