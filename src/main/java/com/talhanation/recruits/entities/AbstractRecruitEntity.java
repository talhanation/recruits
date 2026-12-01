package com.talhanation.recruits.entities;
//ezgi&talha kantar

import com.talhanation.recruits.*;
import com.talhanation.recruits.RecruitEvent;
import com.talhanation.recruits.compat.musketmod.IWeapon;
import com.talhanation.recruits.compat.siegeweapons.SiegeWeapon;
import com.talhanation.recruits.compat.smallships.GroundCannon;
import com.talhanation.recruits.compat.smallships.SmallShipsBridge;
import com.talhanation.recruits.config.RecruitsClientConfig;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.ai.*;
import com.talhanation.recruits.entities.ai.compat.BlockWithWeapon;
import com.talhanation.recruits.entities.ai.navigation.RecruitClimbGoal;
import com.talhanation.recruits.entities.ai.navigation.RecruitCollision;
import com.talhanation.recruits.entities.ai.navigation.RecruitPathNavigation;
import com.talhanation.recruits.entities.ai.navigation.RecruitsOpenDoorGoal;
import com.talhanation.recruits.init.ModItems;
import com.talhanation.recruits.inventory.DebugInvMenu;
import com.talhanation.recruits.inventory.RecruitHireMenu;
import com.talhanation.recruits.inventory.RecruitInventoryMenu;
import com.talhanation.recruits.network.*;
import com.talhanation.recruits.util.AttackUtil;
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import com.talhanation.recruits.world.RecruitsFaction;
import com.talhanation.recruits.world.RecruitsGroup;
import com.talhanation.recruits.entities.ai.commander.ArmyTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.*;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.*;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.Tags;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.*;

public abstract class AbstractRecruitEntity extends AbstractInventoryEntity{
    private static final EntityDataAccessor<Integer> DATA_REMAINING_ANGER_TIME = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> STATE = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> FOLLOW_STATE = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> SHOULD_FOLLOW = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SHOULD_BLOCK = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SHOULD_MOUNT = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SHOULD_PROTECT = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SHOULD_HOLD_POS = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SHOULD_MOVE_POS = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Optional<BlockPos>> HOLD_POS = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);
    private static final EntityDataAccessor<Optional<BlockPos>> MOVE_POS = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);
    private static final EntityDataAccessor<Optional<BlockPos>> UPKEEP_POS = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);
    private static final EntityDataAccessor<Boolean> LISTEN = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> IS_FOLLOWING = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Optional<UUID>> MOUNT_ID = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Optional<UUID>> PROTECT_ID = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Optional<UUID>> GROUP = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Integer> XP = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> LEVEL = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> KILLS = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> FLEEING = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> HUNGER = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> MORAL = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Optional<UUID>> OWNER_ID = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Boolean> OWNED = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> COST = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Optional<UUID>> UPKEEP_ID = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Integer> VARIANT = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Byte> COLOR = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> BIOME = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Boolean> SHOULD_REST = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> SHOULD_RANGED = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.BOOLEAN);
    /** UUID of the claim whose Governor garrison this recruit belongs to (empty = normal recruit). */
    private static final EntityDataAccessor<Optional<UUID>> GARRISON_CLAIM = SynchedEntityData.defineId(AbstractRecruitEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    public int blockCoolDown;
    public boolean needsTeamUpdate = true;
    public boolean needsGroupUpdate = true;
    public boolean forcedUpkeep;
    /** Set by the Governor in a siege: a shooter on his post ducks behind the wall while he does not draw. Not saved. */
    public boolean duckOnPost;
    /** He crouches because of {@link #duckOnPost} (not because of looting). */
    private boolean ducking;
    /** Crouching he is this much of his height: lower behind a wall, the eyes still above a parapet of one block. */
    private static final float CROUCH_HEIGHT = 0.8F;
    public boolean upkeepInProgress;
    public boolean remountAfterUpkeep;
    /** Spawned from a spawn egg, companion level still to apply in onAddedToWorld. Server side only, not saved. */
    private boolean pendingSpawnEggLevel;
    @Nullable public BlockPos depositPos;
    @Nullable public UUID depositEntityUUID;
    public int dismount = 0;
    public int upkeepTimer = 0;
    public int mountTimer = 0;
    public int despawnTimer = -1;
    public boolean reachedMovePos;
    public int attackCooldown = 0;
    public int paymentTimer;
    public boolean rotate;
    public float ownerRot;
    public int rotateTicks;
    public int formationPos = -1;
    private int maxFallDistance;
    private final RecruitCollision collision = new RecruitCollision(this);
    // Stagger periodic work (target search, arrow pickup, LoS re-check) across ticks so the cost
    // is spread evenly instead of spiking every 20th tick. Derived from the entity id (uniformly
    // distributed) rather than spawn time, so armies that spawn together still scatter. 60 is the
    // largest search interval, so id % 60 distributes both the 20-tick and 60-tick cases evenly
    // (60 is a multiple of 20, so the 20-tick phases stay balanced too).
    private int getTickPhase() {
        return Math.floorMod(this.getId(), 60);
    }
    public Vec3 holdPosVec;
    public boolean isInFormation;
    public boolean holdFormation;
    public boolean needsColorUpdate = true;
    public float moveSpeed = 1;
    public TargetingConditions targetingConditions;
    /**
     * Until this game time a commander leads this recruit: the commander chooses the targets. The recruit itself only
     * takes enemies right next to him ({@link #COMMANDED_SELF_DEFENCE}), does not run after whoever shot at him from
     * afar, does not alert the others and does not wander. Not saved: the commander renews it every few ticks, so it
     * runs out on its own when he is gone.
     */
    public long commandedUntil;
    /** Under a commander a recruit takes his own enemies only this close (blocks). */
    public static final double COMMANDED_SELF_DEFENCE = 6.0D;
    /**
     * With the shield up the recruit faces this way (level) until {@link #shieldFacingUntil}, set by a commander: the
     * line faces the enemy, also when it steps back. Without it he faces his target or who hurt him last.
     */
    @Nullable
    private Vec3 shieldFacing;
    private long shieldFacingUntil;
    /** Until this game time he is too far from his group or his owner, see {@link #isStraggling()}. */
    private long stragglingUntil;
    /** Further than this from his owner or his place he is straggling (blocks) ... */
    private static final double STRAGGLE_OUT = 10.0D;
    /** ... and back with them closer than this (blocks). */
    private static final double STRAGGLE_BACK = 5.0D;

    public AbstractRecruitEntity(EntityType<? extends AbstractInventoryEntity> entityType, Level world) {
        super(entityType, world);
        this.xpReward = 6;
        // navigation is already created by the Mob constructor (it calls createNavigation()),
        // creating it here again only built a second navigation + pathfinder per recruit
        this.targetingConditions = TargetingConditions.forCombat().ignoreInvisibilityTesting().ignoreLineOfSight().selector(this::shouldAttack);
        this.setMaxUpStep(1F);
        this.setMaxFallDistance(1);
    }

    ///////////////////////////////////NAVIGATION/////////////////////////////////////////
    @NotNull
    protected PathNavigation createNavigation(@NotNull Level level) {
        return new RecruitPathNavigation(this, level);
    }

    public @NotNull PathNavigation getNavigation() {
        return super.getNavigation();
    }

    public void rideTick() {
        super.rideTick();
    }

    public double getMyRidingOffset() {
        return -0.35D;
    }

    public int getMaxFallDistance() {
        return maxFallDistance;
    }

    public void setMaxFallDistance(int x){
        this.maxFallDistance = x;
    }

    ///////////////////////////////////RECRUIT COLLISION/////////////////////////////////////////

    public RecruitCollision getCollision() {
        return this.collision;
    }

    // recruits and the mounts of recruits are solid for each other, see RecruitCollision
    @Override
    public boolean canCollideWith(@NotNull Entity other) {
        return RecruitCollision.collides(this, other) || super.canCollideWith(other);
    }

    /** Jumps only if that clears a block in front, see {@link RecruitCollision#tryJumpOverTerrain()}. */
    public void tryJumpOverTerrain() {
        this.collision.tryJumpOverTerrain();
    }

    ///////////////////////////////////TICK/////////////////////////////////////////

    @Override
    protected float tickHeadTurn(float yRot, float animStep) {
        if(this.rotateTicks > 0 && this.getNavigation().isDone()) {
            this.yBodyRot = this.ownerRot;
            this.yHeadRot = this.ownerRot;
            return 0;
        }
        // shield up: the body does not turn to where he walks, it stays toward the enemy (see #travel)
        if (this.isRaisingShield()) {
            this.yBodyRot = this.getYRot();
            return 0;
        }
        return super.tickHeadTurn(yRot, animStep);
    }

    /////////////////////////////////// SHIELD /////////////////////////////////////////

    /** The shield in the off hand is up (or going up). */
    public boolean isRaisingShield() {
        return this.isUsingItem() && this.getUsedItemHand() == net.minecraft.world.InteractionHand.OFF_HAND
                && this.getVehicle() == null
                && this.getOffhandItem().canPerformAction(net.minecraftforge.common.ToolActions.SHIELD_BLOCK);
    }

    /** A commander: with the shield up face this way until then, see {@link #shieldFacing}. */
    public void faceWithShield(Vec3 forward, long until) {
        this.shieldFacing = forward;
        this.shieldFacingUntil = until;
    }

    /** A commander: he is too far from his group (or no longer), see {@link #isStraggling()}. */
    public void setStraggling(boolean straggling) {
        this.stragglingUntil = straggling ? this.getCommandSenderWorld().getGameTime() + 30L : 0L;
    }

    /**
     * Too far from his group or his owner and not fighting: shield down and back at a run, the shield would only
     * slow him down. With a commander the commander decides, else his owner or his place, see {@link #updateStraggling}.
     */
    public boolean isStraggling() {
        return this.stragglingUntil > 0 && this.getCommandSenderWorld().getGameTime() < this.stragglingUntil;
    }

    private void updateStraggling() {
        if (this.isCommanded()) return; // the commander decides, see CommanderBattle#updateShields
        LivingEntity target = this.getTarget();
        Vec3 place = null;
        if (target == null || !target.isAlive()) {
            if (this.getShouldHoldPos()) place = this.getHoldPos();
            else if (this.isFollowing() && this.getOwner() != null) place = this.getOwner().position();
        }
        if (place == null) {
            this.stragglingUntil = 0L;
            return;
        }
        double dx = place.x - this.getX();
        double dz = place.z - this.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        boolean straggling = this.isStraggling() ? distance > STRAGGLE_BACK : distance > STRAGGLE_OUT;
        this.stragglingUntil = straggling ? this.getCommandSenderWorld().getGameTime() + 20L : 0L;
    }

    /** Where he faces with the shield up: the way his commander gave, else his enemy. Null: as he walks. */
    @Nullable
    private Float shieldYaw() {
        if (!this.isRaisingShield()) return null;
        Vec3 direction = null;
        if (this.shieldFacing != null && this.getCommandSenderWorld().getGameTime() < this.shieldFacingUntil) {
            direction = this.shieldFacing;
        } else {
            LivingEntity enemy = this.getTarget();
            if (enemy == null || !enemy.isAlive()) enemy = this.getLastHurtByMob();
            if (enemy != null && enemy.isAlive()) direction = enemy.position().subtract(this.position());
        }
        if (direction == null || direction.x * direction.x + direction.z * direction.z < 1.0E-4D) return null;
        return (float) (Math.atan2(direction.z, direction.x) * (180.0D / Math.PI)) - 90.0F;
    }

    /**
     * The step of the move control goes where he walks, but he keeps facing the enemy: the step is turned into his
     * own frame, so he walks backwards or sideways and never turns his back on the enemy.
     */
    private Vec3 backpedal(Vec3 input, float yaw) {
        Vec3 local = input;
        double speed = Math.sqrt(input.x * input.x + input.z * input.z);
        if (speed > 1.0E-4D) {
            double wx, wz;
            double tx = this.getMoveControl().getWantedX() - this.getX();
            double tz = this.getMoveControl().getWantedZ() - this.getZ();
            double length = Math.sqrt(tx * tx + tz * tz);
            if (length > 0.05D) {
                wx = tx / length * speed;
                wz = tz / length * speed;
            } else {
                // no place to walk to: the step as it is, in the frame he is turned in now
                double rot = Math.toRadians(this.getYRot());
                wx = input.x * Math.cos(rot) - input.z * Math.sin(rot);
                wz = input.z * Math.cos(rot) + input.x * Math.sin(rot);
            }
            double face = Math.toRadians(yaw);
            double sin = Math.sin(face);
            double cos = Math.cos(face);
            local = new Vec3(wx * cos + wz * sin, input.y, wz * cos - wx * sin);
        }
        this.setYRot(yaw);
        this.yBodyRot = yaw;
        this.yHeadRot = yaw;
        return local;
    }

    /**
     * Asleep in a bed: no step from the goals or the move control, lying exactly on the bed. Other goals may still
     * steer the navigation, the body stays where it lies until it wakes up.
     */
    @Override
    public void travel(Vec3 input) {
        if (this.isSleeping()) {
            this.getNavigation().stop();
            this.setDeltaMovement(Vec3.ZERO);
            this.getSleepingPos().ifPresent(pos -> this.setPos(pos.getX() + 0.5D, pos.getY() + 0.6875D, pos.getZ() + 0.5D));
            return;
        }
        // shield up: never the back to the enemy
        Float yaw = this.level().isClientSide() ? null : this.shieldYaw();
        if (yaw != null) input = this.backpedal(input, yaw);
        super.travel(input);
    }

    /** Nobody pushes a sleeper out of his bed. */
    @Override
    public boolean isPushable() {
        return !this.isSleeping() && super.isPushable();
    }

    /**
     * The head part of a bed: lying there the body lies along the bed (the renderer puts the head on the sleeping
     * position and the feet towards the foot). Lying on the foot part the body hangs out over the end of the bed.
     */
    public static BlockPos bedHead(net.minecraft.world.level.Level level, BlockPos pos) {
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART)
                && state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
                && state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART)
                == net.minecraft.world.level.block.state.properties.BedPart.FOOT) {
            return pos.relative(state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING));
        }
        return pos;
    }

    // @Override
    public void aiStep(){
        super.aiStep();
        updateSwingTime();
        updateShield();

        if (this.getCommandSenderWorld().isClientSide()) return;

        if(needsColorUpdate && this.getTeam() != null) updateColor(this.getTeam().getName());
        if(this instanceof IRangedRecruit  && (this.tickCount + getTickPhase()) % 20 == 0) pickUpArrows();
        if(needsTeamUpdate) updateTeam();
        if(needsGroupUpdate) updateGroup();
        if(duckOnPost || ducking) updateDucking();

    }

    /** Ducks between shots: down while not drawing or loading, up again to shoot. */
    private void updateDucking() {
        boolean duck = duckOnPost && this.isAlive() && this.onGround() && this.getVehicle() == null && !this.isUsingItem() && !this.isInWater();
        if (duck == ducking) return;
        ducking = duck;
        this.setPose(duck ? Pose.CROUCHING : Pose.STANDING);
    }

    @Override
    public @NotNull EntityDimensions getDimensions(@NotNull Pose pose) {
        EntityDimensions dimensions = super.getDimensions(pose);
        return pose == Pose.CROUCHING ? dimensions.scale(1.0F, CROUCH_HEIGHT) : dimensions;
    }
    public void tick() {
        super.tick();
        if(this.level().isClientSide()) return;

        this.collision.tick();
        if ((this.tickCount + getTickPhase()) % 10 == 0) this.updateStraggling();

        if(despawnTimer > 0) despawnTimer--;
        if(despawnTimer == 0) recruitCheckDespawn();

        if(RecruitsServerConfig.RecruitsPayment.get()){
            if(paymentTimer > 0) paymentTimer--;
            if(paymentTimer == 0) {
                if(getUpkeepPos() != null || getUpkeepUUID() != null) forcedUpkeep = true;
                else checkPayment(this.getInventory());
            }
        }

        if(getMountTimer() > 0) setMountTimer(getMountTimer() - 1);
        if(getUpkeepTimer() > 0) setUpkeepTimer(getUpkeepTimer() - 1);

        // companion register: position and status every 100 ticks, phase from the entity id
        if(this instanceof ICompanion && Math.floorMod(this.tickCount + this.getId(), 100) == 0 && RecruitEvents.recruitsCompanionManager != null){
            RecruitEvents.recruitsCompanionManager.updatePosition(this);
        }
        if(remountAfterUpkeep && (this.tickCount + this.getId()) % 20 == 0 && !needsToGetFood()) tryRemountAfterUpkeep();
        if(Math.floorMod(this.tickCount + this.getId(), 100) == 0) checkLeaderBond();
        // a Small Ships ground cannon pulls everyone touching it into its barrel - recruits are never its ammo
        if(this.getVehicle() != null && GroundCannon.isGroundCannon(this.getVehicle())) GroundCannon.handleRecruitInBarrel(this, this.getVehicle());
        if(getHunger() >=  70F && getHealth() < getMaxHealth()){
            this.heal(1.0F/50F);// 1 hp in 2.5s
        }

        if(this.reachedMovePos){
            this.setFollowState(2);
            this.reachedMovePos = false;
        }

        if(this.attackCooldown > 0) this.attackCooldown--;


        if(this.isAlive() && this.getState() != 3 && (this.tickCount + getTickPhase()) % getTargetSearchInterval() == 0){
            this.searchForTargets();
        }

        LivingEntity currentTarget = this.getTarget();
        if(currentTarget != null && (currentTarget.isDeadOrDying() || currentTarget.isRemoved())) this.setTarget(null);

        else if(currentTarget != null && (this.tickCount + getTickPhase()) % 10 == 0 && AttackUtil.isTooDeepUnderwater(currentTarget)){
            // the target dove deeper than allowed after it was acquired
            this.setTarget(null);
        }
            // Option 2 safety net: drop a target that is no longer visible, covering the case where a
            // recruit saw an enemy but lost sight before any attack/move goal took over (e.g. target
            // stepped behind cover while still out of melee range). Throttled so that, in the worst
            // case where no goal queried line of sight this tick, we don't run a raycast every tick per
            // recruit. EntitySensing caches per tick, so when a goal already queried LoS this is free.
        else if(currentTarget != null && (this.tickCount + getTickPhase()) % 10 == 0 && !this.getSensing().hasLineOfSight(currentTarget)){
            this.setTarget(null);
        }

        // Handle face rotation command
        if(this.rotateTicks > 0) {
            if(this.getNavigation().isDone()) {
                this.setYRot(this.ownerRot);
                this.yRotO = this.ownerRot;
                this.rotateTicks--;
            }
        }

    }

    /**
     * Adaptive cadence for the (expensive) area target scan.
     * A recruit that already has a live target does not need to re-scan the full
     * 80x80x80 box every second - that scan is the real main-thread cost in big battles.
     * Idle recruits keep the original 20-tick responsiveness for first contact.
     */
    private int getTargetSearchInterval() {
        LivingEntity target = this.getTarget();
        if (target != null && target.isAlive() && !target.isRemoved()) {
            return 60;
        }
        return 20;
    }

    /**
     * Bound to a leader (he does not listen, he follows the leader) while the group no longer belongs to that leader:
     * the group was released, given to another leader or its leader died while this recruit was not loaded. Then he
     * sets himself free; the leader could not, he was not in the world.
     */
    public void checkLeaderBond() {
        // companions (messenger, leaders) bind themselves for their own reasons
        if (this.getListen() || this.isGarrison() || this.getGroup() == null || this instanceof ICompanion) return;
        UUID leader = this.getProtectUUID();
        if (leader == null || RecruitEvents.recruitsGroupsManager == null) return;
        RecruitsGroup group = RecruitEvents.recruitsGroupsManager.getGroup(this.getGroup());
        if (group == null || leader.equals(group.leaderUUID)) return;
        ArmyTracker.free(this);
    }

    /** A commander leads this recruit right now, see {@link #commandedUntil}. */
    public boolean isCommanded() {
        return this.commandedUntil > 0 && this.getCommandSenderWorld().getGameTime() < this.commandedUntil;
    }

    public void searchForTargets() {
        if (!(this.getCommandSenderWorld() instanceof ServerLevel serverLevel)) return;

        searchForTargetsSync(serverLevel);
    }

    private void searchForTargetsSync(ServerLevel serverLevel) {
        // under a commander only self-defence, the targets come from him
        AABB searchBox = this.getBoundingBox().inflate(this.isCommanded() ? COMMANDED_SELF_DEFENCE : 40);
        List<LivingEntity> nearby = serverLevel.getEntitiesOfClass(
                LivingEntity.class,
                searchBox,
                potTarget -> potTarget != this && targetingConditions.test(this, potTarget) && !AttackUtil.isTooDeepUnderwater(potTarget)
        );

        if (nearby.isEmpty()) return;

        nearby.sort(Comparator.comparingDouble(e -> e.distanceToSqr(this)));

        int pool = Math.min(10, nearby.size());
        LivingEntity target = nearby.get(this.getRandom().nextInt(pool));
        this.setTarget(target);
    }

    private void recruitCheckDespawn() {
        if(this.isOwned()) return;
        Entity entity = this.getCommandSenderWorld().getNearestPlayer(this, -1.0D);

        if (entity != null) {
            double d0 = entity.distanceToSqr(this);
            int k = this.getType().getCategory().getNoDespawnDistance();
            int l = k * k;

            if (this.random.nextInt(800) == 0 && d0 > (double) l) {
                if(this.getVehicle() instanceof LivingEntity livingMount) livingMount.discard();
                this.discard();
            }
        }
    }

    @Nullable
    public SpawnGroupData finalizeSpawn(ServerLevelAccessor world, DifficultyInstance diff, MobSpawnType reason, @Nullable SpawnGroupData spawnData, @Nullable CompoundTag nbt) {
        this.setRandomSpawnBonus();
        if (reason == MobSpawnType.SPAWN_EGG) {
            if (this.getXpLevel() == 0) applySpawnValues(this);
            // the subclass finalizeSpawn/initSpawn still runs after this and resets the level (applySpawnValues)
            this.pendingSpawnEggLevel = true;
        }
        return spawnData;
    }
    @Override
    public void onAddedToWorld() {
        super.onAddedToWorld();
        if (this.pendingSpawnEggLevel) {
            this.pendingSpawnEggLevel = false;
            applyCompanionSpawnLevel();
        }
    }

    /** A companion from a spawn egg starts at the level it can be promoted at, with the buffs of the level-ups up to there. */
    private void applyCompanionSpawnLevel() {
        int level = RecruitEvents.getPromotionLevel(this.getType());
        if (level <= this.getXpLevel()) return;

        int levelUps = level - Math.max(1, this.getXpLevel());
        this.setXpLevel(level);
        this.addLevelBuffsForLevel(levelUps);
        this.setHealth(this.getMaxHealth());
    }

    public void setRandomSpawnBonus(){
        getAttribute(Attributes.MAX_HEALTH).addPermanentModifier(new AttributeModifier("heath_bonus", this.random.nextDouble() * 0.5D, AttributeModifier.Operation.MULTIPLY_BASE));
        getAttribute(Attributes.ATTACK_DAMAGE).addPermanentModifier(new AttributeModifier("attack_bonus", this.random.nextDouble() * 0.5D, AttributeModifier.Operation.MULTIPLY_BASE));
        getAttribute(Attributes.KNOCKBACK_RESISTANCE).addPermanentModifier(new AttributeModifier("knockback_bonus", this.random.nextDouble() * 0.1D, AttributeModifier.Operation.MULTIPLY_BASE));
        getAttribute(Attributes.MOVEMENT_SPEED).addPermanentModifier(new AttributeModifier("speed_bonus", this.random.nextDouble() * 0.1D, AttributeModifier.Operation.MULTIPLY_BASE));
    }

    ////////////////////////////////////REGISTER////////////////////////////////////

    protected void registerGoals() {
        this.goalSelector.addGoal(4, new BlockWithWeapon(this));
        this.goalSelector.addGoal(0, new RecruitFloatGoal(this));
        this.goalSelector.addGoal(0, new RecruitClimbGoal(this));
        this.goalSelector.addGoal(1, new RecruitQuaffGoal(this));
        this.goalSelector.addGoal(1, new FleeTNT(this));
        this.goalSelector.addGoal(1, new FleeFire(this));
        this.goalSelector.addGoal(6, new RecruitsOpenDoorGoal(this, true) {});
        this.goalSelector.addGoal(1, new RecruitProtectEntityGoal(this));
        this.goalSelector.addGoal(0, new RecruitEatGoal(this));
        this.goalSelector.addGoal(5, new RecruitUpkeepPosGoal(this));
        this.goalSelector.addGoal(1, new RecruitDepositGoal(this));
        this.goalSelector.addGoal(6, new RecruitUpkeepEntityGoal(this));
        this.goalSelector.addGoal(3, new RecruitMountEntityGoal(this));
        this.goalSelector.addGoal(3, new RecruitDismountEntity(this));
        this.goalSelector.addGoal(3, new RecruitMoveToPosGoal(this, 1.05D));
        this.goalSelector.addGoal(2, new RecruitFollowOwnerGoal(this, 1.05D, 300, 100));
        this.goalSelector.addGoal(2, new RecruitFieldLootGoal(this));
        this.goalSelector.addGoal(2, new RecruitMeleeAttackGoal(this, 1.05D, this.getMeleeStartRange()));
        this.goalSelector.addGoal(3, new RecruitHoldPosGoal(this, 32.0F));
        //this.goalSelector.addGoal(7, new RecruitDodgeGoal(this));
        this.goalSelector.addGoal(4, new RestGoal(this));
        this.goalSelector.addGoal(10, new RecruitWanderGoal(this));
        this.goalSelector.addGoal(11, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(12, new RandomLookAroundGoal(this));
        //this.goalSelector.addGoal(13, new RecruitPickupWantedItemGoal(this));

        this.targetSelector.addGoal(1, new RecruitProtectHurtByTargetGoal(this));
        this.targetSelector.addGoal(2, new RecruitOwnerHurtByTargetGoal(this));

        this.targetSelector.addGoal(3, (new RecruitHurtByTargetGoal(this)).setAlertOthers());
        this.targetSelector.addGoal(4, new RecruitOwnerHurtTargetGoal(this));

        this.targetSelector.addGoal(7, new RecruitDefendVillageFromPlayerGoal(this));
    }

    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_REMAINING_ANGER_TIME, 0);
        this.entityData.define(GROUP, Optional.empty());
        this.entityData.define(SHOULD_FOLLOW, false);
        this.entityData.define(SHOULD_BLOCK, false);
        this.entityData.define(SHOULD_MOUNT, false);
        this.entityData.define(SHOULD_PROTECT, false);
        this.entityData.define(SHOULD_HOLD_POS, false);
        this.entityData.define(SHOULD_MOVE_POS, false);
        this.entityData.define(FLEEING, false);
        this.entityData.define(STATE, 0);
        this.entityData.define(VARIANT, 0);
        this.entityData.define(XP, 0);
        this.entityData.define(KILLS, 0);
        this.entityData.define(LEVEL, 1);
        this.entityData.define(FOLLOW_STATE, 0);
        this.entityData.define(HOLD_POS, Optional.empty());
        this.entityData.define(UPKEEP_POS, Optional.empty());
        this.entityData.define(MOVE_POS, Optional.empty());
        this.entityData.define(LISTEN, true);
        this.entityData.define(MOUNT_ID, Optional.empty());
        this.entityData.define(PROTECT_ID, Optional.empty());
        this.entityData.define(IS_FOLLOWING, false);
        this.entityData.define(HUNGER, 50F);
        this.entityData.define(MORAL, 50F);
        this.entityData.define(OWNER_ID, Optional.empty());
        this.entityData.define(UPKEEP_ID, Optional.empty());
        this.entityData.define(OWNED, false);
        this.entityData.define(COST, 1);
        this.entityData.define(COLOR, (byte) 0);
        this.entityData.define(BIOME, (byte) 0);
        this.entityData.define(SHOULD_REST, false);
        this.entityData.define(SHOULD_RANGED, true);
        this.entityData.define(GARRISON_CLAIM, Optional.empty());
        //STATE
        // 0 = NEUTRAL
        // 1 = AGGRESSIVE
        // 2 = RAID
        // 3 = PASSIVE

        //FOLLOW
        //0 = wander
        //1 = follow
        //2 = hold position
        //3 = back to position
        //4 = hold my position
        //5 = Protect
        //6 = Work

    }
    @Override
    public void addAdditionalSaveData(CompoundTag nbt) {
        super.addAdditionalSaveData(nbt);
        nbt.putInt("despawnTimer", this.despawnTimer);
        nbt.putInt("AggroState", this.getState());
        nbt.putInt("FollowState", this.getFollowState());
        nbt.putBoolean("ShouldFollow", this.getShouldFollow());
        nbt.putBoolean("ShouldMount", this.getShouldMount());
        nbt.putBoolean("ShouldProtect", this.getShouldProtect());
        nbt.putBoolean("ShouldBlock", this.getShouldBlock());
        if(this.getGroup() != null) nbt.putUUID("Group", this.getGroup());
        nbt.putInt("Variant", this.getVariant());
        nbt.putBoolean("Listen", this.getListen());
        nbt.putBoolean("Fleeing", this.getFleeing());
        nbt.putBoolean("isFollowing", this.isFollowing());
        nbt.putInt("Xp", this.getXp());
        nbt.putInt("Level", this.getXpLevel());
        nbt.putInt("Kills", this.getKills());
        nbt.putFloat("Hunger", this.getHunger());
        nbt.putFloat("Moral", this.getMorale());
        nbt.putBoolean("isOwned", this.getIsOwned());
        nbt.putInt("Cost", this.getCost());
        nbt.putInt("mountTimer", this.getMountTimer());
        nbt.putBoolean("RemountAfterUpkeep", this.remountAfterUpkeep);
        nbt.putInt("upkeepTimer", this.getUpkeepTimer());
        nbt.putInt("Color", this.getColor());
        nbt.putInt("Biome", this.getBiome());
        nbt.putInt("MaxFallDistance", this.getMaxFallDistance());
        nbt.putInt("formationPos", formationPos);
        nbt.putBoolean("ShouldRest", this.getShouldRest());
        nbt.putBoolean("ShouldRanged", this.getShouldRanged());
        nbt.putBoolean("isInFormation", this.isInFormation);
        nbt.putBoolean("holdFormation", this.holdFormation);
        nbt.putInt("paymentTimer", this.paymentTimer);

        if(this.getHoldPos() != null){
            nbt.putDouble("HoldPosX", this.getHoldPos().x());
            nbt.putDouble("HoldPosY", this.getHoldPos().y());
            nbt.putDouble("HoldPosZ", this.getHoldPos().z());
            nbt.putBoolean("ShouldHoldPos", this.getShouldHoldPos());
        }

        if(this.getMovePos() != null){
            nbt.putDouble("MovePosX", this.getMovePos().getX());
            nbt.putDouble("MovePosY", this.getMovePos().getY());
            nbt.putDouble("MovePosZ", this.getMovePos().getZ());
            nbt.putBoolean("ShouldMovePos", this.getShouldMovePos());
        }

        if(this.getOwnerUUID() != null){
            nbt.putUUID("OwnerUUID", this.getOwnerUUID());
        }

        if(this.getMountUUID() != null){
            nbt.putUUID("MountUUID", this.getMountUUID());
        }

        if(this.getProtectUUID() != null){
            nbt.putUUID("ProtectUUID", this.getProtectUUID());
        }

        if(this.getUpkeepUUID() != null){
            nbt.putUUID("UpkeepUUID", this.getUpkeepUUID());
        }

        if(this.getUpkeepPos() != null){
            nbt.putInt("UpkeepPosX", this.getUpkeepPos().getX());
            nbt.putInt("UpkeepPosY", this.getUpkeepPos().getY());
            nbt.putInt("UpkeepPosZ", this.getUpkeepPos().getZ());
        }

        if(this.getGarrisonClaim() != null){
            nbt.putUUID("GarrisonClaim", this.getGarrisonClaim());
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag nbt) {
        super.readAdditionalSaveData(nbt);

        if(nbt.contains("despawnTimer")) this.despawnTimer = nbt.getInt("despawnTimer");
        else this.despawnTimer = -1;//fixes random recruits disappearing

        this.setXpLevel(nbt.getInt("Level"));
        this.setAggroState(nbt.getInt("AggroState"));
        this.setFollowState(nbt.getInt("FollowState"));
        this.setShouldFollow(nbt.getBoolean("ShouldFollow"));
        this.setShouldMount(nbt.getBoolean("ShouldMount"));
        this.setShouldBlock(nbt.getBoolean("ShouldBlock"));
        this.setShouldProtect(nbt.getBoolean("ShouldProtect"));
        this.setFleeing(nbt.getBoolean("Fleeing"));

        this.setListen(nbt.getBoolean("Listen"));
        this.setIsFollowing(nbt.getBoolean("isFollowing"));
        this.setXp(nbt.getInt("Xp"));
        this.setKills(nbt.getInt("Kills"));
        this.setVariant(nbt.getInt("Variant"));
        this.setHunger(nbt.getFloat("Hunger"));
        this.setMoral(nbt.getFloat("Moral"));
        this.setIsOwned(nbt.getBoolean("isOwned"));
        this.setCost(nbt.getInt("Cost"));
        this.setMountTimer(nbt.getInt("mountTimer"));
        this.remountAfterUpkeep = nbt.getBoolean("RemountAfterUpkeep");
        this.setUpkeepTimer(nbt.getInt("UpkeepTimer"));
        this.setColor(nbt.getByte("Color"));

        this.setMaxFallDistance(nbt.getInt("MaxFallDistance"));
        this.formationPos = (nbt.getInt("formationPos"));
        this.setShouldRest(nbt.getBoolean("ShouldRest"));
        this.isInFormation = nbt.getBoolean("isInFormation");
        this.holdFormation = nbt.getBoolean("holdFormation");

        if(nbt.contains("paymentTimer")){
            this.paymentTimer = (nbt.getInt("paymentTimer"));
        }
        else{
            resetPaymentTimer();
        }

        if (nbt.contains("HoldPosX") && nbt.contains("HoldPosY") && nbt.contains("HoldPosZ")) {
            this.setShouldHoldPos(nbt.getBoolean("ShouldHoldPos"));
            this.setHoldPos(new Vec3 (
                    nbt.getDouble("HoldPosX"),
                    nbt.getDouble("HoldPosY"),
                    nbt.getDouble("HoldPosZ")));
        }

        if (nbt.contains("MovePosX") && nbt.contains("MovePosY") && nbt.contains("MovePosZ")) {
            this.setShouldMovePos(nbt.getBoolean("ShouldMovePos"));
            this.setMovePos(new BlockPos (
                    nbt.getInt("MovePosX"),
                    nbt.getInt("MovePosY"),
                    nbt.getInt("MovePosZ")));
        }

        if (nbt.contains("OwnerUUID")){
            Optional<UUID> uuid = Optional.of(nbt.getUUID("OwnerUUID"));
            this.setOwnerUUID(uuid);
        }

        if (nbt.contains("ProtectUUID")){
            Optional<UUID> uuid = Optional.of(nbt.getUUID("ProtectUUID"));
            this.setProtectUUID(uuid);
        }

        if (nbt.contains("MountUUID")){
            Optional<UUID> uuid = Optional.of(nbt.getUUID("MountUUID"));
            this.setMountUUID(uuid);
        }

        if (nbt.contains("UpkeepUUID")){
            Optional<UUID> uuid = Optional.of(nbt.getUUID("UpkeepUUID"));
            this.setUpkeepUUID(uuid);
        }

        if (nbt.contains("UpkeepPosX") && nbt.contains("UpkeepPosY") && nbt.contains("UpkeepPosZ")) {
            this.setUpkeepPos(new BlockPos (
                    nbt.getInt("UpkeepPosX"),
                    nbt.getInt("UpkeepPosY"),
                    nbt.getInt("UpkeepPosZ")));
        }

        if(nbt.hasUUID("GarrisonClaim")) this.setGarrisonClaim(nbt.getUUID("GarrisonClaim"));

        if(nbt.contains("Biome"))this.setBiome(nbt.getByte("Biome"));
        else applyBiomeAndVariant(this);

        if(this.getCommandSenderWorld().isClientSide()) return;

        if(nbt.contains("Group")){
            Tag tag = nbt.get("Group");

            int type = tag.getId();
            if (type == Tag.TAG_INT) {
                int oldGroupIndex = nbt.getInt("Group");
                RecruitEvents.handleGroupBackwardCompatibility(this, oldGroupIndex);
            }
            else{
                this.setGroupUUID(nbt.getUUID("Group"));
            }
        }
    }

    ////////////////////////////////////GET////////////////////////////////////

    public int getUpkeepTimer(){
        return this.upkeepTimer;
    }

    public int getVariant() {
        return entityData.get(VARIANT);
    }
    public int getBlockCoolDown(){
        return 200;
    }
    public UUID getUpkeepUUID(){
        return  this.entityData.get(UPKEEP_ID).orElse(null);
    }
    public BlockPos getUpkeepPos(){
        return entityData.get(UPKEEP_POS).orElse(null);
    }

    @Nullable
    public Player getOwner(){
        if (this.getOwnerUUID() != null){
            UUID ownerID = this.getOwnerUUID();
            return this.getCommandSenderWorld().getPlayerByUUID(ownerID);
        }
        else
            return null;
    }

    public UUID getOwnerUUID(){
        return  this.entityData.get(OWNER_ID).orElse(null);
    }

    public UUID getProtectUUID(){
        return  this.entityData.get(PROTECT_ID).orElse(null);
    }

    public UUID getMountUUID(){
        return  this.entityData.get(MOUNT_ID).orElse(null);
    }

    public boolean getIsOwned() {
        return entityData.get(OWNED);
    }

    public float getMorale() {
        return this.entityData.get(MORAL);
    }

    public float getHunger() {
        return this.entityData.get(HUNGER);
    }
    public float getAttackDamage(){
        return (float) this.getAttributeValue(Attributes.ATTACK_DAMAGE);
    }

    public float getMovementSpeed(){
        return (float) this.getAttributeValue(Attributes.MOVEMENT_SPEED);
    }

    public boolean getFleeing() {
        return entityData.get(FLEEING);
    }

    public int getKills() {
        return entityData.get(KILLS);
    }

    public int getXpLevel() {
        return entityData.get(LEVEL);
    }

    public int getXp() {
        return entityData.get(XP);
    }


    public boolean getShouldMovePos() {
        return entityData.get(SHOULD_MOVE_POS);
    }
    public boolean getShouldHoldPos() {
        return entityData.get(SHOULD_HOLD_POS);
    }

    public boolean getShouldMount() {
        return entityData.get(SHOULD_MOUNT);
    }

    public boolean getShouldProtect() {
        return entityData.get(SHOULD_PROTECT);
    }

    public boolean getShouldFollow() {
        return entityData.get(SHOULD_FOLLOW);
    }

    public boolean getShouldBlock() {
        return entityData.get(SHOULD_BLOCK);
    }

    public boolean isFollowing(){
        return entityData.get(IS_FOLLOWING);
    }
    public boolean getShouldRest() {
        return entityData.get(SHOULD_REST);
    }

    public boolean getShouldRanged() {
        return entityData.get(SHOULD_RANGED);
    }
    public int getState() {
        return entityData.get(STATE);
    }
    //STATE
    // 0 = NEUTRAL
    // 1 = AGGRESSIVE
    // 2 = RAID
    // 3 = PASSIVE
    public UUID getGroup(){
        return getGroupUUID().isPresent() ? getGroupUUID().get() : null;
    }
    public Optional<UUID> getGroupUUID() {
        return this.entityData.get(GROUP);
    }


    //FOLLOW
    //0 = wander
    //1 = follow
    //2 = hold your position
    //3 = back to position
    //4 = hold my position
    //5 = Protect
    //6 = Work
    public int getFollowState(){
        return entityData.get(FOLLOW_STATE);
    }

    public SoundEvent getHurtSound(@NotNull DamageSource ds) {
        if (this.isBlocking())
            return SoundEvents.SHIELD_BLOCK;
        return RecruitsClientConfig.RecruitsLookLikeVillagers.get() ? SoundEvents.VILLAGER_HURT : SoundEvents.GENERIC_HURT;
    }

    protected SoundEvent getDeathSound() {
        return RecruitsClientConfig.RecruitsLookLikeVillagers.get() ? SoundEvents.VILLAGER_DEATH : SoundEvents.GENERIC_DEATH;
    }

    protected float getSoundVolume() {
        return 0.4F;
    }

    protected float getStandingEyeHeight(@NotNull Pose pos, EntityDimensions size) {
        return size.height * 0.98F;
    }

    public int getMaxHeadXRot() {
        return super.getMaxHeadXRot();
    }

    public int getMaxSpawnClusterSize() {
        return 8;
    }

    public Vec3 getHoldPos(){
        return this.holdPosVec;
        //return entityData.get(HOLD_POS).orElse(null);
    }

    @Nullable
    public BlockPos getMovePos(){
        return entityData.get(MOVE_POS).orElse(null);
    }

    public boolean getListen() {
        return entityData.get(LISTEN);
    }

    @Nullable
    public UUID getGarrisonClaim() {
        return entityData.get(GARRISON_CLAIM).orElse(null);
    }

    public void setGarrisonClaim(@Nullable UUID claimId) {
        entityData.set(GARRISON_CLAIM, Optional.ofNullable(claimId));
    }

    /** Garrison recruits are commanded by a Governor and do not count towards the player limit. */
    public boolean isGarrison() {
        return getGarrisonClaim() != null;
    }

    /** Public access to the protected item check, used by the Governor loadout. */
    public boolean canGarrisonHold(ItemStack itemStack) {
        return this.canHoldItem(itemStack);
    }

    @Nullable
    public LivingEntity getProtectingMob(){
        List<LivingEntity> list = this.getCommandSenderWorld().getEntitiesOfClass(
                LivingEntity.class,
                this.getBoundingBox().inflate(64D),
                (living) -> this.getProtectUUID() != null && living.getUUID().equals(this.getProtectUUID()) && living.isAlive()
        );
        return list.isEmpty() ? null : list.get(0);
    }

    public int getColor() {
        return entityData.get(COLOR);
    }

    public int getBiome() {
        return entityData.get(BIOME);
    }
    public DyeColor getDyeColor() {
        return DyeColor.byId(getColor());
    }

    ////////////////////////////////////SET////////////////////////////////////

    public void setUpkeepTimer(int x){
        this.upkeepTimer =  x;
    }
    public void setVariant(int variant){
        entityData.set(VARIANT, variant);
    }
    public void setColor(byte color){
        entityData.set(COLOR, color);
    }
    public void setBiome(byte biome){
        entityData.set(BIOME, biome);
    }
    public void setUpkeepUUID(Optional<UUID> id) {
        this.entityData.set(UPKEEP_ID, id);
    }
    public void setCost(int cost){
        entityData.set(COST, cost);
    }
    public void setUpkeepPos(BlockPos pos){
        this.entityData.set(UPKEEP_POS, Optional.of(pos));
    }

    public void setIsOwned(boolean bool){
        entityData.set(OWNED, bool);
        this.updateCompanionRecord();
    }

    public void setOwnerUUID(Optional<UUID> id) {
        this.entityData.set(OWNER_ID,id);
        this.updateCompanionRecord();
    }

    /** Keeps the companion register up to date when the owner changes (hire, give away, disband). */
    private void updateCompanionRecord() {
        if (this instanceof ICompanion && this.isAddedToWorld() && !this.level().isClientSide() && RecruitEvents.recruitsCompanionManager != null) {
            RecruitEvents.recruitsCompanionManager.update(this, true);
        }
    }

    public void setProtectUUID(Optional<UUID> id) {
        this.entityData.set(PROTECT_ID, id);
    }

    public void setMountUUID(Optional<UUID> id) {
        this.entityData.set(MOUNT_ID, id);
    }

    public void setMoral(float value) {
        this.entityData.set(MORAL, value);
        this.applyMoralEffects();
    }

    public void setHunger(float value) {
        float currentHunger = getHunger();
        if(value < 0 && currentHunger - value <= 0)
            this.entityData.set(HUNGER, 0F);
        else
            this.entityData.set(HUNGER, value);
    }

    public void setFleeing(boolean bool){
        entityData.set(FLEEING, bool);
    }
    public void setMountTimer(int x){
        this.mountTimer = x;
    }

    public void disband(@Nullable Player player, boolean keepTeam, boolean increaseCost){
        if (!this.getCommandSenderWorld().isClientSide()) {
            RecruitEvent.Dismissed dismissEvent = new RecruitEvent.Dismissed(this, player, keepTeam);
            MinecraftForge.EVENT_BUS.post(dismissEvent);
            if (dismissEvent.isCanceled()) return;
        }
        String name = this.getName().getString();

        if(player != null){
            player.sendSystemMessage(TEXT_DISBAND(name));
        }

        this.setTarget(null);
        this.setIsOwned(false);

        if(increaseCost) this.recalculateCost();

        if(this.getCommandSenderWorld().isClientSide()) return;
        // garrison recruits are not counted for the player (Governor, Variante B)
        if(!this.isGarrison()) RecruitEvents.recruitsPlayerUnitManager.removeRecruits(this.getOwnerUUID(), 1);
        if(this.isGarrison()){
            this.setGarrisonClaim(null);
            this.setListen(true);
        }
        this.setOwnerUUID(Optional.empty());

        if (this.getTeam() != null && !keepTeam){
            FactionEvents.removeRecruitFromTeam(this, this.getTeam(), (ServerLevel) this.getCommandSenderWorld());
        }

        if(this.getGroup() != null){
            RecruitEvents.recruitsGroupsManager.removeMember(this.getGroup(), this.getUUID(), (ServerLevel) this.getCommandSenderWorld());
            this.setGroupUUID(null);
        }
    }

    public void addXpLevel(int level){
        int currentLevel = this.getXpLevel();
        int newLevel = currentLevel + level;

        if(newLevel > RecruitsServerConfig.RecruitsMaxXpLevel.get()){
            newLevel = RecruitsServerConfig.RecruitsMaxXpLevel.get();
        }
        else{
            this.makeLevelUpSound();
            this.addLevelBuffs();
        }

        this.entityData.set(LEVEL, newLevel);
    }

    public void setKills(int kills){
        this.entityData.set(KILLS, kills);
    }

    public void setXpLevel(int XpLevel){
        this.entityData.set(LEVEL, XpLevel);
    }

    public void setXp(int xp){
        this.entityData.set(XP, xp);
    }

    public void addXp(int xp){
        int currentXp = this.getXp();
        int newXp = currentXp + xp;

        this.entityData.set(XP, newXp);
    }

    public void setShouldHoldPos(boolean bool){
        entityData.set(SHOULD_HOLD_POS, bool);
    }

    public void setShouldMovePos(boolean bool){
        entityData.set(SHOULD_MOVE_POS, bool);
    }
    public void setShouldProtect(boolean bool){
        entityData.set(SHOULD_PROTECT, bool);
    }

    public void setShouldMount(boolean bool){
        entityData.set(SHOULD_MOUNT, bool);
    }

    public void setShouldFollow(boolean bool){
        entityData.set(SHOULD_FOLLOW, bool);
    }

    public void setShouldBlock(boolean bool){
        entityData.set(SHOULD_BLOCK, bool);
    }

    public void setIsFollowing(boolean bool){
        entityData.set(IS_FOLLOWING, bool);
    }

    public void setGroupUUID(UUID uuid){
        entityData.set(GROUP, uuid == null ? Optional.empty() : Optional.of(uuid));
    }
    public void setShouldRest(boolean bool){
        if(bool) setFollowState(0);
        entityData.set(SHOULD_REST, bool);
    }

    public void setShouldRanged(boolean should) {
        entityData.set(SHOULD_RANGED, should);
    }

    public void setAggroState(int state) {
        switch (state){
            case 0:
            case 3:
                setTarget(null);//wird nur 1x aufgerufen
                break;
            case 1:
                break;
            case 2:
                setFollowState(0);
                break;
        }
        entityData.set(STATE, state);
    }

    //STATE
    // 0 = NEUTRAL
    // 1 = AGGRESSIVE
    // 2 = RAID
    // 3 = PASSIVE

    //FOLLOW
    //0 = wander
    //1 = follow
    //2 = hold position
    //3 = back to position
    //4 = hold my position
    //5 = Protect
    //6 = Work
    public void setFollowState(int state){
        switch (state) {
            case 0,6 -> {
                setShouldFollow(false);
                setShouldHoldPos(false);
                setShouldProtect(false);
                setShouldMovePos(false);
            }
            case 1 -> {
                setShouldFollow(true);
                setShouldHoldPos(false);
                setShouldProtect(false);
                setShouldMovePos(false);
            }
            case 2 -> {
                setShouldFollow(false);
                setShouldHoldPos(true);
                clearHoldPos();
                setHoldPos(position());
                setShouldProtect(false);
                setShouldMovePos(false);
            }
            case 3 -> {
                setShouldFollow(false);
                setShouldHoldPos(true);
                setShouldProtect(false);
                setShouldMovePos(false);
            }
            case 4 -> {
                setShouldFollow(false);
                setShouldHoldPos(true);
                clearHoldPos();
                setHoldPos(this.getOwner().position());
                setShouldProtect(false);
                setShouldMovePos(false);
                state = 3;
            }
            case 5 -> {
                setShouldFollow(false);
                setShouldHoldPos(false);
                setShouldProtect(true);
                setShouldMovePos(false);
            }
        }

        this.entityData.set(FOLLOW_STATE, state);
    }

    public void setHoldPos(Vec3 holdPos){
        //this.entityData.set(HOLD_POS, Optional.of(holdPos));
        this.holdPosVec = holdPos;
    }
    public void setMovePos(BlockPos holdPos){
        this.entityData.set(MOVE_POS, Optional.of(holdPos));
        reachedMovePos = false;
    }

    public void clearHoldPos(){
        this.entityData.set(HOLD_POS, Optional.empty());
    }

    public void clearMovePos(){
        this.entityData.set(MOVE_POS, Optional.empty());
    }

    public void setListen(boolean bool) {
        entityData.set(LISTEN, bool);
    }

    public void setEquipment(){
        //Equipment
        List<List<String>> equipmentSets = getEquipment();
        if(!equipmentSets.isEmpty()){

            int size = equipmentSets.size();
            int i = this.random.nextInt(0, size);

            if(i >= 0){
                List<String> equipmentSet = equipmentSets.get(i);
                while(equipmentSet.size() < 6) equipmentSet.add("");

                String mainHandStr = equipmentSet.get(0);
                String offHandStr = equipmentSet.get(1);
                String feetStr = equipmentSet.get(2);
                String legsStr = equipmentSet.get(3);
                String chestStr = equipmentSet.get(4);
                String headStr = equipmentSet.get(5);

                Optional<Holder<Item>> holderHead = ForgeRegistries.ITEMS.getHolder(ResourceLocation.tryParse(headStr));
                holderHead.ifPresent(itemHolder -> this.setItemSlot(EquipmentSlot.HEAD, itemHolder.value().getDefaultInstance()));

                Optional<Holder<Item>> holderChest = ForgeRegistries.ITEMS.getHolder(ResourceLocation.tryParse(chestStr));
                holderChest.ifPresent(itemHolder -> this.setItemSlot(EquipmentSlot.CHEST, itemHolder.value().getDefaultInstance()));

                Optional<Holder<Item>> holderLegs = ForgeRegistries.ITEMS.getHolder(ResourceLocation.tryParse(legsStr));
                holderLegs.ifPresent(itemHolder -> this.setItemSlot(EquipmentSlot.LEGS, itemHolder.value().getDefaultInstance()));

                Optional<Holder<Item>> holderFeet = ForgeRegistries.ITEMS.getHolder(ResourceLocation.tryParse(feetStr));
                holderFeet.ifPresent(itemHolder -> this.setItemSlot(EquipmentSlot.FEET, itemHolder.value().getDefaultInstance()));

                Optional<Holder<Item>> holderMainHand = ForgeRegistries.ITEMS.getHolder(ResourceLocation.tryParse(mainHandStr));
                holderMainHand.ifPresent(itemHolder -> this.setItemSlot(EquipmentSlot.MAINHAND, itemHolder.value().getDefaultInstance()));

                Optional<Holder<Item>> holderOffHand = ForgeRegistries.ITEMS.getHolder(ResourceLocation.tryParse(offHandStr));
                holderOffHand.ifPresent(itemHolder -> this.setItemSlot(EquipmentSlot.OFFHAND, itemHolder.value().getDefaultInstance()));
            }
        }
    }

    @Override
    public void setTarget(@Nullable LivingEntity p_21544_) {
        if (p_21544_ != null && AttackUtil.isTooDeepUnderwater(p_21544_)) p_21544_ = null;
        super.setTarget(p_21544_);

        this.setUpkeepTimer(500);
    }

    public List<List<String>> getEquipment() {
        return null;
    }

    public double getMeleeStartRange() {
        return 32D;
    }

    public abstract void initSpawn();

    public static void applySpawnValues(AbstractRecruitEntity recruit){
        recruit.setHunger(50);
        recruit.setMoral(50);
        recruit.setListen(true);
        recruit.setXpLevel(1);

        applyBiomeAndVariant(recruit);
    }

    public static void applyBiomeAndVariant(AbstractRecruitEntity recruit){
        //ForgeBiomeTagsProvider
        Holder<Biome> biome = recruit.getCommandSenderWorld().getBiome(recruit.getOnPos());
        byte biomeByte = 2; //PLAINS
        int variant = recruit.random.nextInt(0, 14);
        //DESERT
        if(biome.is(Biomes.ERODED_BADLANDS) || biome.containsTag(Tags.Biomes.IS_DESERT) || biome.containsTag(Tags.Biomes.IS_SANDY) && !biome.containsTag(Tags.Biomes.IS_WET_OVERWORLD)){
            biomeByte = 0;
            variant = recruit.random.nextInt(15, 19);
        }
        //TAIGA
        else if(biome.is(Tags.Biomes.IS_CONIFEROUS) && biome.is(Tags.Biomes.IS_COLD_OVERWORLD) && !(biome.is(Tags.Biomes.IS_SNOWY))){
            biomeByte = 6;
            variant = recruit.random.nextInt(5, 14);
        }
        //JUNGLE
        else if(biome.is(Tags.Biomes.IS_WET_OVERWORLD) && !biome.is(Tags.Biomes.IS_SANDY) && !biome.is(Tags.Biomes.IS_SWAMP)){
            biomeByte = 1;
            variant = recruit.random.nextInt(15, 19);
        }
        //SVANNA
        else if(biome.is(Tags.Biomes.IS_HOT_OVERWORLD) && biome.is(Tags.Biomes.IS_SPARSE_OVERWORLD)){
            biomeByte = 3;
            variant = recruit.random.nextInt(15, 19);
        }
        //SNOWY
        else if(biome.is(Tags.Biomes.IS_SNOWY)){
            biomeByte = 4;
            variant = recruit.random.nextInt(5, 10);
        }
        //SWAMP
        else if(biome.is(Tags.Biomes.IS_SWAMP)){
            biomeByte = 5;
            variant = recruit.random.nextInt(5, 14);
        }

        recruit.setBiome(biomeByte);
        recruit.setVariant(variant);
    }

    /**
     * Applies the biome skin + variant to a recruit based on the {@link VillagerType} of the
     * villager it was created from, so a desert villager yields a desert recruit, a savanna
     * villager a savanna recruit, and so on. This mirrors the biome -> (biomeByte, variant range)
     * mapping used by {@link #applyBiomeAndVariant}, but keyed off the villager's actual type
     * instead of the recruit's current position (which may not be set yet at creation time, and
     * would otherwise sample whatever biome the recruit happens to stand in).
     */
    public static void applyVariantFromVillager(AbstractRecruitEntity recruit, Villager villager){
        VillagerType type = villager.getVillagerData().getType();
        byte biomeByte;
        int variant;

        if(type == VillagerType.DESERT){
            biomeByte = 0;
            variant = recruit.random.nextInt(15, 19);
        }
        else if(type == VillagerType.JUNGLE){
            biomeByte = 1;
            variant = recruit.random.nextInt(15, 19);
        }
        else if(type == VillagerType.SAVANNA){
            biomeByte = 3;
            variant = recruit.random.nextInt(15, 19);
        }
        else if(type == VillagerType.SNOW){
            biomeByte = 4;
            variant = recruit.random.nextInt(5, 10);
        }
        else if(type == VillagerType.SWAMP){
            biomeByte = 5;
            variant = recruit.random.nextInt(5, 14);
        }
        else if(type == VillagerType.TAIGA){
            biomeByte = 6;
            variant = recruit.random.nextInt(5, 14);
        }
        else { // VillagerType.PLAINS and any unknown/modded type fall back to plains
            biomeByte = 2;
            variant = recruit.random.nextInt(0, 14);
        }

        recruit.setBiome(biomeByte);
        recruit.setVariant(variant);
    }

    public boolean isEffectedByCommand(UUID player_uuid) {
        return isEffectedByCommand(player_uuid, null);
    }

    public boolean isEffectedByCommand(UUID player_uuid, UUID group) {
        if (!this.isOwned() || !this.isAlive() || !this.getListen()) return false;
        if (this.isGarrison()) return false;

        if (!this.getOwnerUUID().equals(player_uuid)) return false;

        if (group == null) {
            return true;
        }

        return this.getGroup() != null && this.getGroup().equals(group);
    }
    public boolean isOwned(){
        return getIsOwned();
    }

    public boolean isOwnedBy(Player player){
        return player.getUUID() == this.getOwnerUUID() || player == this.getOwner();
    }

    ////////////////////////////////////ON FUNCTIONS////////////////////////////////////

    public InteractionResult mobInteract(@NotNull Player player, @NotNull InteractionHand hand) {
        String name = this.getName().getString();
        Team ownerTeam = this.getTeam();
        boolean isPlayerTarget = this.getTarget() != null && getTarget().equals(player);

        if(isPlayerTarget) return InteractionResult.PASS;

        // garrison recruits are commanded by their Governor: a normal right-click is not taken (crouch opens the inventory)
        if (this.isGarrison() && !player.isCrouching() && this.isOwned() && player.getUUID().equals(this.getOwnerUUID())
                && !(player.isCreative() && player.getItemInHand(hand).getItem().equals(ModItems.RECRUIT_SPAWN_EGG.get()))) {
            return InteractionResult.PASS;
        }

        if (this.getCommandSenderWorld().isClientSide) {
            boolean flag = this.isOwnedBy(player) || !this.canBeHired();
            return flag ? InteractionResult.CONSUME : InteractionResult.PASS;
        } else {
            if (player.isCreative() && player.getItemInHand(hand).getItem().equals(ModItems.RECRUIT_SPAWN_EGG.get())){
                openDebugScreen(player);
                //Main.LOGGER.warn("" + this.getName().getString() + " Target: " + getTarget());

                return InteractionResult.SUCCESS;
            }
            if(this instanceof VillagerNobleEntity noble && player instanceof ServerPlayer serverPlayer){
                noble.openNobleScreen(serverPlayer);
                return InteractionResult.SUCCESS;
            }
            if ((this.isOwned() && player.getUUID().equals(this.getOwnerUUID()))) {
                if (player.isCrouching()) {
                    this.openGUI(player);
                    this.navigation.stop();
                    return InteractionResult.SUCCESS;
                }
                if(!player.isCrouching()) {

                    this.setUpkeepTimer(this.getUpkeepCooldown());
                    if(this.getShouldMount()) this.setShouldMount(false);

                    int state = this.getFollowState();
                    switch (state) {
                        default -> {
                            setFollowState(1);
                            player.sendSystemMessage(TEXT_FOLLOW(name));
                        }
                        case 1 -> {
                            setFollowState(4);
                            player.sendSystemMessage(TEXT_HOLD_YOUR_POS(name));
                        }
                        case 3 -> {
                            setFollowState(0);
                            player.sendSystemMessage(TEXT_WANDER(name));
                        }
                    }
                    if(this instanceof AbstractLeaderEntity) CommandEvents.checkPatrolLeaderState(this);
                    return InteractionResult.SUCCESS;
                }
            }
            else if(this.isOwned() && this.getTeam() != null && !player.getUUID().equals(this.getOwnerUUID()) &&
                    FactionEvents.recruitsFactionManager.getFactionByStringID(this.getTeam().getName()).getTeamLeaderUUID().equals(player.getUUID())){
                Main.SIMPLE_CHANNEL.send(PacketDistributor.PLAYER.with(() -> (ServerPlayer) player), new MessageToClientOpenTakeOverScreen(this.getUUID()));
            }
            else if (!this.isOwned() && !isPlayerTarget && this.canBeHired()) {
                this.openHireGUI(player);
                this.dialogue(name, player);
                this.navigation.stop();
                return InteractionResult.SUCCESS;
            }
            return super.mobInteract(player, hand);
        }
    }

    public boolean hire(Player player, RecruitsGroup group, boolean message) {
        if (!this.getCommandSenderWorld().isClientSide()) {
            RecruitEvent.Hired hireEvent = new RecruitEvent.Hired(this, player);
            MinecraftForge.EVENT_BUS.post(hireEvent);
            if (hireEvent.isCanceled()) return false;
        }
        String name = this.getName().getString() + ": ";
        Team ownerTeam = player.getTeam();// player is the new owner
        String stringId = ownerTeam != null ? ownerTeam.getName() : "";
        if (!RecruitEvents.recruitsPlayerUnitManager.canPlayerRecruit(stringId, player.getUUID())) {

            player.sendSystemMessage(INFO_RECRUITING_MAX(name));
            return false;
        }
        else {
            this.makeHireSound();

            this.resetPaymentTimer();
            this.setOwnerUUID(Optional.of(player.getUUID()));
            this.setIsOwned(true);
            this.navigation.stop();
            this.setTarget(null);
            this.setFollowState(2);
            this.setAggroState(0);
            if(group != null) this.setGroupUUID(group.getUUID());
            this.despawnTimer = -1;

            if(!this.getCommandSenderWorld().isClientSide()){
                RecruitEvents.recruitsPlayerUnitManager.addRecruits(player.getUUID(), 1);

                if(group != null){
                    RecruitEvents.recruitsGroupsManager.addMember(group.getUUID(), this.getUUID(),  (ServerLevel) this.getCommandSenderWorld());
                    RecruitEvents.recruitsGroupsManager.broadCastGroupsToPlayer(player);
                }

                if(ownerTeam != null){
                    FactionEvents.addRecruitToTeam(this, ownerTeam, (ServerLevel) this.getCommandSenderWorld());
                }
            }

            if(message){
                int i = this.random.nextInt(4);
                switch (i) {
                    default -> {
                        player.sendSystemMessage(TEXT_RECRUITED1(name));
                    }
                    case 2 -> {
                        player.sendSystemMessage(TEXT_RECRUITED2(name));
                    }
                    case 3 -> {
                        player.sendSystemMessage(TEXT_RECRUITED3(name));
                    }
                }
            }
        }

        return true;
    }

    public void dialogue(String name, Player player) {
        int i = this.random.nextInt(4);
        switch (i) {
            case 1 -> {
                player.sendSystemMessage(TEXT_HELLO_1(name));
            }
            case 2 -> {
                player.sendSystemMessage(TEXT_HELLO_2(name));
            }
            case 3 -> {
                player.sendSystemMessage(TEXT_HELLO_3(name));
            }
        }
    }

    ////////////////////////////////////ATTACK FUNCTIONS////////////////////////////////////

    public boolean hurt(@NotNull DamageSource dmg, float amt) {
        if (this.isInvulnerableTo(dmg)) {
            return false;
        } else {
            Entity entity = dmg.getEntity();
            if (entity != null && !(entity instanceof Player) && !(entity instanceof AbstractArrow)) {
                amt = (amt + 1.0F) / 2.0F;
            }
            if(isBlocking()) hurtCurrentlyUsedShield(amt);
            this.reactToHit(entity);
            return super.hurt(dmg, amt);
        }
    }

    /**
     * What a recruit does when he is hit: morale drops, he turns on the attacker (if closer than his target),
     * and whoever he protects or who protects him does too. Also used for a captain when his ship is hit
     * (CaptainEntity#onShipHit), without the damage.
     */
    public void reactToHit(@Nullable Entity attacker) {
        if(this.getMorale() > 0) this.setMoral(this.getMorale() - 0.25F);

        if(attacker instanceof LivingEntity living && RecruitEvents.canAttack(this, living)){
            if(this.getFollowState() == 5){//Protecting
                List<AbstractRecruitEntity> list = this.getCommandSenderWorld().getEntitiesOfClass(AbstractRecruitEntity.class, this.getBoundingBox().inflate(32D));
                for(AbstractRecruitEntity recruit : list){
                    if (recruit.getUUID().equals(recruit.getProtectUUID()) && recruit.isAlive() && !recruit.equals(living)){
                        //Patrolleader
                        recruit.setTarget(living);
                    }
                }
            }


            if(this.getTarget() != null){
                double d1 = this.distanceToSqr(this.getTarget());
                double d2 = this.distanceToSqr(living);

                if(d2 < d1) this.setTarget(living);
            }
            else
                this.setTarget(living);

            if(this.getShouldProtect() && this.getProtectingMob() instanceof AbstractRecruitEntity patrolLeader){
                patrolLeader.setTarget(living);
            }
        }
    }

    public boolean doHurtTarget(@NotNull Entity entity) {
        float f = (float)this.getAttributeValue(Attributes.ATTACK_DAMAGE);
        if (entity instanceof LivingEntity) {
            f += EnchantmentHelper.getDamageBonus(this.getMainHandItem(), ((LivingEntity)entity).getMobType());
        }

        int i = EnchantmentHelper.getFireAspect(this);
        if (i > 0) {
            entity.setSecondsOnFire(i * 4);
        }

        boolean flag = entity.hurt(this.damageSources().mobAttack(this), f);
        if (flag) {

            this.doEnchantDamageEffects(this, entity);
            this.setLastHurtMob(entity);
        }
        this.addXp(1);
        if(this.getHunger() > 0) this.setHunger(this.getHunger() - 0.1F);
        this.checkLevel();
        if(this.getMorale() < 100) this.setMoral(this.getMorale() + 0.25F);
        this.damageMainHandItem();
        return true;
    }

    public void addLevelBuffs(){
        int level = getXpLevel();
        if(level <= 10){
            getAttribute(Attributes.MAX_HEALTH).addPermanentModifier(new AttributeModifier("heath_bonus_level", 2D, AttributeModifier.Operation.ADDITION));
            getAttribute(Attributes.ATTACK_DAMAGE).addPermanentModifier(new AttributeModifier("attack_bonus_level", 0.03D, AttributeModifier.Operation.ADDITION));
            getAttribute(Attributes.KNOCKBACK_RESISTANCE).addPermanentModifier(new AttributeModifier("knockback_bonus_level", 0.0012D, AttributeModifier.Operation.ADDITION));
            getAttribute(Attributes.MOVEMENT_SPEED).addPermanentModifier(new AttributeModifier("speed_bonus_level", 0.0025D, AttributeModifier.Operation.ADDITION));
        }
        if(level > 10){
            getAttribute(Attributes.MAX_HEALTH).addPermanentModifier(new AttributeModifier("heath_bonus_level", 2D, AttributeModifier.Operation.ADDITION));
        }
    }

    public void addLevelBuffsForLevel(int level){

        for(int i = 0; i < level; i++) {
            if (level <= 10) {
                getAttribute(Attributes.MAX_HEALTH).addPermanentModifier(new AttributeModifier("heath_bonus_level", 2D, AttributeModifier.Operation.ADDITION));
                getAttribute(Attributes.ATTACK_DAMAGE).addPermanentModifier(new AttributeModifier("attack_bonus_level", 0.03D, AttributeModifier.Operation.ADDITION));
                getAttribute(Attributes.KNOCKBACK_RESISTANCE).addPermanentModifier(new AttributeModifier("knockback_bonus_level", 0.0012D, AttributeModifier.Operation.ADDITION));
                getAttribute(Attributes.MOVEMENT_SPEED).addPermanentModifier(new AttributeModifier("speed_bonus_level", 0.0025D, AttributeModifier.Operation.ADDITION));}
            if (level > 10) {
                getAttribute(Attributes.MAX_HEALTH).addPermanentModifier(new AttributeModifier("heath_bonus_level", 2D, AttributeModifier.Operation.ADDITION));
            }
        }
    }

    /*
           .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.3D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.1D)
                .add(Attributes.ATTACK_DAMAGE, 1.0D)
                .add(Attributes.FOLLOW_RANGE, 32.0D);
    */
    /**
     Important for mod compat: See smallships or siege weapons mod
     **/
    public boolean isAlliedTo(@Nullable Team team) {
        if(team == null) return false;
        Team recTeam = this.getTeam();
        if(!this.getCommandSenderWorld().isClientSide() && recTeam != null){
            RecruitsDiplomacyManager.DiplomacyStatus status = FactionEvents.recruitsDiplomacyManager.getRelation(recTeam.getName(), team.getName());
            return status == RecruitsDiplomacyManager.DiplomacyStatus.ALLY;
        }
        return super.isAlliedTo(team);
    }

    public void die(DamageSource dmg) {
        Component deathMessage = this.getCombatTracker().getDeathMessage();
        super.die(dmg);
        if (this.dead) {
            if (this.getCommandSenderWorld().isClientSide()) return;

            if (this.getCommandSenderWorld().getGameRules().getBoolean(GameRules.RULE_SHOWDEATHMESSAGES) && this.getOwner() instanceof ServerPlayer) {
                this.getOwner().sendSystemMessage(deathMessage);
            }

            if(this.getTeam() != null){
                RecruitsFaction faction = FactionEvents.recruitsFactionManager.getFactionByStringID(this.getTeam().getName());
                if(faction != null) faction.addNPCs(-1);
                FactionEvents.recruitsFactionManager.broadcastToFactionPlayers(this.getTeam().getName(), (ServerLevel) this.getCommandSenderWorld());
            }

            if(this.getGroup() != null){
                RecruitEvents.recruitsGroupsManager.removeMember(this.getGroup(), this.getUUID(), (ServerLevel) this.getCommandSenderWorld());
            }

            if(this.isOwned() && !this.isGarrison()){
                RecruitEvents.recruitsPlayerUnitManager.removeRecruits(this.getOwnerUUID(), 1);
            }
            FactionEvents.removeRecruitFromTeam(this, this.getTeam(), (ServerLevel) this.getCommandSenderWorld());
        }
    }

    ////////////////////////////////////OTHER FUNCTIONS////////////////////////////////////

    public void updateMorale(){
        if(this instanceof VillagerNobleEntity){
            return;
        }
        //fast recovery
        float currentMorale = getMorale();
        float newMorale = currentMorale;

        if (isStarving() && this.isOwned()){
            if(currentMorale > 0) newMorale -= 2F;
        }

        if (this.isOwned() && !isSaturated()){
            if(currentMorale > 35) newMorale -= 1F;
        }

        if(this.isSaturated() || getHealth() >= getMaxHealth() * 0.85){
            if(currentMorale < 65) newMorale += 2F;
        }

        if(newMorale < 0) newMorale = 0;

        this.setMoral(newMorale);
    }

    public void applyMoralEffects(){
        boolean confused =  0 <= getMorale() && getMorale() < 20;
        boolean lowMoral =  20 <= getMorale() && getMorale() < 40;
        boolean highMoral =  90 <= getMorale() && getMorale() <= 100;

        if (confused) {
            if (!this.hasEffect(MobEffects.WEAKNESS))
                this.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 200, 3, false, false, true));
            if (!this.hasEffect(MobEffects.MOVEMENT_SLOWDOWN))
                this.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 200, 2, false, false, true));
            if (!this.hasEffect(MobEffects.CONFUSION))
                this.addEffect(new MobEffectInstance(MobEffects.CONFUSION, 200, 1, false, false, true));
        }

        if (lowMoral) {
            if (!this.hasEffect(MobEffects.WEAKNESS))
                this.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 200, 1, false, false, true));
            if (!this.hasEffect(MobEffects.MOVEMENT_SLOWDOWN))
                this.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 200, 1, false, false, true));
        }

        if (highMoral) {
            if (!this.hasEffect(MobEffects.DAMAGE_BOOST))
                this.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 200, 0, false, false, true));
            if (!this.hasEffect(MobEffects.DAMAGE_RESISTANCE))
                this.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 200, 0, false, false, true));
        }
    }

    public void updateHunger(){
        if(this instanceof VillagerNobleEntity){
            return;
        }

        float hunger = getHunger();

        if (this.getFollowState() == 2) {
            hunger -= 1/60F;
        }
        else{
            hunger -= 2/60F;
        }

        if (hunger < 0) hunger = 0;

        this.setHunger(hunger);

        if(RecruitsServerConfig.RecruitsStarving.get()){
            if(hunger == 0){
                this.hurt(this.damageSources().starve(), 0.25F);
            }
        }
    }

    /**
     * Makes up for the time this recruit was out of the world on a simulated journey
     * (see {@link com.talhanation.recruits.world.SimulatedTravelManager}): hunger, meals from his own inventory,
     * morale, healing and the payment timer, by the same numbers as the tick and the {@code RecruitEatGoal}.
     * Nobody starves or is paid on the way: hunger ends at 0 at worst and a payment that became due is settled
     * by the normal tick once he is back.
     */
    public void catchUpAwayTime(long ticks) {
        if (ticks <= 0L || this instanceof VillagerNobleEntity) return;

        if (RecruitsServerConfig.RecruitsPayment.get() && this.paymentTimer > 0) {
            this.paymentTimer = (int) Math.max(0L, this.paymentTimer - ticks);
        }
        if (this.getUpkeepTimer() > 0) this.setUpkeepTimer((int) Math.max(0L, this.getUpkeepTimer() - ticks));
        if (!RecruitsServerConfig.RecruitsUpdateHungerAndMorale.get()) return;

        float hunger = this.getHunger();
        float morale = this.getMorale();
        long minutes = Math.min(ticks / 1200L, 20000L);
        for (long minute = 0; minute < minutes; minute++) {
            hunger = Math.max(0F, hunger - 2F); // updateHunger(): 2/60 per second on the move
            if (hunger <= 50F) {
                float meal = this.takeMealFromInventory();
                if (meal >= 0F) {
                    hunger = Math.min(100F, hunger + meal);
                    morale = Math.min(100F, morale + 2.5F);
                }
            }
            // updateMorale(), once a minute
            if (hunger <= 1F && this.isOwned() && morale > 0F) morale -= 2F;
            if (this.isOwned() && hunger < 90F && morale > 35F) morale -= 1F;
            if ((hunger >= 90F || this.getHealth() >= this.getMaxHealth() * 0.85F) && morale < 65F) morale += 2F;
            if (morale < 0F) morale = 0F;
        }
        hunger = Math.max(0F, hunger - (ticks % 1200L) / 20F * (2F / 60F));

        this.setHunger(hunger);
        this.setMoral(morale);
        if (minutes > 0 && hunger >= 70F) this.heal(this.getMaxHealth());
    }

    /** Eats one item from the inventory without the eating time. @return the hunger it gives, -1 if there is no food */
    private float takeMealFromInventory() {
        for (int i = 0; i < this.getInventorySize(); i++) {
            ItemStack stack = this.getInventory().getItem(i);
            if (stack.isEmpty() || !this.canEatItemStack(stack)) continue;
            FoodProperties food = stack.getItem().getFoodProperties(stack, this);
            if (food == null) continue;
            stack.shrink(1);
            this.getInventory().setChanged();
            return food.getSaturationModifier() + food.getNutrition() * 5F;
        }
        return -1F;
    }

    public boolean needsToGetFood(){
        int timer = this.getUpkeepTimer();
        boolean needsToEat = this.needsToEat();
        boolean hasFood = this.hasFoodInInv();
        boolean isChest = this.getUpkeepPos() != null;
        boolean isEntity = this.getUpkeepUUID() != null;

        return (upkeepInProgress || forcedUpkeep || (!hasFood && timer == 0 && needsToEat) && (isChest || isEntity)) && !getShouldProtect();
    }

    /** Food this recruit will really eat - blacklisted food (spider eyes, ...) does not count, otherwise he never goes to the upkeep. */
    public boolean hasFoodInInv(){
        return this.getInventory().items
                .stream()
                .anyMatch(this::canEatItemStack);
    }

    public boolean needsToEat(){
        if (getHunger() <= 50F){
            return true;
        }
        if (getHunger() <= 70F && getHealth() != getMaxHealth() && this.getTarget() == null && this.getIsOwned()){
            return true;
        }
        else return getHealth() <= (getMaxHealth() * 0.30) && this.getTarget() == null;
    }

    public boolean needsToPotion(){
        LivingEntity target = this.getTarget();
        if(target != null){
            return getHealth() <= (getMaxHealth() * 0.60) || target.getHealth() > this.getHealth();
        }
        return false;
    }

    public boolean isStarving(){
        return (getHunger() <= 1F );
    }

    public boolean isSaturated(){
        return (getHunger() >= 90F);
    }

    public void checkLevel(){
        int currentXp = this.getXp();
        if (currentXp >= RecruitsServerConfig.RecruitsMaxXpForLevelUp.get()){
            this.addXpLevel(1);
            this.setXp(0);
            this.heal(10F);
            this.recalculateCost();

            if(this.getMorale() < 100)
                this.setMoral(getMorale() + 5F);
            if (!this.getCommandSenderWorld().isClientSide()) {
                MinecraftForge.EVENT_BUS.post(new RecruitEvent.LevelUp(this, this.getXpLevel()));
            }
        }
    }

    private void recalculateCost() {
        int currCost = getCost();
        int armorBonus = this.getArmorValue() * 2;
        //Main.LOGGER.debug("armorBonus: " + armorBonus);

        int weaponBonus = 4;
        //Main.LOGGER.debug("weaponBonus: " + weaponBonus);

        int speedBonus = (int) (this.getSpeed() * 2);
        //Main.LOGGER.debug("speedBonus: " + speedBonus);

        int shieldBonus = this.getOffhandItem().getItem() instanceof ShieldItem ? 10 : 0;
        //Main.LOGGER.debug("shieldBonus: " + shieldBonus);

        int newCost = Math.abs((shieldBonus + speedBonus + weaponBonus + armorBonus + currCost + getXpLevel() * 2));
        this.setCost(newCost);
    }

    public void makeLevelUpSound() {
        this.getCommandSenderWorld().playSound(null, this.getX(), this.getY() + 1 , this.getZ(), SoundEvents.PLAYER_LEVELUP, this.getSoundSource(), 1.0F, 0.8F + 0.4F * this.random.nextFloat());

        if(RecruitsClientConfig.RecruitsLookLikeVillagers.get())
            this.getCommandSenderWorld().playSound(null, this.getX(), this.getY() + 1 , this.getZ(), SoundEvents.VILLAGER_CELEBRATE, this.getSoundSource(), 1.0F, 0.8F + 0.4F * this.random.nextFloat());
    }

    public void makeHireSound() {
        if(RecruitsClientConfig.RecruitsLookLikeVillagers.get())
            this.playSound(SoundEvents.VILLAGER_AMBIENT, 1.0F, 0.8F + 0.4F * this.random.nextFloat());
    }

    @Override
    public boolean canBeLeashed(@NotNull Player player) {
        return false;
    }

    public int getCost(){
        return entityData.get(COST);
    }

    protected void hurtArmor(@NotNull DamageSource damageSource, float damage) {
        if(this.level().isClientSide()) return;

        ItemStack headArmor = this.getItemBySlot(EquipmentSlot.HEAD);
        boolean hasHeadArmor = !headArmor.isEmpty();

        if (((!(damageSource.is(DamageTypes.IN_FIRE) && (damageSource.is(DamageTypes.ON_FIRE))) || !headArmor.getItem().isFireResistant()) && headArmor.getItem() instanceof ArmorItem)){
            //damage
            headArmor.hurtAndBreak(1, this, (recruit) -> {
                recruit.broadcastBreakEvent(EquipmentSlot.HEAD);
            });
        }

        if (this.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && hasHeadArmor) {
            this.inventory.setItem(0, ItemStack.EMPTY);
            this.getInventory().setChanged();
            this.playSound(SoundEvents.ITEM_BREAK, 0.8F, 0.8F + this.getCommandSenderWorld().random.nextFloat() * 0.4F);
            this.tryToReequip(EquipmentSlot.HEAD);
        }

        ItemStack chestArmor = this.getItemBySlot(EquipmentSlot.CHEST);
        boolean hasChestArmor = !chestArmor.isEmpty();
        if (((!(damageSource.is(DamageTypes.IN_FIRE) && (damageSource.is(DamageTypes.ON_FIRE))) || !chestArmor.getItem().isFireResistant()) && chestArmor.getItem() instanceof ArmorItem)){
            //damage
            chestArmor.hurtAndBreak(1, this, (recruit) -> {
                recruit.broadcastBreakEvent(EquipmentSlot.CHEST);
            });
        }
        if (this.getItemBySlot(EquipmentSlot.CHEST).isEmpty() && hasChestArmor) {
            this.inventory.setItem(1, ItemStack.EMPTY);
            this.getInventory().setChanged();
            this.playSound(SoundEvents.ITEM_BREAK, 0.8F, 0.8F + this.getCommandSenderWorld().random.nextFloat() * 0.4F);
            this.tryToReequip(EquipmentSlot.CHEST);
        }

        ItemStack legsArmor = this.getItemBySlot(EquipmentSlot.LEGS);
        boolean hasLegsArmor = !legsArmor.isEmpty();

        if (((!(damageSource.is(DamageTypes.IN_FIRE) && (damageSource.is(DamageTypes.ON_FIRE))) || !legsArmor.getItem().isFireResistant()) && legsArmor.getItem() instanceof ArmorItem)){
            //damage
            legsArmor.hurtAndBreak(1, this, (recruit) -> {
                recruit.broadcastBreakEvent(EquipmentSlot.LEGS);
            });
        }
        if (this.getItemBySlot(EquipmentSlot.LEGS).isEmpty() && hasLegsArmor) {
            this.inventory.setItem(2, ItemStack.EMPTY);
            this.getInventory().setChanged();
            this.playSound(SoundEvents.ITEM_BREAK, 0.8F, 0.8F + this.getCommandSenderWorld().random.nextFloat() * 0.4F);
            this.tryToReequip(EquipmentSlot.LEGS);
        }


        ItemStack feetArmor = this.getItemBySlot(EquipmentSlot.FEET);
        boolean hasFeetArmor = !feetArmor.isEmpty();

        if (((!(damageSource.is(DamageTypes.IN_FIRE) && (damageSource.is(DamageTypes.ON_FIRE))) || !feetArmor.getItem().isFireResistant()) && feetArmor.getItem() instanceof ArmorItem)){
            //damage
            feetArmor.hurtAndBreak(1, this, (p_43296_) -> {

            });

        }
        if (this.getItemBySlot(EquipmentSlot.FEET).isEmpty() && hasFeetArmor) {
            this.inventory.setItem(3, ItemStack.EMPTY);
            this.getInventory().setChanged();
            this.playSound(SoundEvents.ITEM_BREAK, 0.8F, 0.8F + this.getCommandSenderWorld().random.nextFloat() * 0.4F);
            this.tryToReequip(EquipmentSlot.FEET);
        }
    }

    public void damageMainHandItem() {
        if(this.level().isClientSide()) return;

        ItemStack handItem = this.getItemBySlot(EquipmentSlot.MAINHAND);
        boolean hasHandItem = !handItem.isEmpty();

        this.getMainHandItem().hurtAndBreak(1, this, (recruit) -> {
            recruit.broadcastBreakEvent(EquipmentSlot.MAINHAND);
        });

        if (this.getMainHandItem().isEmpty() && hasHandItem) {
            this.inventory.setItem(5, ItemStack.EMPTY);
            this.getInventory().setChanged();
            this.playSound(SoundEvents.ITEM_BREAK, 0.8F, 0.8F + this.getCommandSenderWorld().random.nextFloat() * 0.4F);
            this.tryToReequip(EquipmentSlot.MAINHAND);
        }
    }

    public void tryToReequip(EquipmentSlot equipmentSlot){
        for(int i = 6; i < 15; i++){
            ItemStack itemStack = this.getInventory().getItem(i);
            if(canEquipItemToSlot(itemStack, equipmentSlot)) {
                this.setItemSlot(equipmentSlot, itemStack);
                this.inventory.setItem(getInventorySlotIndex(equipmentSlot), itemStack);
                this.inventory.removeItemNoUpdate(i);
                Equipable equipable = Equipable.get(itemStack);
                if(equipable != null)
                    this.getCommandSenderWorld().playSound(null, this.getX(), this.getY(), this.getZ(), equipable.getEquipSound(), this.getSoundSource(), 1.0F, 1.0F);
            }
        }
    }

    public void tryToReequipShield(){
        for(ItemStack itemStack : this.getInventory().items){
            if(itemStack.getItem() instanceof ShieldItem){
                this.setItemSlot(EquipmentSlot.OFFHAND, itemStack);
                this.inventory.setItem(getInventorySlotIndex(EquipmentSlot.OFFHAND), itemStack);
                Equipable equipable = Equipable.get(itemStack);
                if(equipable != null)
                    this.getCommandSenderWorld().playSound(null, this.getX(), this.getY(), this.getZ(), equipable.getEquipSound(), this.getSoundSource(), 1.0F, 1.0F);

                itemStack.shrink(1);
            }
        }
    }

    @Override
    protected void hurtCurrentlyUsedShield(float damage) {
        if(this.level().isClientSide()) return;

        this.getOffhandItem().hurtAndBreak(1, this, (recruit) -> {
            recruit.broadcastBreakEvent(EquipmentSlot.OFFHAND);
        });

        if (this.getOffhandItem().isEmpty()) {
            this.inventory.setItem(4, ItemStack.EMPTY);
            this.getInventory().setChanged();
            this.playSound(SoundEvents.SHIELD_BREAK, 0.8F, 0.8F + this.getCommandSenderWorld().random.nextFloat() * 0.4F);
            this.tryToReequipShield();
        }
    }

    @Override
    public boolean killedEntity(@NotNull ServerLevel level, @NotNull LivingEntity living) {
        super.killedEntity(level, living);

        this.addXp(5);
        this.setKills(this.getKills() + 1);
        if(this.getMorale() < 100) this.setMoral(this.getMorale() + 1);

        if(living instanceof Player){
            this.addXp(45);
            if(this.getMorale() < 100) this.setMoral(this.getMorale() + 9);
        }

        if(living instanceof Raider){
            this.addXp(5);
            if(this.getMorale() < 100) this.setMoral(this.getMorale() + 2);
        }

        if(living instanceof Villager villager){
            if (villager.isBaby()) if(this.getMorale() > 0) this.setMoral(this.getMorale() - 10);
            else {
                if (this.getMorale() > 0) this.setMoral(this.getMorale() - 2);
            }
        }

        if(living instanceof WitherBoss){
            this.addXp(99);
            if(this.getMorale() < 100) this.setMoral(this.getMorale() + 9);
        }

        if(living instanceof IronGolem){
            this.addXp(49);
            if(this.getMorale() > 0) this.setMoral(this.getMorale() - 1);
        }

        if(living instanceof EnderDragon){
            this.addXp(999);
            if(this.getMorale() < 100) this.setMoral(this.getMorale() + 49);
        }

        this.checkLevel();
        return true;
    }

    @Override
    protected void blockUsingShield(@NotNull LivingEntity living) {
        super.blockUsingShield(living);
        if (living.getMainHandItem().canDisableShield(this.useItem, this, living))
            this.disableShield();
    }

    public void disableShield() {
        this.blockCoolDown = this.getBlockCoolDown();
        this.stopUsingItem();
        this.getCommandSenderWorld().broadcastEntityEvent(this, (byte) 30);
    }

    public boolean canBlock(){
        return this.blockCoolDown == 0;
    }

    public void updateShield(){
        if(this.blockCoolDown > 0){
            this.blockCoolDown--;
        }
    }

    public int getMountTimer() {
        return this.mountTimer;
    }

    @Override
    public void openGUI(Player player) {
        if (player instanceof ServerPlayer) {
            NetworkHooks.openScreen((ServerPlayer) player, new MenuProvider() {
                @Override
                public @NotNull Component getDisplayName() {
                    return getName();
                }

                @Override
                public @NotNull AbstractContainerMenu createMenu(int i, @NotNull Inventory playerInventory, @NotNull Player playerEntity) {
                    return new RecruitInventoryMenu(i, AbstractRecruitEntity.this, playerInventory);
                }
            }, packetBuffer -> {packetBuffer.writeUUID(getUUID());});
        } else {
            Main.SIMPLE_CHANNEL.sendToServer(new MessageRecruitGui(player, this.getUUID()));
        }
    }

    public void openDebugScreen(Player player) {
        if (player instanceof ServerPlayer) {
            NetworkHooks.openScreen((ServerPlayer) player, new MenuProvider() {
                @Override
                public @NotNull Component getDisplayName() {
                    return getName();
                }

                @Override
                public AbstractContainerMenu createMenu(int i, @NotNull Inventory playerInventory, @NotNull Player playerEntity) {
                    return new DebugInvMenu(i, AbstractRecruitEntity.this, playerInventory);
                }
            }, packetBuffer -> {packetBuffer.writeUUID(getUUID());});
        } else {
            Main.SIMPLE_CHANNEL.sendToServer(new MessageDebugScreen(player, this.getUUID()));
        }
    }

    public static void openTakeOverGUI(Player player) {

    }
    public boolean canBeHired(){
        return true;
    }
    @Override
    public boolean canAttack(@Nonnull LivingEntity target) {
        if(target instanceof MessengerEntity messenger && messenger.isAtMission()) return false;
        if(RecruitsServerConfig.TargetBlackList.get().contains(target.getEncodeId())) return false;
        return RecruitEvents.canAttack(this, target);
    }
    // 0 = NEUTRAL
    // 1 = AGGRESSIVE
    // 2 = RAID
    // 3 = PASSIVE
    public boolean shouldAttack(LivingEntity target) {
        return switch (this.getState()) {
            case 3 -> false; // Passive mode: never attack
            case 0 -> shouldAttackOnNeutral(target) && canAttack(target);
            case 1 -> (shouldAttackOnNeutral(target) || shouldAttackOnAggressive(target)) && canAttack(target);
            case 2 -> !RecruitEvents.isAlly(this.getTeam(), target.getTeam()) && canAttack(target);
            default -> canAttack(target);
        };
    }

    private boolean shouldAttackOnNeutral(LivingEntity target){
        if(isMonster(target) || isAttackingOwnerOrSelf(this, target)) return true;

        if(target instanceof Villager) return false;

        return RecruitEvents.isEnemy(this.getTeam(), target.getTeam());
    }

    private boolean shouldAttackOnAggressive(LivingEntity target){
        if(target instanceof Villager) return false;

        return (target instanceof AbstractRecruitEntity || target instanceof Player) && (RecruitEvents.isNeutral(this.getTeam(), target.getTeam()) || RecruitEvents.isEnemy(this.getTeam(), target.getTeam()));
    }

    private boolean isMonster(LivingEntity target) {
        return target instanceof Enemy;
    }

    private boolean isAttackingOwnerOrSelf(AbstractRecruitEntity recruit, LivingEntity target) {
        return target.getLastHurtByMob() != null &&
                (target.getLastHurtByMob().equals(recruit) || target.getLastHurtByMob().equals(recruit.getOwner()));
    }

    public boolean isAlliedTo(Entity target) {
        if (target instanceof LivingEntity livingTarget) {
            return !RecruitEvents.canHarmTeam(this, livingTarget);
        } else {
            return super.isAlliedTo(target);
        }
    }

    //
    /*********************************************************
     * Update the current team of the recruit in following conditions:
     * - If recruit team is not the same team as the owner
     * - If recruit team is null but owner team != null
     * - If recruit team is != null but owner team is null
     *********************************************************/
    public void updateTeam(){
        if(this.isOwned() && !this.getCommandSenderWorld().isClientSide()){
            Player owner = getOwner();
            if(owner != null) {
                Team recruitTeam = this.getTeam();
                Team ownerTeam = owner.getTeam();

                if (ownerTeam == null) {
                    if(recruitTeam != null){
                        //Remove from current team because ownerTeam is null
                        FactionEvents.removeRecruitFromTeam(this, recruitTeam, (ServerLevel) this.getCommandSenderWorld());
                        FactionEvents.addNPCToData((ServerLevel) this.getCommandSenderWorld(), recruitTeam.getName(), -1 );
                    }
                    //recruit team is also null, so no do nothing
                    needsTeamUpdate = false;
                }
                else if(recruitTeam == null){
                    FactionEvents.addRecruitToTeam(this, ownerTeam, (ServerLevel) this.getCommandSenderWorld());
                    FactionEvents.addNPCToData((ServerLevel) this.getCommandSenderWorld(), ownerTeam.getName(), +1 );
                    needsTeamUpdate = false;
                }
                else if(recruitTeam == ownerTeam){
                    updateColor(ownerTeam.getName());
                    needsTeamUpdate = false;
                }
                else{
                    FactionEvents.removeRecruitFromTeam(this, recruitTeam, (ServerLevel) this.getCommandSenderWorld());
                    FactionEvents.addNPCToData((ServerLevel) this.getCommandSenderWorld(), recruitTeam.getName(), -1 );

                    FactionEvents.addRecruitToTeam(this, ownerTeam, (ServerLevel) this.getCommandSenderWorld());
                    FactionEvents.addNPCToData((ServerLevel) this.getCommandSenderWorld(), ownerTeam.getName(), +1 );
                    needsTeamUpdate = false;
                }
            }
        }
    }

    private void updateColor(String name) {
        if(!this.getCommandSenderWorld().isClientSide()){
            RecruitsFaction recruitsFaction = FactionEvents.recruitsFactionManager.getFactionByStringID(name);
            if(recruitsFaction != null && recruitsFaction.getUnitColor() != this.getColor()){
                this.setColor(recruitsFaction.getUnitColor());
                this.needsColorUpdate = false;
            }
        }
    }

    public void updateGroup() {
        if (this.getCommandSenderWorld().isClientSide()) return;

        this.needsGroupUpdate = false;

        RecruitsGroup.DisbandContext pendingDisband = RecruitEvents.recruitsGroupsManager.takePendingDisband(this.getUUID());
        if (pendingDisband != null) {
            this.disband(null, pendingDisband.keepTeam, pendingDisband.increaseCost);
            this.needsTeamUpdate = true;
            return;
        }

        if (this.getGroup() == null) return;

        UUID raw = this.getGroup();
        UUID resolved = RecruitEvents.recruitsGroupsManager.resolveGroup(raw);
        UUID finalGroup = RecruitEvents.recruitsGroupsManager.resolveRecruit(this.getUUID(), resolved);

        if (!finalGroup.equals(raw)) {
            this.setGroupUUID(finalGroup);
        }

        RecruitsGroup group = RecruitEvents.recruitsGroupsManager.getGroup(finalGroup);

        if (group == null) {
            this.setGroupUUID(null);
            return;
        }

        if (!group.members.contains(this.getUUID())) {
            this.setGroupUUID(null);
            return;
        }

        if (group.disbandContext != null && group.disbandContext.disband) {
            this.disband(null, group.disbandContext.keepTeam, group.disbandContext.increaseCost);
            this.needsTeamUpdate = true;
            return;
        }

        if (this.isOwned() && !this.getOwnerUUID().equals(group.getPlayerUUID())) {
            this.assignToPlayer(group.getPlayerUUID(), group.getUUID());
        }

        this.needsTeamUpdate = true;
    }


    public void openHireGUI(Player player) {
        if (player instanceof ServerPlayer) {
            this.navigation.stop();
            Team ownerTeam = player.getTeam();
            String stringId = ownerTeam != null ? ownerTeam.getName() : "";
            boolean canHire = RecruitEvents.recruitsPlayerUnitManager.canPlayerRecruit(stringId, player.getUUID());
            Main.SIMPLE_CHANNEL.send(PacketDistributor.PLAYER.with(()-> (ServerPlayer) player), new MessageToClientUpdateHireState(canHire));
            NetworkHooks.openScreen((ServerPlayer) player, new MenuProvider() {
                @Override
                public @NotNull Component getDisplayName() {
                    return getName();
                }

                @Override
                public AbstractContainerMenu createMenu(int i, @NotNull Inventory playerInventory, @NotNull Player playerEntity) {
                    return new RecruitHireMenu(i, playerInventory.player, AbstractRecruitEntity.this, playerInventory);
                }
            }, packetBuffer -> {packetBuffer.writeUUID(getUUID());});
        } else {
            Main.SIMPLE_CHANNEL.sendToServer(new MessageHireGui(player, this.getUUID()));
        }
    }

    public void assignToPlayer(UUID newOwner, UUID newGroupUUID){
        RecruitsGroup currentGroup = RecruitEvents.recruitsGroupsManager.getGroup(this.getGroup());
        if(currentGroup != null){
            currentGroup.removeMember(this.getUUID());
        }

        this.setGroupUUID(newGroupUUID);
        RecruitsGroup newGroup = RecruitEvents.recruitsGroupsManager.getGroup(newGroupUUID);

        this.disband(null, false, false);

        this.setOwnerUUID(Optional.of(newOwner));

        if(getOwner() != null){
            this.hire(getOwner(), newGroup, true);
            this.setFollowState(1);
        }
    }

    public void shouldMount(boolean should, UUID mount_uuid) {
        if (!this.isPassenger()){
            this.setShouldMount(should);
            if(mount_uuid != null) {
                this.setMountUUID(Optional.of(mount_uuid));
            }
            else
                this.setMountUUID(Optional.empty());
        }
        if(should) this.dismount = 0;
    }

    /**
     * Mounts a recruit leaves behind to walk to his upkeep: horses and other whitelisted mounts, siege weapons.
     * Never ships or boats - the captain has his own harbour routine and crew would end up in the water.
     */
    public boolean canDismountForUpkeep(@Nullable Entity vehicle) {
        if (vehicle == null || vehicle instanceof Boat || SmallShipsBridge.isShip(vehicle)) return false;
        return this.canMountEntity(vehicle);
    }

    /** Gets off for the upkeep and remembers the mount (MountUUID) to get back on afterwards. */
    public void dismountForUpkeep() {
        Entity vehicle = this.getVehicle();
        if (!canDismountForUpkeep(vehicle)) return;

        this.setMountUUID(Optional.of(vehicle.getUUID()));
        this.remountAfterUpkeep = true;
        this.stopRiding();
    }

    /** After the upkeep: back on the remembered mount (RecruitMountEntityGoal walks there). */
    public void tryRemountAfterUpkeep() {
        if (!this.remountAfterUpkeep) return;
        this.remountAfterUpkeep = false;
        // a dismount order in the meantime clears the MountUUID - then he stays on foot
        if (!this.isPassenger() && this.getMountUUID() != null) this.shouldMount(true, this.getMountUUID());
    }

    public void shouldProtect(boolean should, UUID protect_uuid) {
        this.setShouldProtect(should);
        if(protect_uuid != null) this.setProtectUUID(Optional.of(protect_uuid));
        else this.setProtectUUID(Optional.empty());
    }

    public void clearUpkeepPos() {
        this.entityData.set(UPKEEP_POS, Optional.empty());
    }

    public void clearUpkeepEntity() {
        this.entityData.set(UPKEEP_ID, Optional.empty());
    }

    public boolean hasUpkeep(){
        return this.getUpkeepPos() != null || this.getUpkeepUUID() != null;
    }

    public void upkeepReequip(@NotNull Container container) {
        //Try to reequip
        for (int guard = 0; guard < 128 && upkeepTakeOne(container); guard++) {
        }
    }

    public boolean upkeepTakeOne(@NotNull Container container) {
        for(int i = 0; i < container.getContainerSize(); i++) {
            ItemStack itemstack = container.getItem(i);
            if(itemstack.isEmpty()) continue;

            if(!this.canEatItemStack(itemstack) && this.wantsToPickUp(itemstack)){
                // garrison recruits wear what the Governor's template says; slots without template stay as they are
                if (!this.isGarrison() && this.canEquipItem(itemstack)) {
                    ItemStack equipment = itemstack.copy();
                    equipment.setCount(1);
                    this.equipItem(equipment);
                    itemstack.shrink(1);
                    container.setChanged();
                    return true;
                }
                if(this instanceof CrossBowmanEntity crossBowmanEntity && Main.isMusketModLoaded && IWeapon.isMusketModWeapon(crossBowmanEntity.getMainHandItem()) && itemstack.getDescriptionId().contains("cartridge")){
                    if(this.canTakeCartridge() && takeStackFrom(container, i)) return true;
                }
                else if (this instanceof IRangedRecruit && itemstack.is(ItemTags.ARROWS)){ //all that are ranged
                    if(this.canTakeArrows() && takeStackFrom(container, i)) return true;
                }
            }

            // engineer at a ground cannon: balls of any type and fine grain powder, like a player carries them
            if (this instanceof SiegeEngineerEntity engineer && engineer.siegeController == engineer.groundCannonController && GroundCannon.isAvailable()){
                if (GroundCannon.isAmmo(itemstack)){
                    if (GroundCannon.countAmmo(this.inventory) < 32 && takeStackFrom(container, i)) return true;
                }
                else if (GroundCannon.isFineGrainPowder(itemstack)){
                    if (GroundCannon.countFineGrainPowder(this.inventory) < 16 && takeStackFrom(container, i)) return true;
                }
            }

            if (this instanceof CaptainEntity && Main.isSmallShipsLoaded){
                if(itemstack.getDescriptionId().contains("cannon_ball")){
                    if(this.canTakeCannonBalls() && takeStackFrom(container, i)) return true;
                }
                else if (itemstack.is(ItemTags.PLANKS)){
                    if(this.canTakePlanks() && takeStackFrom(container, i)) return true;
                }
                else if (itemstack.is(Items.IRON_NUGGET)){
                    if(this.canTakeIronNuggets() && takeStackFrom(container, i)) return true;
                }
                // thread patches the canvas at sea, wool pays the dockyard for new canvas
                else if (itemstack.is(Items.STRING) || itemstack.is(ItemTags.WOOL)){
                    if(this.canTakeSailMaterial(itemstack) && takeStackFrom(container, i)) return true;
                }
            }
        }
        return false;
    }

    /** Moves the stack in the given container slot into the inventory; only what fits is removed. */
    private boolean takeStackFrom(Container container, int slot) {
        ItemStack stack = container.getItem(slot);
        ItemStack rest = this.inventory.addItem(stack.copy());
        int moved = stack.getCount() - rest.getCount();
        if (moved <= 0) return false;
        stack.shrink(moved);
        container.setChanged();
        return true;
    }

    public boolean canMountEntity(Entity mount) {
        return mount instanceof AbstractHorse ||
                RecruitsServerConfig.MountWhiteList.get().contains(mount.getEncodeId()) ||
                this instanceof SiegeEngineerEntity && (SiegeWeapon.isSiegeWeapon(mount) || GroundCannon.isGroundCannon(mount)) ||
                this instanceof CaptainEntity && SmallShipsBridge.isShip(mount);
    }

    public void clearTarget() {
        this.setTarget(null);
        this.setLastHurtByPlayer(null);
        this.setLastHurtMob(null);
        this.setLastHurtByMob(null);
    }

    public static enum ArmPose {
        ATTACKING,
        BLOCKING,
        BOW_AND_ARROW,
        CROSSBOW_HOLD,
        CROSSBOW_CHARGE,
        CELEBRATING,
        NEUTRAL;
    }

    public int getUpkeepCooldown() {
        return 3000;
    }

    public AbstractRecruitEntity.ArmPose getArmPose() {
        return AbstractRecruitEntity.ArmPose.NEUTRAL;
    }

    private MutableComponent TEXT_RECRUITED1(String name) {
        return Component.translatable("chat.recruits.text.recruited1", name);
    }

    private MutableComponent TEXT_RECRUITED2(String name) {
        return Component.translatable("chat.recruits.text.recruited2", name);
    }

    private MutableComponent TEXT_RECRUITED3(String name) {
        return Component.translatable("chat.recruits.text.recruited3", name);
    }

    private Component INFO_RECRUITING_MAX(String name) {
        return Component.translatable("chat.recruits.info.reached_max", name);
    }

    private MutableComponent TEXT_DISBAND(String name) {
        return Component.translatable("chat.recruits.text.disband", name);
    }

    private MutableComponent TEXT_WANDER(String name) {
        return Component.translatable("chat.recruits.text.wander", name);
    }

    private MutableComponent TEXT_HOLD_YOUR_POS(String name) {
        return Component.translatable("chat.recruits.text.holdPos", name);
    }

    private MutableComponent TEXT_FOLLOW(String name) {
        return Component.translatable("chat.recruits.text.follow", name);
    }

    private MutableComponent TEXT_HELLO_1(String name) {
        return Component.translatable("chat.recruits.text.hello_1", name);
    }

    private MutableComponent TEXT_HELLO_2(String name) {
        return Component.translatable("chat.recruits.text.hello_2", name);
    }

    private MutableComponent TEXT_HELLO_3(String name) {
        return Component.translatable("chat.recruits.text.hello_3", name);
    }

    private MutableComponent TEXT_NO_PAYMENT(String name) {
        return Component.translatable("chat.recruits.text.noPaymentInUpkeep", name);
    }

    private void pickUpArrows() {
        this.getCommandSenderWorld().getEntitiesOfClass(
                AbstractArrow.class,
                this.getBoundingBox().inflate(7D),
                (arrow) -> arrow.inGround &&
                        arrow.pickup == AbstractArrow.Pickup.ALLOWED &&
                        this.getInventory().canAddItem(Items.ARROW.getDefaultInstance())
        ).forEach((arrow) -> {
            this.getInventory().addItem(Items.ARROW.getDefaultInstance());
            arrow.moveTo(this.position());
            arrow.discard();
        });
    }

    @Override
    public boolean startRiding(Entity entity) {
        this.setMountUUID(Optional.of(entity.getUUID()));
        return super.startRiding(entity);
    }

    @Override
    public boolean removeWhenFarAway(double p_21542_) {
        return false;
    }


    public boolean canEatItemStack(ItemStack stack){
        if(stack.isEmpty() || isBlacklistedFood(stack)){
            return false;
        }
        return stack.isEdible();
    }

    public void checkPayment(Container container) {
        if(RecruitsServerConfig.RecruitsPayment.get() && isOwned()){
            if(isPaymentInContainer(container)){
                doPayment(container);
            }
            else{
                if(isPaymentInContainer(this.getInventory())){
                    doPayment(this.getInventory());
                }
                else{
                    this.doNoPaymentAction();
                    if(this.getOwner() != null){
                        this.getOwner().sendSystemMessage(TEXT_NO_PAYMENT(this.getName().getString()));
                    }
                }


            }

            resetPaymentTimer();
        }
    }

    public void doNoPaymentAction(){
        NoPaymentAction action = RecruitsServerConfig.RecruitsNoPaymentAction.get();
        switch (action){
            case MORALE_LOSS -> {
                float current = this.getMorale();
                float newMorale = (float) Math.max(0, current * 0.7);//30% loss
                this.setMoral(newMorale);
            }

            case DISBAND_KEEP_TEAM -> {
                this.disband(this.getOwner(), true, true);
            }

            case DISBAND -> {
                this.disband(this.getOwner(), false, true);
            }

            case DESPAWN -> {
                this.discard();
            }
        }

    }

    public void resetPaymentTimer(){
        int interval = RecruitsServerConfig.RecruitsPaymentInterval.get();
        this.paymentTimer = 20*60*interval;
    }

    public enum NoPaymentAction{
        MORALE_LOSS,
        DISBAND,
        DISBAND_KEEP_TEAM,
        DESPAWN;

        public static NoPaymentAction fromString(String name) {
            try {
                return NoPaymentAction.valueOf(name.toUpperCase());
            } catch (IllegalArgumentException e) {
                return MORALE_LOSS;
            }
        }
    }
}