package com.talhanation.recruits.entities.ai;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.BowmanEntity;
import com.talhanation.recruits.entities.CrossBowmanEntity;
import com.talhanation.recruits.entities.IRangedRecruit;
import com.talhanation.recruits.util.AttackUtil;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

public class RecruitMeleeAttackGoal extends Goal {
    protected final AbstractRecruitEntity recruit;
    private final double speedModifier;
    private Path path;
    private int pathingCooldown;
    private final double range;
    /** A ranged recruit out of arrows goes at his enemy from this far, like a soldier (blocks). */
    private static final double OUT_OF_AMMO_RANGE = 32.0D;
    /** A ranged recruit who can shoot again lets go of an enemy this much further away than he started (blocks). */
    private static final double BACK_TO_BOW = 3.0D;

    public RecruitMeleeAttackGoal(AbstractRecruitEntity recruit, double speedModifier, double range) {
        this.recruit = recruit;
        this.speedModifier = speedModifier;

        this.range = range;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    public boolean canUse() {
        LivingEntity target = this.recruit.getTarget();

        if (target == null || !target.isAlive()) {
            return false;
        }

        double range = this.engageRange();
        boolean isClose = target.distanceToSqr(this.recruit) <= range * range;
        boolean canSee = this.recruit.getSensing().hasLineOfSight(target);
        if (isClose && canSee && canAttackHoldPos() && recruit.getState() != 3 && !recruit.needsToGetFood() && !recruit.getShouldMount() && !recruit.getShouldMovePos()) {
            double distance = this.recruit.distanceToSqr(target.getX(), target.getY(), target.getZ());
            this.path = this.recruit.getNavigation().createPath(target, 0);
            if (this.path != null) {
                return true;
            } else {
                double reach = AttackUtil.getAttackReachSqr(recruit);
                return (reach >= distance) && canAttackHoldPos();
            }
        }

        return false;
    }

    public boolean canContinueToUse() {
        LivingEntity target = this.recruit.getTarget();
        if (target == null || !target.isAlive()) {
            return false;
        } else if (!this.recruit.getSensing().hasLineOfSight(target)) {
            // Option 2: drop the target when line of sight is lost so the recruit does not keep
            // it queued while behind cover. The move-towards goal is also LoS-gated, so once sight
            // is gone nothing chases; the next search re-acquires only if the target becomes
            // visible again.
            this.recruit.setTarget(null);
            return false;
        } else if (this.prefersBow(target)) {
            // he can shoot and the enemy stepped back: the bow again instead of running after him
            return false;
        } else {
            boolean canAttackHoldPos = canAttackHoldPos();
            boolean needsToGetFood = recruit.needsToGetFood();
            boolean getShouldMount = recruit.getShouldMount();
            boolean getShouldMovePos = recruit.getShouldMovePos();
            return (!(target instanceof Player) || !target.isSpectator() && !((Player) target).isCreative()) && canAttackHoldPos && recruit.getState() != 3 && !needsToGetFood && !getShouldMount && !getShouldMovePos;
        }
    }

    /**
     * An archer keeps his distance and shoots; he fights in melee only who stands right in front of him. Out of
     * arrows (or without a bow) he is a soldier like any other and goes at his enemy.
     */
    private double engageRange() {
        if (this.recruit instanceof IRangedRecruit ranged && this.recruit.getShouldRanged() && !ranged.canShootNow()) {
            return Math.max(this.range, OUT_OF_AMMO_RANGE);
        }
        return this.range;
    }

    private boolean prefersBow(LivingEntity target) {
        if (!(this.recruit instanceof IRangedRecruit ranged) || !this.recruit.getShouldRanged() || !ranged.canShootNow()) return false;
        double leave = this.range + BACK_TO_BOW;
        return target.distanceToSqr(this.recruit) > leave * leave;
    }

    public void start() {
        this.recruit.setAggressive(true);
        this.pathingCooldown = 0;

        this.recruit.switchMainHandItem(itemStack -> itemStack.getItem() instanceof SwordItem || itemStack.getItem() instanceof AxeItem);
    }

    public void stop() {
        LivingEntity target = this.recruit.getTarget();
        if (!EntitySelector.NO_CREATIVE_OR_SPECTATOR.test(target)) {
            this.recruit.setTarget(null);
        }

        if(recruit.getShouldRanged()){
            if(this.recruit instanceof CrossBowmanEntity) this.recruit.switchMainHandItem(itemStack -> itemStack.getItem() instanceof CrossbowItem);
            if(this.recruit instanceof BowmanEntity) this.recruit.switchMainHandItem(itemStack -> itemStack.getItem() instanceof BowItem);
        }

        this.recruit.setAggressive(false);
        if (!recruit.isFollowing()) this.recruit.getNavigation().stop();
    }

    public void tick() {
        if (this.pathingCooldown > 0) this.pathingCooldown--;

        this.recruit.tryJumpOverTerrain();

        LivingEntity target = this.recruit.getTarget();
        if (target != null && target.isAlive()) {
            this.recruit.getLookControl().setLookAt(target, 30.0F, 30.0F);
            double distanceToTarget = this.recruit.distanceToSqr(target.getX(), target.getY(), target.getZ());
            double reach = AttackUtil.getAttackReachSqr(recruit);

            boolean canSee = this.recruit.getSensing().hasLineOfSight(target);
            boolean isNotFollowing = !recruit.isFollowing();
            boolean coolDownElapsed = this.pathingCooldown <= 0;

            if (distanceToTarget <= reach && canSee) {
                if (isNotFollowing) this.recruit.getNavigation().stop();
                AttackUtil.performAttack(this.recruit, target);
            }
            else if (canSee && isNotFollowing && coolDownElapsed && !recruit.holdFormation) {
                this.pathingCooldown = 4 + this.recruit.getRandom().nextInt(4);

                if (distanceToTarget > 2024.0D) {
                    this.pathingCooldown += 10;
                } else if (distanceToTarget > 256.0D) {
                    this.pathingCooldown += 5;
                }
                this.recruit.getNavigation().moveTo(target, this.speedModifier);
            }
            else if (recruit.holdFormation && coolDownElapsed) {
                // in a closed line he runs after nobody, but keeps his place in it: the line brings him to the enemy
                Vec3 pos = recruit.getHoldPos();
                if (pos != null && recruit.distanceToSqr(pos) > HOLD_PLACE_SQR) {
                    this.pathingCooldown = 5;
                    this.recruit.getNavigation().moveTo(pos.x, pos.y, pos.z, this.recruit.moveSpeed);
                }
            }
        }
    }

    /** Further than this from his place in a held line he steps back into it (blocks, squared). */
    private static final double HOLD_PLACE_SQR = 1.5D * 1.5D;

    private boolean canAttackHoldPos() {
        Vec3 pos = recruit.getHoldPos();
        LivingEntity target = this.recruit.getTarget();
        if (target != null && pos != null && recruit.getShouldHoldPos()) {
            double distanceToPos = target.distanceToSqr(pos);
            double ref = 400;

            return distanceToPos < ref;
        }
        return true;
    }
}