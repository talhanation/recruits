package com.talhanation.recruits.entities;

import com.talhanation.recruits.entities.ai.UseShield;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.battle.EnemyPicture;
import com.talhanation.recruits.entities.ai.controller.PatrolLeaderAttackController;
import com.talhanation.recruits.pathfinding.AsyncGroundPathNavigation;
import com.talhanation.recruits.util.NPCArmy;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeMod;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

public class CommanderEntity extends AbstractLeaderEntity {
    private final Predicate<ItemEntity> ALLOWED_ITEMS = (item) ->
            (!item.hasPickUpDelay() && item.isAlive() && getInventory().canAddItem(item.getItem()) && this.wantsToPickUp(item.getItem()));

    /** Defending a claim; for the screen, the brain decides it. */
    private static final EntityDataAccessor<Boolean> DEFENDING = SynchedEntityData.defineId(CommanderEntity.class, EntityDataSerializers.BOOLEAN);
    /** The siege for the screen: 0 none, 1 running, 2 waiting for the order to attack, 3 waiting for the morale, 4 attack not possible. */
    private static final EntityDataAccessor<Integer> SIEGE_STATE = SynchedEntityData.defineId(CommanderEntity.class, EntityDataSerializers.INT);
    /** The estimated chance of the siege in percent. */
    private static final EntityDataAccessor<Integer> SIEGE_CHANCE = SynchedEntityData.defineId(CommanderEntity.class, EntityDataSerializers.INT);
    /** How bold he is in battle, see CommanderRisk; the brain decides it. */
    private static final EntityDataAccessor<Integer> RISK = SynchedEntityData.defineId(CommanderEntity.class, EntityDataSerializers.INT);

    /** Runs the patrol and the army of the commander with state machines. Server only, null on the client. */
    @Nullable
    private final CommanderBrain commanderBrain;
    /** Looks around in a row that found no enemy, see {@link #checkForPotentialEnemies()}. */
    private int emptyLooks;

    public CommanderEntity(EntityType<? extends AbstractLeaderEntity> entityType, Level world) {
        super(entityType, world);
        attackController = new PatrolLeaderAttackController(this);
        this.commanderBrain = world.isClientSide() ? null : new CommanderBrain(this);
    }

    @Nullable
    public CommanderBrain getCommanderBrain() {
        return this.commanderBrain;
    }

    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DEFENDING, false);
        this.entityData.define(SIEGE_STATE, 0);
        this.entityData.define(SIEGE_CHANCE, 0);
        this.entityData.define(RISK, 1);
    }

    public int getRisk() {
        return this.entityData.get(RISK);
    }

    public void setRisk(int risk) {
        this.entityData.set(RISK, risk);
    }

    public int getSiegeState() {
        return this.entityData.get(SIEGE_STATE);
    }

    public void setSiegeState(int state) {
        this.entityData.set(SIEGE_STATE, state);
    }

    public int getSiegeChance() {
        return this.entityData.get(SIEGE_CHANCE);
    }

    public void setSiegeChance(int percent) {
        this.entityData.set(SIEGE_CHANCE, percent);
    }

    public boolean isDefending() {
        return this.entityData.get(DEFENDING);
    }

    public void setDefending(boolean defending) {
        this.entityData.set(DEFENDING, defending);
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(2, new UseShield(this));
    }

    public void addAdditionalSaveData(CompoundTag nbt) {
        super.addAdditionalSaveData(nbt);
        if (this.commanderBrain != null) this.commanderBrain.save(nbt);
    }

    public void readAdditionalSaveData(CompoundTag nbt) {
        super.readAdditionalSaveData(nbt);
        if (this.commanderBrain != null) this.commanderBrain.load(nbt);
    }

    ///////////////////////////////////BRAIN/////////////////////////////////////////

    /**
     * Set by the march (CommanderMarch#escortWait): he is too far ahead of his army and stands until it closed up.
     * Not saved, the march sets it again.
     */
    public boolean waitForArmy;

    /** Waiting for his army: whoever moves him (his owner, an order), he does not walk on. */
    @Override
    public void travel(Vec3 input) {
        if (this.waitForArmy && !this.level().isClientSide() && this.getVehicle() == null) {
            this.getNavigation().stop();
            input = new Vec3(0.0D, input.y, 0.0D);
        }
        super.travel(input);
    }

    @Override
    protected boolean tickOwnBrain() {
        if (this.commanderBrain == null) return false;
        if (Math.floorMod(this.tickCount + this.getId(), CommanderBrain.INTERVAL) == 0) this.commanderBrain.tick();
        if (this.commanderBrain.isMarching()) this.tryJumpOverTerrain();
        return true;
    }

    /**
     * Every ten seconds: who can he see that the army would attack? The brain decides what to do about them.
     * Without an order he does not look - he then is a recruit like any other and only defends himself.
     */

    /**
     * The commander looks every 2 seconds: his soldiers no longer pick enemies on their own, so he must see them
     * coming before they are within reach.
     */
    @Override
    protected int getEnemyCheckInterval() {
        return this.commanderBrain != null && this.commanderBrain.looksForEnemies() ? 40 : 200;
    }

    protected void checkForPotentialEnemies() {
        if (this.commanderBrain == null || !(this.level() instanceof ServerLevel level)) return;
        if (!this.commanderBrain.looksForEnemies()) {
            this.enemyArmy = null;
            return;
        }

        // seen by him or one of his soldiers, or it just hurt one of them
        List<AbstractRecruitEntity> own = this.commanderBrain.army.units();
        Set<LivingEntity> attackers = EnemyPicture.attackersOf(own);
        // without an order only as far as a recruit looks, with one as far as a leader does
        double sight = this.commanderBrain.isIdle() ? CommanderBrain.IDLE_SIGHT : EnemyPicture.SIGHT;
        List<LivingEntity> targets = level.getEntitiesOfClass(LivingEntity.class, this.getBoundingBox().inflate(sight)).stream()
                .filter((target) -> shouldAttack(target) && !target.isUnderWater()
                        // fled a moment ago, or in a claim of another faction: left alone, see CommanderBrain#ignores
                        && !this.commanderBrain.ignores(target)
                        && (attackers.contains(target) || EnemyPicture.isSeen(this, own, target)))
                .toList();

        if (targets.isEmpty()) {
            // nobody in sight twice in a row: the enemy is gone, a running fight is over
            if (++this.emptyLooks >= 2) this.enemyArmy = null;
            return;
        }
        this.emptyLooks = 0;
        this.enemyArmy = new NPCArmy(level, targets, null);
    }

    /** On a mission: the march to the claim, to the camp or home goes on out of the world, see CommanderBrain. */
    @Override
    @Nullable
    protected BlockPos missionTravelTarget() {
        return this.commanderBrain == null ? null : this.commanderBrain.missionTravelTarget();
    }

    /** No way to the claim of his mission: the mission ends, see CommanderBrain#abortMissionUnreachable. */
    @Override
    protected void onJourneyBlocked(boolean ungenerated) {
        super.onJourneyBlocked(ungenerated);
        if (this.commanderBrain != null && this.commanderBrain.missionTravelTarget() != null) this.commanderBrain.abortMissionUnreachable();
    }

    /** Not out of the world while the army forms up, resupplies, fights or rallies. */
    @Override
    protected boolean canPatrolTravel() {
        return super.canPatrolTravel() && (this.commanderBrain == null || this.commanderBrain.canTravel());
    }

    @Override
    public void onTravelStranded() {
        if (this.commanderBrain != null && this.isOnMission() && this.hasIndex()) this.commanderBrain.onStranded();
        super.onTravelStranded();
    }

    @Override
    protected void onTravelResumed() {
        super.onTravelResumed();
        if (this.commanderBrain != null) this.commanderBrain.onTravelResumed();
    }

    @Override
    protected void onLowHealth() {
        if (this.commanderBrain != null && this.commanderBrain.onLowHealth()) return;
        super.onLowHealth();
    }

    //ATTRIBUTES
    public static AttributeSupplier.Builder setAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.3D)
                .add(ForgeMod.SWIM_SPEED.get(), 0.3D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.1D)
                .add(Attributes.ATTACK_DAMAGE, 0.5D)
                .add(Attributes.FOLLOW_RANGE, 128.0D)
                .add(ForgeMod.ENTITY_REACH.get(), 0D)
                .add(Attributes.ATTACK_SPEED);

    }


    @Nullable
    public SpawnGroupData finalizeSpawn(ServerLevelAccessor world, DifficultyInstance difficultyInstance, MobSpawnType reason, @Nullable SpawnGroupData data, @Nullable CompoundTag nbt) {
        SpawnGroupData ilivingentitydata = super.finalizeSpawn(world, difficultyInstance, reason, data, nbt);
        ((AsyncGroundPathNavigation)this.getNavigation()).setCanOpenDoors(true);

        this.initSpawn();

        return ilivingentitydata;
    }

    @Override
    public void initSpawn() {
        this.setPersistenceRequired();

        if(this.getCustomName() == null || this.getCustomName().getString().isEmpty()) this.setCustomName(Component.literal("Commander"));
    }

    @Override
    public boolean wantsToPickUp(ItemStack itemStack) {//TODO: add ranged combat
        if((itemStack.getItem() instanceof SwordItem && this.getMainHandItem().isEmpty()) ||
          (itemStack.getItem() instanceof ShieldItem) && this.getOffhandItem().isEmpty())
            return !hasSameTypeOfItem(itemStack);

        else return super.wantsToPickUp(itemStack);
    }

    public Predicate<ItemEntity> getAllowedItems(){
        return ALLOWED_ITEMS;
    }

    @Override
    public boolean canHoldItem(ItemStack itemStack){
        return !(itemStack.getItem() instanceof CrossbowItem || itemStack.getItem() instanceof BowItem); //TODO: add ranged combat
    }

    @Override
    public AbstractRecruitEntity get() {
        return this;
    }

    @Override
    public boolean isAtMission() {
        return this.state != State.IDLE && this.state != State.PAUSED && this.state != State.STOPPED;
    }
}










