package com.talhanation.recruits.entities;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.compat.smallships.SmallShipsBridge;
import com.talhanation.recruits.governor.ClaimHarbour;
import com.talhanation.recruits.governor.GovernorManager;
import com.talhanation.recruits.world.RecruitsClaim;
import com.talhanation.recruits.entities.ai.UseShield;
import com.talhanation.recruits.entities.ai.controller.PatrolLeaderAttackController;
import com.talhanation.recruits.entities.ai.controller.ship.CaptainMission;
import com.talhanation.recruits.entities.ai.controller.ship.CaptainShipController;
import com.talhanation.recruits.entities.ai.controller.ship.ShipPathfinder;
import com.talhanation.recruits.entities.ai.controller.ship.ShipProfile;
import com.talhanation.recruits.world.SeaRoute;
import com.talhanation.recruits.world.SimulatedTravelManager;
import com.talhanation.recruits.world.TravelPlan;
import com.talhanation.recruits.pathfinding.AsyncGroundPathNavigation;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.scores.Team;
import net.minecraft.world.Container;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeMod;
import com.talhanation.recruits.RecruitEvents;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Predicate;

public class CaptainEntity extends AbstractLeaderEntity implements IStrategicFire, IHasTargetPriority {
    /** everything he decides and does with a ship: helm, fight, retreat, harbour, the trail home - see CaptainShipController */
    public final CaptainShipController shipController;
    /** defend or blockade a claim from the water - see CaptainMission */
    public final CaptainMission mission;
    private static final EntityDataAccessor<Optional<BlockPos>> SAIL_POS = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);
    private static final EntityDataAccessor<Optional<BlockPos>> STRATEGIC_FIRE_POS = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);
    private static final EntityDataAccessor<Boolean> SHOULD_STRATEGIC_FIRE = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Optional<BlockPos>> HARBOUR_POS = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);
    private static final EntityDataAccessor<Integer> TARGET_PRIORITY = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.INT);
    /** his home harbour is a claim of his faction - HARBOUR_POS is the spot on the water that belongs to it, see ClaimHarbour */
    private static final EntityDataAccessor<Optional<UUID>> HOME_CLAIM = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    /** his mission at a claim, for the screen - see CaptainMission: type, claim, risk, hand over his soldiers */
    private static final EntityDataAccessor<Integer> MISSION_TYPE = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Optional<UUID>> MISSION_CLAIM = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Integer> MISSION_RISK = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> MISSION_HANDOVER = SynchedEntityData.defineId(CaptainEntity.class, EntityDataSerializers.BOOLEAN);
    /** ticks between the checks of the home harbour: still ours, the spot still right */
    private static final int HOME_CHECK_INTERVAL = 100;
    /** ticks between two searches of the water around a claim - they look at many columns */
    private static final int HARBOUR_SCAN_INTERVAL = 600;
    /** without a home harbour the nearest claims of his faction are tried, this many at once */
    private static final int AUTO_CANDIDATES = 4;
    /** ticks between two looks into the hold for arrows of the archers aboard */
    private static final int ARROW_INTERVAL = 40;
    /** the harbour spot is a harbour post of the governor: without the post it is looked for anew */
    private boolean harbourFromPost;
    /** K12: his ship went down - once he is off it, he goes home to the claim */
    private boolean shipLost;
    /** K12: where he marches with his soldiers after the loss - on foot, out of the world too (simulated travel) */
    @Nullable private BlockPos marchHome;
    /** blocks from the march target that count as home */
    private static final double MARCH_HOME_REACH = 16.0D;
    /** the rules of the sea route planner: raised when they change, so the routes found before are looked for again */
    private static final int SEA_RULES = 2;
    /** the signature of the way of a journey by ship - not one of the patrol route, see giveJourneyItsWay */
    private static final long JOURNEY_SEA = 0x4A4F55524E4559L;
    private int nextHarbourScan;

    /** Ships with a captain at the helm, for their hits (RecruitEvents#onVanillaGameEvent). Server thread only. */
    private static final Map<Entity, CaptainEntity> HELMS = new WeakHashMap<>();
    @Nullable private Entity helmOf;
    /** one hit, one reaction: a hull hit by a ball is booked twice (ENTITY_DAMAGE and PROJECTILE_LAND) */
    private int shipHitTick = Integer.MIN_VALUE;
    @Nullable private Entity shipHitBy;
    /** the way over water along his patrol route, see currentSeaRoute */
    @Nullable private SeaRoute seaRoute;
    /** the signature a sea route is being looked for */
    private long seaRequested;
    private boolean seaRequestedOnce;

    private final Predicate<ItemEntity> ALLOWED_ITEMS = (item) ->
            (!item.hasPickUpDelay() && item.isAlive() && getInventory().canAddItem(item.getItem()) && this.wantsToPickUp(item.getItem()));
    public CaptainEntity(EntityType<? extends AbstractLeaderEntity> entityType, Level world) {
        super(entityType, world);
        // at the helm the fight belongs to the ship controller alone - ashore he leads his troops like any patrol leader
        this.attackController = new PatrolLeaderAttackController(this) {
            @Override
            public void tick() {
                if (!CaptainEntity.this.isSteeringShip()) super.tick();
            }

            @Override
            public boolean isTargetInRange() {
                return false;
            }
        };
        this.shipController = new CaptainShipController(this);
        this.mission = new CaptainMission(this);
    }
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(SAIL_POS, Optional.empty());
        this.entityData.define(STRATEGIC_FIRE_POS, Optional.empty());
        this.entityData.define(SHOULD_STRATEGIC_FIRE, false);
        this.entityData.define(HARBOUR_POS, Optional.empty());
        this.entityData.define(TARGET_PRIORITY, TargetPriority.AUTO.getIndex());
        this.entityData.define(HOME_CLAIM, Optional.empty());
        this.entityData.define(MISSION_TYPE, 0);
        this.entityData.define(MISSION_CLAIM, Optional.empty());
        this.entityData.define(MISSION_RISK, 1);
        this.entityData.define(MISSION_HANDOVER, false);
    }
    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(2, new UseShield(this));
    }

    @Override
    public double getDistanceToReachWaypoint() {
        // at the helm: by the ship's length, and through a waypoint once past it or once another ship lies on it
        return this.shipController.isActive() ? this.shipController.waypointReach() : 150D;
    }

    @Override
    public void tick() {
        super.tick();
        // removed: ship and crew were just taken out of the world for the simulated part of the patrol
        if(this.level().isClientSide() || this.isRemoved()) return;

        this.shipController.tick();
        this.updateHelm(this.isSteeringShip() ? this.getVehicle() : null);
        int phase = this.tickCount + this.getId();
        if (phase % HOME_CHECK_INTERVAL == 0) this.checkHomeHarbour();
        if (phase % ARROW_INTERVAL == 0) this.shareArrowsFromHold();
        if (this.shipController.takeSunk()) this.shipLost = true;
        if (this.shipLost && phase % 20 == 0) this.goHomeAfterLoss();
        if (phase % 20 == 0) this.mission.tick();
        if (phase % 20 == 1) this.giveJourneyItsWay(); // after syncTravelPlan
        if (this.marchHome != null && phase % 20 == 0 && this.distanceToSqr(Vec3.atBottomCenterOf(this.marchHome)) <= MARCH_HOME_REACH * MARCH_HOME_REACH) {
            this.marchHome = null; // home: the simulated journey ends, see missionTravelTarget
        }
    }

    @Override
    public void remove(RemovalReason reason) {
        this.updateHelm(null);
        super.remove(reason);
    }

    private void updateHelm(@Nullable Entity ship) {
        if (ship == this.helmOf) return;
        if (this.helmOf != null && HELMS.get(this.helmOf) == this) HELMS.remove(this.helmOf);
        this.helmOf = ship;
        if (ship != null) HELMS.put(ship, this);
    }

    /**
     * A game event that may be a hit on a captained ship - see RecruitEvents#onVanillaGameEvent.
     *
     * @param projectileLand false: ENTITY_DAMAGE, posted at the ship's own position by Ship#hurt.
     *                       true: PROJECTILE_LAND, posted where it struck - a hit if that is on the ship (hull, deck or rigging).
     */
    public static void onShipGameEvent(Level level, Vec3 pos, @Nullable Entity cause, boolean projectileLand) {
        if (HELMS.isEmpty()) return;
        List<CaptainEntity> hit = null;
        for (Iterator<Map.Entry<Entity, CaptainEntity>> it = HELMS.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Entity, CaptainEntity> entry = it.next();
            Entity ship = entry.getKey();
            // the captain holds his ship, so the weak key alone never lets go - unloaded or gone: out
            if (ship.isRemoved() || entry.getValue().isRemoved() || entry.getValue().helmOf != ship) {
                it.remove();
                continue;
            }
            if (ship.level() != level) continue;
            boolean onShip = projectileLand ? isOnShip(ship, pos) : ship.position().distanceToSqr(pos) < 1.0E-6D;
            if (!onShip) continue;
            if (hit == null) hit = new ArrayList<>(1);
            hit.add(entry.getValue());
        }
        if (hit == null) return;

        Entity attacker = projectileLand ? (cause instanceof Projectile projectile ? projectile.getOwner() : null) : cause;
        if (projectileLand && attacker == null) return; // a stray arrow from nobody
        for (CaptainEntity captain : hit) captain.onShipHit(attacker);
    }

    /** @return true if the point is on the ship: over one of its hull boxes, from the keel up - masts stand inside the hull footprint. */
    private static boolean isOnShip(Entity ship, Vec3 pos) {
        // cheap first: every arrow landing anywhere comes through here
        double dx = pos.x - ship.getX(), dz = pos.z - ship.getZ();
        if (dx * dx + dz * dz > 32.0D * 32.0D) return false;
        for (AABB box : SmallShipsBridge.getHullBoxes(ship)) {
            AABB grown = box.inflate(1.0D);
            if (pos.x >= grown.minX && pos.x <= grown.maxX && pos.z >= grown.minZ && pos.z <= grown.maxZ && pos.y >= grown.minY) return true;
        }
        return false;
    }

    /**
     * His ship was hit: he reacts exactly as if he had been hit himself - the attacker becomes the one that hurt him
     * (the ship controller reads that: under fire, fleeing away from him, the hurt-by target goal), his team turns on
     * the attacker (RecruitEvents#onLivingHurt), and his own reaction (AbstractRecruitEntity#reactToHit). Only the
     * damage stays with the ship. Fire from his own side is ignored, as it is for a hit on him.
     */
    public void onShipHit(@Nullable Entity attacker) {
        if (attacker == this || (attacker != null && attacker.getVehicle() == this.getVehicle())) return;
        if (this.shipHitTick == this.tickCount && this.shipHitBy == attacker) return;
        this.shipHitTick = this.tickCount;
        this.shipHitBy = attacker;

        if (attacker instanceof LivingEntity living) {
            if (!RecruitEvents.canAttack(living, this)) return;
            this.setLastHurtByMob(living);
            if (living instanceof Player player) this.setLastHurtByPlayer(player);
            RecruitEvents.alertTeam(this, living);
        }
        this.reactToHit(attacker);
    }

    /** @return true while this captain stands at the helm of a ship he can sail */
    public boolean isSteeringShip() {
        return this.shipController.isActive();
    }

    /** Not out of the world while he runs for the harbour or lies in it - that is the ship controller's business. */
    @Override
    protected boolean canPatrolTravel() {
        return super.canPatrolTravel() && !this.shipController.isHarbourRunning() && !this.shipController.isRetreating();
    }

    @Override
    protected boolean travelsOnWater() {
        return this.isSteeringShip();
    }

    ///////////////////////////////////SEA ROUTE/////////////////////////////////////////
    // The way over water along the patrol route, found once in the background when the route is given to him (or
    // changed, or he takes another ship): see SeaRoutePlanner. Out of the world his ship sails along it instead of
    // the straight line. In the world the ship controller finds its way as before.

    /** What the sea route was found for: the way points, round in a circle or not, the kind of ship. */
    private long seaSignature() {
        Entity ship = this.getVehicle();
        // SEA_RULES: a route found by older rules of the planner is looked for again
        long hash = 31L * (31L * WAYPOINTS.hashCode() + (this.getCycle() ? 1 : 0)) + SEA_RULES;
        return 31L * hash + (ship == null ? 0 : EntityType.getKey(ship.getType()).hashCode());
    }

    @Override
    @Nullable
    protected SeaRoute currentSeaRoute() {
        long signature = this.seaSignature();
        if (this.seaRoute != null && this.seaRoute.signature == signature) return this.seaRoute;
        if (this.seaRequested == signature && this.seaRequestedOnce) return null; // being looked for
        Entity ship = this.getVehicle();
        ShipProfile profile = this.shipController.getProfile();
        SimulatedTravelManager manager = SimulatedTravelManager.get();
        if (ship == null || profile == null || manager == null || WAYPOINTS.size() < 2) return null;
        this.seaRequested = signature;
        this.seaRequestedOnce = true;
        int surface = ShipPathfinder.surfaceY(this.level(), ship.getX(), ship.getY(), ship.getZ()) + 1;
        manager.planSeaRoute(this, WAYPOINTS, this.getCycle(), signature, profile.requiredDepth, profile.tightRadius(), surface);
        return null;
    }

    @Override
    public void onSeaRoute(SeaRoute route) {
        if (route.signature != this.seaSignature()) return; // the route was changed meanwhile
        this.seaRoute = route;
        this.reportBlockedLegs(route, "chat.recruits.text.captain_no_sea_route", "%s: No way over water leads to way point %s.");
    }

    /** Back in the world: a sea route that was found while he was away came with the travel plan. */
    @Override
    protected void onTravelResumed() {
        this.shipController.onTravelResumed();
        TravelPlan plan = this.getTravelPlan();
        if (plan != null && plan.route && plan.sea != null) this.seaRoute = plan.sea; // a journey's way is not the route's
        super.onTravelResumed();
    }

    @Override
    protected boolean leadsOwnFight() {
        return this.isSteeringShip() || this.shipController.isHarbourRunning() || this.shipController.isRetreating();
    }

    @Override
    protected void checkForPotentialEnemies() {
        // at the helm the ship controller searches for contacts itself
        if (this.isSteeringShip()) return;
        super.checkForPotentialEnemies();
    }

    public void addAdditionalSaveData(CompoundTag nbt) {
        super.addAdditionalSaveData(nbt);
        if(this.getSailPos() != null){
            nbt.putInt("SailPosX", this.getSailPos().getX());
            nbt.putInt("SailPosY", this.getSailPos().getY());
            nbt.putInt("SailPosZ", this.getSailPos().getZ());
        }

        if(this.StrategicFirePos() != null){

            nbt.putInt("StrategicFirePosX", this.StrategicFirePos().getX());
            nbt.putInt("StrategicFirePosY", this.StrategicFirePos().getY());
            nbt.putInt("StrategicFirePosZ", this.StrategicFirePos().getZ());
            nbt.putBoolean("ShouldStrategicFire", this.getShouldStrategicFire());
        }

        BlockPos harbour = this.getHarbourPos();
        if(harbour != null){
            nbt.putInt("HarbourPosX", harbour.getX());
            nbt.putInt("HarbourPosY", harbour.getY());
            nbt.putInt("HarbourPosZ", harbour.getZ());
            this.shipController.save(nbt);
        }
        nbt.putInt("TargetPriority", this.getTargetPriority());
        UUID homeClaim = this.getHomeClaimId();
        if (homeClaim != null) nbt.putUUID("HomeClaim", homeClaim);
        if (this.marchHome != null) nbt.putLong("MarchHome", this.marchHome.asLong());
        this.mission.save(nbt);
        if (this.seaRoute != null) nbt.put("SeaRoute", this.seaRoute.save());
    }

    public void readAdditionalSaveData(CompoundTag nbt) {
        super.readAdditionalSaveData(nbt);
        if (nbt.contains("SeaRoute", 10)) this.seaRoute = SeaRoute.load(nbt.getCompound("SeaRoute"));
        if (nbt.contains("SailPosX") && nbt.contains("SailPosY") && nbt.contains("SailPosZ")) {
            this.setSailPos(new BlockPos (
                    nbt.getInt("SailPosX"),
                    nbt.getInt("SailPosY"),
                    nbt.getInt("SailPosZ")));
        }

        if (nbt.contains("StrategicFirePosX") && nbt.contains("StrategicFirePosY") && nbt.contains("StrategicFirePosZ")) {
            this.setStrategicFirePos(new BlockPos (
                    nbt.getInt("StrategicFirePosX"),
                    nbt.getInt("StrategicFirePosY"),
                    nbt.getInt("StrategicFirePosZ")));
            this.setShouldStrategicFire(nbt.getBoolean("ShouldStrategicFire"));
        }

        if (nbt.contains("HarbourPosX") && nbt.contains("HarbourPosY") && nbt.contains("HarbourPosZ")) {
            BlockPos harbour = new BlockPos(
                    nbt.getInt("HarbourPosX"),
                    nbt.getInt("HarbourPosY"),
                    nbt.getInt("HarbourPosZ"));
            this.entityData.set(HARBOUR_POS, Optional.of(harbour));
            // after super: loading the follow state would have cancelled a way home again
            this.shipController.load(nbt, harbour);
        }
        if (nbt.contains("TargetPriority")) this.setTargetPriority(TargetPriority.fromIndex(nbt.getInt("TargetPriority")));
        if (nbt.hasUUID("HomeClaim")) this.entityData.set(HOME_CLAIM, Optional.of(nbt.getUUID("HomeClaim")));
        if (nbt.contains("MarchHome")) this.marchHome = BlockPos.of(nbt.getLong("MarchHome"));
        this.mission.load(nbt);
    }

    //ATTRIBUTES
    public static AttributeSupplier.Builder setAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.3D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.1D)
                .add(Attributes.ATTACK_DAMAGE, 0.5D)
                .add(Attributes.FOLLOW_RANGE, 128.0D)
                .add(ForgeMod.ENTITY_REACH.get(), 0D)
                .add(Attributes.ATTACK_SPEED);
    }


    @Nullable
    public SpawnGroupData finalizeSpawn(ServerLevelAccessor world, DifficultyInstance difficultyInstance, MobSpawnType reason, @Nullable SpawnGroupData data, @Nullable CompoundTag nbt) {
        SpawnGroupData ilivingentitydata = super.finalizeSpawn(world, difficultyInstance, reason, data, nbt);
        ((AsyncGroundPathNavigation) this.getNavigation()).setCanOpenDoors(true);

        this.initSpawn();

        return ilivingentitydata;
    }

    @Override
    public void initSpawn() {
        this.setPersistenceRequired();

        if(this.getCustomName() == null || this.getCustomName().getString().isEmpty()) this.setCustomName(Component.literal("Captain"));
    }

    @Override
    public void stopRiding() {
        // keys released while he still holds the helm
        shipController.release();
        super.stopRiding();
    }

    @Override
    public boolean wantsToPickUp(ItemStack itemStack) {//TODO: add ranged combat
        if(itemStack.getDescriptionId().contains("smallships")) return true;

        if((itemStack.getItem() instanceof SwordItem && this.getMatchingItem(item -> item.getItem() instanceof SwordItem) == null) ||
                (itemStack.getItem() instanceof BowItem && this.getMatchingItem(item -> item.getItem() instanceof BowItem) == null) ||
                (itemStack.getItem() instanceof ShieldItem) && this.getMatchingItem(item -> item.getItem() instanceof ShieldItem) == null)
            return true;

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

    public BlockPos getSailPos() {
        return this.entityData.get(SAIL_POS).orElse(null);
    }

    public float getPrecisionMin(){
        return SmallShipsBridge.isShip(this.getVehicle()) ? 100 : 50;
    }

    public float getPrecisionMax(){
        return SmallShipsBridge.isShip(this.getVehicle()) ? 200 : 150;
    }

    public void setSailPos(BlockPos pos) {
        if(pos == null) this.setSailPos(Optional.empty());
        else this.setSailPos(Optional.of(pos));
    }

    public void setSailPos(Optional<BlockPos>  pos) {
        this.entityData.set(SAIL_POS, pos);
    }

    @Nullable
    public BlockPos getHarbourPos() {
        return this.entityData.get(HARBOUR_POS).orElse(null);
    }

    /** Sets the home harbour, or none - the way home is recorded anew from there. */
    public void setHarbourPos(@Nullable BlockPos pos) {
        this.entityData.set(HARBOUR_POS, Optional.ofNullable(pos));
        this.shipController.resetTrail(pos);
    }

    ///////////////////////////////////HOME HARBOUR/////////////////////////////////////////
    // His home harbour is a claim of his faction: the harbour routine takes the ship there, the upkeep of the claim
    // feeds the crew and pays for the repair at its dockyard. The spot on the water is a harbour post of its
    // governor, or the best one found (ClaimHarbour), always in the claim. A claim that is no longer ours is no home
    // harbour any more; without one he takes the nearest claim of his faction with water in it. None: no home harbour.

    ///////////////////////////////////MISSION/////////////////////////////////////////

    /** Set by CaptainMission: what the screen shows. */
    public void syncMission(int type, @Nullable UUID claim, int risk, boolean handOver) {
        this.entityData.set(MISSION_TYPE, type);
        this.entityData.set(MISSION_CLAIM, Optional.ofNullable(claim));
        this.entityData.set(MISSION_RISK, risk);
        this.entityData.set(MISSION_HANDOVER, handOver);
    }

    /** 0 none, 1 defend, 2 siege - see CaptainMission.Type. Also on the client. */
    public int getMissionType() {
        return this.entityData.get(MISSION_TYPE);
    }

    @Nullable
    public UUID getMissionClaimId() {
        return this.entityData.get(MISSION_CLAIM).orElse(null);
    }

    public int getMissionRisk() {
        return this.entityData.get(MISSION_RISK);
    }

    /** Shown at once on the client; the server sets it as well. */
    public void setMissionRiskClient(int risk) {
        this.entityData.set(MISSION_RISK, risk);
    }

    public boolean getMissionHandOver() {
        return this.entityData.get(MISSION_HANDOVER);
    }

    public void setMissionHandOverClient(boolean handOver) {
        this.entityData.set(MISSION_HANDOVER, handOver);
    }

    /** The claim that is his home harbour, null if none. Also on the client, for the screen. */
    @Nullable
    public UUID getHomeClaimId() {
        return this.entityData.get(HOME_CLAIM).orElse(null);
    }

    @Nullable
    private RecruitsClaim homeClaim() {
        UUID id = this.getHomeClaimId();
        if (id == null || ClaimEvents.recruitsClaimManager == null) return null;
        return ClaimEvents.recruitsClaimManager.getClaim(id);
    }

    /** A claim of his own faction - only that can be his home harbour. */
    private boolean isOwnClaim(@Nullable RecruitsClaim claim) {
        Team team = this.getTeam();
        return claim != null && !claim.isRemoved && claim.getOwnerFaction() != null && team != null
                && team.getName().equals(claim.getOwnerFactionStringID());
    }

    /** On the way to the harbour, in it, or retreating there: the harbour is not moved under her. */
    private boolean harbourBusy() {
        return this.shipController.isHarbourRunning() || this.shipController.isHomeward() || this.shipController.isRetreating();
    }

    /** The player chose a claim as his home harbour (captain screen). */
    public void chooseHomeClaim(UUID id, @Nullable Player player) {
        if (!(this.level() instanceof ServerLevel level) || ClaimEvents.recruitsClaimManager == null) return;
        RecruitsClaim claim = ClaimEvents.recruitsClaimManager.getClaim(id);
        if (!this.isOwnClaim(claim)) {
            this.tellHarbour(player, "chat.recruits.text.captain_home_not_own",
                    "%s: Only a claim of our own faction can be our home harbour.", this.getName().getString());
            return;
        }
        BlockPos post = ClaimHarbour.postSpot(level, claim, null);
        BlockPos spot = post != null ? post : ClaimHarbour.scan(level, claim);
        if (spot == null && ClaimHarbour.isLoaded(level, claim)) {
            this.tellHarbour(player, "chat.recruits.text.captain_home_no_water",
                    "%s: %s has no water a ship can lie in, it cannot be our home harbour.",
                    this.getName().getString(), claim.getName());
            return;
        }
        this.harbourFromPost = post != null;
        this.nextHarbourScan = 0;
        this.setHomeClaim(claim, spot);
        if (spot != null) {
            this.tellHarbour(player, "chat.recruits.text.captain_home_set", "%s: %s is our home harbour now.",
                    this.getName().getString(), claim.getName());
        } else {
            this.tellHarbour(player, "chat.recruits.text.captain_home_pending",
                    "%s: %s is our home harbour now. The spot on the water is chosen once the claim is loaded.",
                    this.getName().getString(), claim.getName());
        }
    }

    /** The claim and the spot of his home harbour; the upkeep of the claim becomes his. */
    private void setHomeClaim(@Nullable RecruitsClaim claim, @Nullable BlockPos spot) {
        this.entityData.set(HOME_CLAIM, Optional.ofNullable(claim == null ? null : claim.getUUID()));
        this.placeHarbour(claim, spot);
    }

    /** A new spot for the harbour - the way home is recorded anew from it - and the upkeep of the claim near it. */
    private void placeHarbour(@Nullable RecruitsClaim claim, @Nullable BlockPos spot) {
        if (Objects.equals(spot, this.getHarbourPos())) return;
        this.setHarbourPos(spot);
        if (claim != null && spot != null && this.level() instanceof ServerLevel level) {
            ClaimHarbour.applyUpkeep(level, this, claim, spot);
        }
    }

    /** Every few seconds: the claim still ours, the spot still right; without a home harbour he looks for one. */
    private void checkHomeHarbour() {
        if (!(this.level() instanceof ServerLevel level) || ClaimEvents.recruitsClaimManager == null) return;
        if (this.harbourBusy()) return;
        UUID id = this.getHomeClaimId();
        RecruitsClaim claim = this.homeClaim();
        if (id != null && !this.isOwnClaim(claim)) {
            this.setHomeClaim(null, null);
            this.tellHarbour(null, "chat.recruits.text.captain_home_lost",
                    "%s: %s no longer belongs to our faction, it is not our home harbour any more.",
                    this.getName().getString(), claim != null ? claim.getName() : "?");
            this.nextHarbourScan = 0;
            claim = null;
        }
        if (claim == null) {
            if (this.tickCount < this.nextHarbourScan) return;
            this.nextHarbourScan = this.tickCount + HARBOUR_SCAN_INTERVAL;
            this.autoAssignHomeClaim(level);
            return;
        }

        BlockPos current = this.getHarbourPos();
        BlockPos post = ClaimHarbour.postSpot(level, claim, current);
        if (post != null) {
            // a harbour post of the governor comes first
            this.harbourFromPost = true;
            this.placeHarbour(claim, post);
            return;
        }
        boolean valid = current != null && !this.harbourFromPost && GovernorManager.isInClaim(claim, current)
                && (!level.hasChunkAt(current) || ClaimHarbour.surfaceWater(level, current.getX(), current.getZ()) != null);
        if (valid || this.tickCount < this.nextHarbourScan) return;
        this.nextHarbourScan = this.tickCount + HARBOUR_SCAN_INTERVAL;
        BlockPos spot = ClaimHarbour.scan(level, claim);
        if (spot != null) {
            this.harbourFromPost = false;
            this.placeHarbour(claim, spot);
        } else if (ClaimHarbour.isLoaded(level, claim)) {
            this.setHomeClaim(null, null);
            this.tellHarbour(null, "chat.recruits.text.captain_home_no_water",
                    "%s: %s has no water a ship can lie in, it cannot be our home harbour.",
                    this.getName().getString(), claim.getName());
        }
        // not loaded: looked for again later
    }

    /**
     * Without a home harbour: the nearest claim of his faction with water in it - a harbour post of its
     * governor or the best spot found. None: no home harbour.
     */
    private void autoAssignHomeClaim(ServerLevel level) {
        Vec3 from = this.position();
        List<RecruitsClaim> own = new ArrayList<>();
        if (this.getTeam() != null) {
            for (RecruitsClaim claim : ClaimEvents.recruitsClaimManager.getAllClaims()) {
                if (this.isOwnClaim(claim)) own.add(claim);
            }
        }
        own.sort(Comparator.comparingDouble(claim -> claimDistanceSqr(claim, from)));
        for (int i = 0; i < Math.min(AUTO_CANDIDATES, own.size()); i++) {
            RecruitsClaim claim = own.get(i);
            BlockPos post = ClaimHarbour.postSpot(level, claim, null);
            BlockPos spot = post != null ? post : ClaimHarbour.scan(level, claim);
            if (spot == null) continue;
            this.harbourFromPost = post != null;
            this.setHomeClaim(claim, spot);
            this.tellHarbour(null, "chat.recruits.text.captain_home_auto", "%s: %s is our home harbour now, it is the nearest claim of our faction with water.",
                    this.getName().getString(), claim.getName());
            return;
        }
    }

    private static double claimDistanceSqr(RecruitsClaim claim, Vec3 from) {
        ChunkPos center = claim.getCenter();
        if (center == null && !claim.getClaimedChunks().isEmpty()) center = claim.getClaimedChunks().get(0);
        if (center == null) return Double.MAX_VALUE;
        double dx = center.getMiddleBlockX() - from.x;
        double dz = center.getMiddleBlockZ() - from.z;
        return dx * dx + dz * dz;
    }

    /** To the player who gave the order, else to his owner. */
    private void tellHarbour(@Nullable Player player, String key, String fallback, Object... args) {
        Player to = player != null ? player : this.getOwner();
        if (to != null) to.sendSystemMessage(Component.translatableWithFallback(key, fallback, args));
    }

    /** After the harbour routine: what could not be done, and why. */
    private void reportHarbourShortage() {
        Entity ship = this.getVehicle();
        if (!SmallShipsBridge.isShip(ship) || !(this.level() instanceof ServerLevel level)) return;
        CompoundTag condition = SmallShipsBridge.getCondition(ship);
        String name = this.getName().getString();
        if (condition.getFloat("Damage") > condition.getFloat("HandRepairFloor") + 0.5F) {
            RecruitsClaim claim = this.homeClaim();
            BlockPos harbour = this.getHarbourPos();
            if (claim == null || harbour == null) {
                this.tellHarbour(null, "chat.recruits.text.captain_repair_no_home",
                        "%s: The hull needs a dockyard, but we have no home harbour.", name);
            } else if (ClaimHarbour.dockyardNear(level, harbour) == null) {
                this.tellHarbour(null, "chat.recruits.text.captain_repair_no_dockyard",
                        "%s: The hull needs a dockyard, there is none at our harbour in %s.", name, claim.getName());
            } else {
                this.tellHarbour(null, "chat.recruits.text.captain_repair_no_material",
                        "%s: The dockyard could not mend the hull, planks or iron are missing in the upkeep.", name);
            }
        } else if (condition.getInt("SailCondition") > 0) {
            this.tellHarbour(null, "chat.recruits.text.captain_repair_no_canvas",
                    "%s: Wool or string for the sails is missing in the upkeep.", name);
        }
        ShipProfile profile = this.shipController.getProfile();
        if (profile != null && profile.guns() > 0 && condition.getInt("CannonBalls") < 32) {
            this.tellHarbour(null, "chat.recruits.text.captain_no_cannon_balls",
                    "%s: There are not enough cannon balls in the upkeep.", name);
        }
    }

    /**
     * K12: his ship is lost - once he is off the wreck, he and his soldiers march to the upkeep of his home claim
     * and stay there. Without a home harbour they stay where they are.
     */
    private void goHomeAfterLoss() {
        Entity vehicle = this.getVehicle();
        if (SmallShipsBridge.isShip(vehicle) && !SmallShipsBridge.getCondition(vehicle).getBoolean("Sunken")) return; // still going down
        if (vehicle != null) this.stopRiding();
        this.shipLost = false;
        String name = this.getName().getString();
        RecruitsClaim claim = this.homeClaim();
        BlockPos harbour = this.getHarbourPos();
        if (claim == null || harbour == null || !(this.level() instanceof ServerLevel level)) {
            this.tellHarbour(null, "chat.recruits.text.captain_lost_no_home", "%s: Our ship is lost, and we have no home harbour to go back to.", name);
            return;
        }
        ClaimHarbour.applyUpkeep(level, this, claim, harbour);
        if (this.getUpkeepPos() == null && this.getUpkeepUUID() == null) {
            this.tellHarbour(null, "chat.recruits.text.captain_lost_no_upkeep", "%s: Our ship is lost. %s has no upkeep we could go to.", name, claim.getName());
            return;
        }
        State state = this.getLeaderState();
        if (state != State.IDLE && state != State.STOPPED) this.setPatrolState(State.IDLE);
        // the march home: in sight the upkeep goal walks, out of sight the simulated journey carries them
        this.marchHome = this.marchTarget(level, claim);
        this.handleResupply();
        this.tellHarbour(null, "chat.recruits.text.captain_lost_home", "%s: Our ship is lost - we march back to %s.", name, claim.getName());
    }

    /** Where the march home ends: the upkeep chest, the storage of Workers, else the middle of the claim. */
    private BlockPos marchTarget(ServerLevel level, RecruitsClaim claim) {
        if (this.getUpkeepPos() != null) return this.getUpkeepPos();
        UUID store = this.getUpkeepUUID();
        Entity entity = store == null ? null : level.getEntity(store);
        if (entity != null) return entity.blockPosition();
        ChunkPos center = claim.getCenter() != null ? claim.getCenter() : claim.getClaimedChunks().get(0);
        int x = center.getMiddleBlockX(), z = center.getMiddleBlockZ();
        return new BlockPos(x, level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
    }

    /**
     * Journeys that go on out of the world like a commander's mission: the march home after the loss of the ship
     * (K12), "To Harbour" (and a retreat home), the way to the claim of a mission. By ship along a way over water,
     * see giveJourneyItsWay.
     */
    @Override
    @Nullable
    protected BlockPos missionTravelTarget() {
        if (this.marchHome != null) return this.marchHome;
        if (!this.isSteeringShip()) return null;
        if (this.shipController.isHomeward()) return this.getHarbourPos();
        return this.mission.travelTarget();
    }

    /** A journey by ship goes along its way over water out of the world - the trail home, the way to the claim. */
    private void giveJourneyItsWay() {
        TravelPlan plan = this.getTravelPlan();
        if (plan == null || plan.route || !plan.water || plan.points.size() != 1 || !this.isSteeringShip()) return;
        int[] way = this.shipController.isHomeward() ? this.shipController.wayHome(this.getX(), this.getZ())
                : this.mission.wayLeft(this.getX(), this.getZ());
        if (way == null || way.length < 4) return;
        plan.sea = new SeaRoute(JOURNEY_SEA, new int[][]{way}, new boolean[]{false}, new boolean[]{false});
    }

    /** No way over land leads home: they stay where they are. */
    @Override
    protected void onJourneyBlocked(boolean ungenerated) {
        super.onJourneyBlocked(ungenerated);
        this.marchHome = null;
    }

    /** The archers aboard take arrows from the hold when theirs run low. */
    private void shareArrowsFromHold() {
        Entity ship = this.getVehicle();
        if (!this.isSteeringShip() || !(ship instanceof Container hold) || this.army == null) return;
        double reachSqr = Math.pow(ship.getBbWidth() + 4.0D, 2);
        for (AbstractRecruitEntity recruit : this.army.getAllRecruitUnits()) {
            if (!(recruit instanceof IRangedRecruit) || !recruit.isAlive() || !recruit.canTakeArrows()) continue;
            if (recruit.getVehicle() != ship && recruit.distanceToSqr(ship) > reachSqr) continue;
            for (int i = 0; i < hold.getContainerSize() && recruit.canTakeArrows(); i++) {
                ItemStack stack = hold.getItem(i);
                if (stack.isEmpty() || !stack.is(ItemTags.ARROWS)) continue;
                ItemStack rest = recruit.getInventory().addItem(stack.copy());
                int moved = stack.getCount() - rest.getCount();
                if (moved <= 0) break;
                stack.shrink(moved);
                hold.setChanged();
            }
        }
    }

    @Override
    public int getTargetPriority() {
        return this.entityData.get(TARGET_PRIORITY);
    }

    @Override
    public void setTargetPriority(TargetPriority priority) {
        this.entityData.set(TARGET_PRIORITY, priority.getIndex());
    }

    @Override
    public void setFollowState(int state){
        // any movement order ends a return to the harbour - null while the Mob constructor runs
        if (this.shipController != null) this.shipController.cancelHomeward();
        this.marchHome = null; // and the march home after a lost ship
        // a movement order ends a mission - not the mission's own, nor one the ship controller gives itself
        if (this.mission != null && this.mission.isActive() && !this.mission.isInternal() && !this.shipController.isInternalOrder()) {
            this.mission.stop();
        }
        super.setFollowState(state);

        this.calculateSailPos(state);
    }
    @Override
    protected void moveToCurrentWaypoint() {
        if(this.getVehicle() != null && this.getVehicle() instanceof Boat){
            // the water surface at the waypoint - the ship controller plans the way there
            int surfaceY = getCommandSenderWorld().getHeight(
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                    this.currentWaypoint.getX(), this.currentWaypoint.getZ()) - 1;
            int y = Math.max(surfaceY, getCommandSenderWorld().getMinBuildHeight());
            this.setSailPos(new BlockPos(this.currentWaypoint.getX(), y, this.currentWaypoint.getZ()));
        }
        else super.moveToCurrentWaypoint();
    }

    //0 = wander
    //1 = follow
    //2 = hold position
    //3 = back to position
    //4 = hold my position
    //5 = Protect
    public void calculateSailPos(int state) {

        switch (state){
            case 0 -> {// WANDER
                if(this.getMovePos() != null){
                    BlockPos pos = this.getMovePos();
                    setSailPos(pos);
                }
            }

            case 2,3,4 -> {
                if(this.getHoldPos() != null){
                    Vec3 pos = this.getHoldPos();
                    setSailPos(new BlockPos((int) pos.x, (int) pos.y, (int) pos.z));
                }
            }

            case 5 -> {// PROTECT
                LivingEntity protect = this.getProtectingMob();
                if(protect != null){
                    BlockPos pos = protect.getOnPos();
                    setSailPos(pos);
                }
            }
        }
    }
    @Override
    public boolean canAttackWhilePatrolling() {
        if (this.isSteeringShip()) {
            return this.shipController.canFight() || (this.army != null && !this.army.getRanged().isEmpty());
        }
        return enemyArmySpotted() || this.getTarget() != null && this.getTarget().isAlive();
    }

    /**
     * On a ship the harbour routine does the upkeep: to the harbour, ashore to
     * the upkeep chest, repair, cannon balls into the hold, aboard again.
     * Ashore without a ship he is a patrol leader like any other.
     */
    @Override
    public void handleUpkeepState() {
        if (this.shipController.takeHarbourDone()) {
            this.reportHarbourShortage();
            this.waitForRecruitsUpkeepTime = this.getAgainResupplyTime();
            this.setPatrolState(State.PATROLLING);
            return;
        }
        if (this.shipController.isHarbourRunning()) return;
        if (SmallShipsBridge.isShip(this.getVehicle())) {
            this.shipController.startHarbour();
            return;
        }
        super.handleUpkeepState();
    }

    @Override
    public void handleResupply() {
        // on a ship the harbour routine sends everybody ashore once she lies still
        if (SmallShipsBridge.isShip(this.getVehicle())) return;
        super.handleResupply();
    }

    @Override
    public boolean getOtherUpkeepInterruption(){
        Entity ship = this.getVehicle();
        if (SmallShipsBridge.isShip(ship)) {
            CompoundTag condition = SmallShipsBridge.getCondition(ship);
            // below what hand repair can mend, torn canvas, or few balls left
            if (condition.getFloat("Damage") > condition.getFloat("HandRepairFloor") + 0.5F) return true;
            if (condition.getInt("SailCondition") > 0) return true;
            ShipProfile profile = this.shipController.getProfile();
            if (profile != null && profile.guns() > 0 && condition.getInt("CannonBalls") < 32) return true;
        }
        return super.getOtherUpkeepInterruption();
    }

    public int getResupplyTime()  {
        return 1000;
    }

    public void setStrategicFirePos(BlockPos pos) {
        if(pos != null) this.entityData.set(STRATEGIC_FIRE_POS, Optional.of(pos));
        else this.entityData.set(STRATEGIC_FIRE_POS, Optional.empty());
    }
    public BlockPos StrategicFirePos(){
        return this.entityData.get(STRATEGIC_FIRE_POS).orElse(null);
    }

    public void setShouldStrategicFire(boolean bool) {
        this.entityData.set(SHOULD_STRATEGIC_FIRE, bool);
    }
    public boolean getShouldStrategicFire(){
        return this.entityData.get(SHOULD_STRATEGIC_FIRE);
    }

    /** Puts the cannon balls he carries into the hold of his ship. */
    public void refillCannonBalls() {
        if(this.getInventory().hasAnyMatching(itemStack -> itemStack.getDescriptionId().contains("cannon_ball"))){
            if(this.getVehicle() instanceof Container container){

                for(int i = 0; i < this.getInventory().getContainerSize(); i++){
                    ItemStack stack = this.getInventory().getItem(i);

                    if(stack.getDescriptionId().contains("cannon_ball")){
                        ItemStack cannonball = stack.copy();
                        for(int k = 0; k < container.getContainerSize(); k++){
                            if(container.getItem(k).isEmpty()) {
                                container.setItem(k, cannonball);
                                stack.shrink(cannonball.getCount());

                                this.getInventory().setChanged();
                                container.setChanged();
                                break;
                            }
                        }
                    }
                }
            }
        }
    }

    public int getCannonBallCount(Container container) {
        int count = 0;
        for(int i = 0; i < container.getContainerSize(); i++){
            ItemStack stack = container.getItem(i);

            if(stack.getDescriptionId().contains("cannon_ball")){
                    count += stack.getCount();
            }
        }
        return count;
    }

    @Override
    public boolean isAtMission() {
        return this.state != State.IDLE && this.state != State.PAUSED && this.state != State.STOPPED;
    }

    @Override
    public boolean hurt(@NotNull DamageSource dmg, float amt) {
        this.commandCooldown = 0;
        return super.hurt(dmg, amt);
    }
}
