package com.talhanation.recruits.entities.ai.commander.battle;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.BowmanEntity;
import com.talhanation.recruits.entities.CrossBowmanEntity;
import com.talhanation.recruits.entities.HorsemanEntity;
import com.talhanation.recruits.entities.ICompanion;
import com.talhanation.recruits.entities.IRangedRecruit;
import com.talhanation.recruits.entities.NomadEntity;
import com.talhanation.recruits.entities.RecruitShieldmanEntity;
import com.talhanation.recruits.entities.SiegeEngineerEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraftforge.common.ToolActions;

/**
 * What a soldier is good for in a battle - by what he is, not by what he holds. The item only decides for
 * recruits of other mods and for players and mobs.
 */
public enum ArmyRole {
    SHIELD(1.2D),
    INFANTRY(1.0D),
    RANGED(1.1D),
    CAVALRY(1.5D),
    HORSE_ARCHER(1.4D),
    SIEGE(0.3D),
    /** Companions without a place in the line: messenger, scout, governor. */
    SUPPORT(0.3D);

    /** How much one soldier of this role counts in {@link ForceEstimator}. */
    public final double weight;

    ArmyRole(double weight) {
        this.weight = weight;
    }

    public boolean isMelee() {
        return this == SHIELD || this == INFANTRY;
    }

    public boolean isMounted() {
        return this == CAVALRY || this == HORSE_ARCHER;
    }

    public boolean shoots() {
        return this == RANGED || this == HORSE_ARCHER;
    }

    /** Worth hunting for cavalry and archers: those who hurt from afar. */
    public boolean isPriorityTarget() {
        return this == RANGED || this == HORSE_ARCHER || this == SIEGE;
    }

    /**
     * The role, and a recruit who could shoot but has no arrows (or no bow) is infantry or cavalry until he has
     * some again: the commander sends him into the melee instead of leaving him in the rear.
     */
    public static ArmyRole of(LivingEntity entity) {
        ArmyRole role = byType(entity);
        if (role.shoots() && entity instanceof IRangedRecruit ranged && !ranged.canShootNow()) {
            return role == HORSE_ARCHER ? CAVALRY : INFANTRY;
        }
        return role;
    }

    private static ArmyRole byType(LivingEntity entity) {
        boolean mounted = entity.getVehicle() != null;

        // subclasses first: a nomad is a bowman, a horseman a shieldman, and every leader, messenger and scout a bowman
        if (entity instanceof SiegeEngineerEntity) return SIEGE;
        if (entity instanceof ICompanion) return SUPPORT;
        if (entity instanceof NomadEntity) return mounted ? HORSE_ARCHER : RANGED;
        if (entity instanceof HorsemanEntity) return mounted ? CAVALRY : SHIELD;
        if (entity instanceof RecruitShieldmanEntity) return SHIELD;
        if (entity instanceof BowmanEntity || entity instanceof CrossBowmanEntity) return RANGED;

        boolean ranged = holdsRangedWeapon(entity) || (!(entity instanceof AbstractRecruitEntity) && entity instanceof RangedAttackMob);
        if (mounted) return ranged ? HORSE_ARCHER : CAVALRY;
        if (ranged) return RANGED;
        if (holdsShield(entity)) return SHIELD;
        return INFANTRY;
    }

    private static boolean holdsRangedWeapon(LivingEntity entity) {
        return entity.getMainHandItem().getItem() instanceof ProjectileWeaponItem;
    }

    private static boolean holdsShield(LivingEntity entity) {
        ItemStack offhand = entity.getOffhandItem();
        return !offhand.isEmpty() && offhand.canPerformAction(ToolActions.SHIELD_BLOCK);
    }
}
