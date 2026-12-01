package com.talhanation.recruits.entities;

import com.talhanation.recruits.world.SeaRoute;
import com.talhanation.recruits.world.TravelPlan;
import com.talhanation.recruits.world.SimulatedTravelManager;
import net.minecraft.world.entity.Entity;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.RecruitEvents;
import com.talhanation.recruits.world.RecruitsGroup;
import com.talhanation.recruits.compat.smallships.SmallShipsBridge;
import com.talhanation.recruits.entities.ai.controller.IAttackController;
import com.talhanation.recruits.inventory.PatrolLeaderContainer;
import com.talhanation.recruits.network.MessageOpenSpecialScreen;
import com.talhanation.recruits.network.MessageToClientUpdateLeaderScreen;
import com.talhanation.recruits.util.FormationUtils;
import com.talhanation.recruits.util.NPCArmy;
import com.talhanation.recruits.util.RecruitCommanderUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.*;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public abstract class AbstractLeaderEntity extends AbstractChunkLoaderEntity implements ICompanion {
    private static final EntityDataAccessor<Integer> WAYPOINT_INDEX = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> WAIT_TIME_IN_MIN = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> CYCLE = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Byte> PATROL_SPEED = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> ENEMY_ACTION = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> PATROLLING_STATE = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> INFO_MODE = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Optional<UUID>> ROUTE_ID = SynchedEntityData.defineId(AbstractLeaderEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    public boolean returning;
    public boolean retreating;
    public int commandCooldown = 0;
    public BlockPos currentWaypoint;
    protected int waitingTime = 0;
    protected int waitForRecruitsUpkeepTime = 0;
    public int infoCooldown = 0;
    protected State state = State.IDLE;
    public State prevState = State.IDLE;
    protected String ownerName = "";
    public NPCArmy army;
    public NPCArmy enemyArmy;
    public IAttackController attackController;

    public AbstractLeaderEntity(EntityType<? extends AbstractLeaderEntity> entityType, Level world) {
        super(entityType, world);
        if(army == null && !this.level().isClientSide()){
            this.army = new NPCArmy((ServerLevel) this.level(), null, null);
        }
    }

    public Stack<BlockPos>  WAYPOINTS            = new Stack<>();
    public Stack<ItemStack> WAYPOINT_ITEMS       = new Stack<>();
    /** Per-waypoint wait time in seconds (parallel to WAYPOINTS). 0 = no wait. */
    public java.util.ArrayList<Integer> WAYPOINT_WAIT_SECONDS = new java.util.ArrayList<>();

    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(WAYPOINT_INDEX, 0);
        this.entityData.define(WAIT_TIME_IN_MIN, 0);
        this.entityData.define(CYCLE, false);
        this.entityData.define(PATROL_SPEED, (byte) 1); // 0=SLOW 1=NORMAL 2=FAST
        this.entityData.define(ENEMY_ACTION, (byte) 0); // 0=CHARGE 1=HOLD 2=KEEP_PATROLLING
        this.entityData.define(PATROLLING_STATE, (byte) 3);
        this.entityData.define(INFO_MODE, (byte) 0);
        this.entityData.define(ROUTE_ID, Optional.empty());
    }

    public void addAdditionalSaveData(CompoundTag nbt) {
        super.addAdditionalSaveData(nbt);
        if (this.landRoute != null) nbt.put("LandRoute", this.landRoute.save());
        nbt.putInt("waypoint_index", this.getWaypointIndex());
        nbt.putInt("wait_time_in_min", this.getWaitTimeInMin());
        nbt.putInt("waiting_time", this.waitingTime);
        nbt.putBoolean("cycle", this.getCycle());
        nbt.putByte("patrolState", (byte) this.state.getIndex());
        nbt.putByte("prevPatrolState", (byte) this.prevState.getIndex());
        nbt.putBoolean("returning", this.returning);
        nbt.putBoolean("retreating", this.retreating);
        nbt.putByte("infoMode", this.getInfoMode());
        nbt.putString("OwnerName", this.ownerName);
        nbt.putByte("patrolSpeed", this.getPatrolSpeed());
        nbt.putByte("enemyAction", this.getEnemyAction());
        if (this.getRouteID() != null) nbt.putUUID("routeId", this.getRouteID());
        nbt.putInt("waitForRecruitsUpkeepTime", this.waitForRecruitsUpkeepTime);

        ListTag waypointItems = new ListTag();
        for (int i = 0; i < WAYPOINT_ITEMS.size(); ++i) {
            ItemStack itemstack = WAYPOINT_ITEMS.get(i);
            if (!itemstack.isEmpty()) {
                CompoundTag compoundnbt = new CompoundTag();
                compoundnbt.putByte("WaypointItem", (byte) i);
                itemstack.save(compoundnbt);
                waypointItems.add(compoundnbt);
            }
        }
        nbt.put("WaypointItems", waypointItems);

        ListTag waypoints = new ListTag();
        for(int i = 0; i < WAYPOINTS.size(); i++){
            CompoundTag compoundnbt = new CompoundTag();
            compoundnbt.putByte("Waypoint", (byte) i);
            BlockPos pos = WAYPOINTS.get(i);
            compoundnbt.putDouble("PosX", pos.getX());
            compoundnbt.putDouble("PosY", pos.getY());
            compoundnbt.putDouble("PosZ", pos.getZ());

            waypoints.add(compoundnbt);
        }
        nbt.put("Waypoints", waypoints);

        ListTag waypointWaits = new ListTag();
        for (int i = 0; i < WAYPOINT_WAIT_SECONDS.size(); i++) {
            CompoundTag wt = new CompoundTag();
            wt.putInt("WaitSec", WAYPOINT_WAIT_SECONDS.get(i));
            waypointWaits.add(wt);
        }
        nbt.put("WaypointWaits", waypointWaits);

        CompoundTag armyTag = new CompoundTag();
        if(army != null) army.save(armyTag);
        nbt.put("ArmyData", armyTag);
    }

    public void readAdditionalSaveData(CompoundTag nbt) {
        super.readAdditionalSaveData(nbt);
        if (nbt.contains("LandRoute", 10)) this.landRoute = SeaRoute.load(nbt.getCompound("LandRoute"));

        this.setWaypointIndex(nbt.getInt("waypoint_index"));
        this.setWaitTimeInMin(nbt.getInt("wait_time_in_min"));
        this.setCycle(nbt.getBoolean("cycle"));
        this.setPatrolState(State.fromIndex(nbt.getByte("patrolState")));
        this.prevState = State.fromIndex(nbt.getByte("prevPatrolState"));
        this.returning = nbt.getBoolean("returning");
        this.retreating = nbt.getBoolean("retreating");
        this.waitingTime = nbt.getInt("waiting_time");
        this.waitForRecruitsUpkeepTime = nbt.getInt("waitForRecruitsUpkeepTime");
        this.setInfoMode(nbt.getByte("infoMode"));
        // written as "OwnerName" - it used to be read as "ownerName" and was empty after every reload
        this.ownerName = nbt.contains("OwnerName") ? nbt.getString("OwnerName") : nbt.getString("ownerName");
        this.setPatrolSpeed(nbt.getByte("patrolSpeed"));
        this.setEnemyAction(nbt.getByte("enemyAction"));
        if (nbt.hasUUID("routeId")) this.setRouteID(nbt.getUUID("routeId"));

        ListTag waypointItems = nbt.getList("WaypointItems", 10);
        for (int i = 0; i < waypointItems.size(); ++i) {
            CompoundTag compoundnbt = waypointItems.getCompound(i);

            ItemStack itemStack = ItemStack.of(compoundnbt);
            this.WAYPOINT_ITEMS.push(itemStack);
        }

        ListTag waypoints = nbt.getList("Waypoints", 10);
        for (int i = 0; i < waypoints.size(); ++i) {
            CompoundTag compoundnbt = waypoints.getCompound(i);
            BlockPos pos = new BlockPos(
                    (int)compoundnbt.getDouble("PosX"),
                    (int)compoundnbt.getDouble("PosY"),
                    (int)compoundnbt.getDouble("PosZ"));
            this.WAYPOINTS.push(pos);
        }

        WAYPOINT_WAIT_SECONDS.clear();
        ListTag waypointWaits = nbt.getList("WaypointWaits", 10);
        for (int i = 0; i < waypointWaits.size(); i++) {
            WAYPOINT_WAIT_SECONDS.add(waypointWaits.getCompound(i).getInt("WaitSec"));
        }
        while (WAYPOINT_WAIT_SECONDS.size() < WAYPOINTS.size()) WAYPOINT_WAIT_SECONDS.add(0);

        if (nbt.contains("ArmyData") && !this.getCommandSenderWorld().isClientSide()) {
            army = NPCArmy.load((ServerLevel) this.getCommandSenderWorld(), nbt.getCompound("ArmyData"));
            army.initRecruits(true);
        }
    }
    private boolean retreatingMessage = false;
    private int checkEnemyTimer;
    private boolean checkForArmy = false;
    public void tick(){
        super.tick();
        // removed: the patrol was just taken out of the world for its simulated part, see SimulatedTravelManager
        if(this.level().isClientSide() || this.isRemoved()) return;


        if(!checkForArmy && this.army != null ){
            checkForArmy = true;
            army.initRecruits(true);
        }

        if(checkEnemyTimer > 0) checkEnemyTimer--;
        if(infoCooldown > 0) infoCooldown--;
        if(commandCooldown > 0) commandCooldown--;
        if(waitForRecruitsUpkeepTime > 0) waitForRecruitsUpkeepTime--;

        if(checkEnemyTimer == 0){
            checkEnemyTimer = this.getEnemyCheckInterval();
            checkForPotentialEnemies();
        }

        if(this.tickCount % 20 == 0) this.syncTravelPlan();
        if(this.army != null && this.tickCount % 200 == 0) this.army.resolveMissing();

        // the commander runs on his state machines instead of the switch below, see CommanderBrain
        if(this.tickOwnBrain()) return;

        double distance = 0D;
        if(currentWaypoint != null) distance = this.distanceToSqr(currentWaypoint.getX(), currentWaypoint.getY(), currentWaypoint.getZ());
        //if(this.getOwner() != null) this.getOwner().sendSystemMessage(Component.literal(this.getName().getString() + ": " + state));
        switch (state){
            case IDLE, PAUSED, STOPPED -> {
            }

            case PATROLLING -> {

                if(currentWaypoint != null){

                    if(distance <= this.getDistanceToReachWaypoint()){

                        //re-supply at first waypoint
                        boolean isFirstWaypoint = getWaypointIndex() == 0;
                        BlockPos pos = this.getUpkeepPos();
                        if(pos != null && pos.distSqr(this.getOnPos()) < 5000 && isFirstWaypoint && (waitForRecruitsUpkeepTime == 0 || getOtherUpkeepInterruption())){

                            this.handleResupply();

                            this.waitForRecruitsUpkeepTime = this.getResupplyTime(); // resupplying time
                            this.setPatrolState(State.UPKEEP);
                            this.retreating = false;
                            this.retreatingMessage = false;
                        }
                        else
                        {
                            this.waitingTime = 0;

                            this.setPatrolState(State.WAITING);
                        }
                    }
                    else{
                        moveToCurrentWaypoint();
                    }
                }
                else if(!WAYPOINTS.isEmpty() && hasIndex()) {
                    this.currentWaypoint = WAYPOINTS.get(getWaypointIndex());
                }
                else
                    this.setPatrolState(State.IDLE);

                if(this.enemyArmy != null && !retreating){
                    //this.sendInfoAboutEnemy();

                    if(enemyArmySpotted()){
                        //this.setRecruitsToFollow();
                        this.setPatrolState(State.ATTACKING);
                    }
                    else{
                        this.setTarget(null);
                    }
                }
            }

            case WAITING -> {
                if(timerElapsed() && hasIndex()){
                    this.updateWaypointIndex();
                    if(hasIndex()){
                        this.currentWaypoint = WAYPOINTS.get(getWaypointIndex());
                    }
                    this.setPatrolState(State.PATROLLING);
                }

                if(distance > 25D && this.enemyArmy == null){
                    moveToCurrentWaypoint();
                }

                if(this.enemyArmy != null && this.enemyArmy.size() > 0){
                    //this.sendInfoAboutTarget(this.getTarget());

                    if(enemyArmySpotted()){
                        attackController.setInitPos(enemyArmy.getPosition());
                        this.setPatrolState(State.ATTACKING);

                    }
                    else {
                        this.setTarget(null);
                    }
                }
            }

            case ATTACKING -> {
                if(this.leadsOwnFight()) return;

                if(this.retreating && WAYPOINTS != null && WAYPOINTS.size() > 0){
                    this.setPatrolState(State.RETREATING);
                    return;
                }
                if(army == null || enemyArmy == null){
                    this.setFollowState(0);
                    this.setPatrolState(prevState);
                    return;
                }

                attackController.tick();
            }

            case RETREATING -> {
                if(this.leadsOwnFight()) return;
                if(this.getOwner() != null && !retreatingMessage) {
                    this.getOwner().sendSystemMessage(RETREATING());
                    retreatingMessage = true;
                }
                this.retreating = true;
                if(army != null){
                    RecruitCommanderUtil.setRecruitsClearTargets(army.getAllRecruitUnits());
                    RecruitCommanderUtil.setRecruitsFollow(army.getAllRecruitUnits(), this.uuid);
                    RecruitCommanderUtil.setRecruitsShields(army.getAllRecruitUnits(),false);
                }

                this.setPatrolState(State.PATROLLING);
            }

            case UPKEEP -> {
                this.handleUpkeepState();
            }
        }
    }

    ///////////////////////////////////OWN BRAIN/////////////////////////////////////////
    // What a leader with his own brain needs from the patrol below (CommanderEntity with its CommanderBrain).

    /**
     * Called every server tick after the timers and the look around.
     * @return true: this leader ran his patrol himself, the switch in {@link #tick()} is skipped
     */
    protected boolean tickOwnBrain() {
        return false;
    }

    /** Hit with less than a quarter of his health left: a leader turns his patrol around. */
    protected void onLowHealth() {
        if (state != State.RETREATING) this.setPatrolState(State.RETREATING);
    }

    /** Counts the wait at the current waypoint on. @return true once it is over */
    public boolean waitAtWaypoint(int ticks) {
        this.waitingTime += ticks;
        return this.waitingTime > waitSecondsAt(getWaypointIndex()) * 20;
    }

    public void resetWaypointWait() {
        this.waitingTime = 0;
    }

    /** Ticks until the resupply is over (while resupplying) or until the next one is due. */
    public int getUpkeepWait() {
        return this.waitForRecruitsUpkeepTime;
    }

    public void setUpkeepWait(int ticks) {
        this.waitForRecruitsUpkeepTime = ticks;
    }

    ///////////////////////////////////SIMULATED PATROL/////////////////////////////////////////
    // A patrol far from every player carries on as a simulation (SimulatedTravelManager): the leader and his army are
    // taken out of the world, only their position moves along the route, and they are put back where a player can
    // see them. In the world everything below the tick stays as it is - this part only keeps the travel plan in
    // step with the patrol and takes over the position when the patrol comes back.

    /** On patrol with nothing else going on: this can go on out of the world. */
    protected boolean canPatrolTravel() {
        return (state == State.PATROLLING || state == State.WAITING) && !retreating && hasIndex();
    }

    /** The patrol sails: it is put back on water. */
    protected boolean travelsOnWater() {
        return false;
    }

    /** By ship: the way over water along the route. Null: none (yet), out of the world the straight line it is. */
    @Nullable
    protected SeaRoute currentSeaRoute() {
        return null;
    }

    ///////////////////////////////////LAND ROUTE/////////////////////////////////////////
    // On foot or on horseback the simulated journey does not go in a straight line either: the way over land is
    // found once in the background when the route is given (or a mission sets off), see SeaRoutePlanner. No deep
    // water (more than 2 blocks), no lava, no cliffs, only explored land. In the world the pathfinder walks as before.

    /** The way over land along the patrol route, see {@link #currentLandRoute()}. */
    @Nullable
    private SeaRoute landRoute;
    private long landRequested;
    private boolean landRequestedOnce;

    /** What the land route was found for: the way points, round in a circle or not. */
    private long landSignature() {
        return 31L * (31L * WAYPOINTS.hashCode() + (this.getCycle() ? 1 : 0)) + 7L;
    }

    /** On foot or horseback: the way over land along the route. Null: none (yet), out of the world the straight line it is. */
    @Nullable
    protected SeaRoute currentLandRoute() {
        long signature = this.landSignature();
        if (this.landRoute != null && this.landRoute.signature == signature) return this.landRoute;
        if (this.landRequested == signature && this.landRequestedOnce) return null; // being looked for
        SimulatedTravelManager manager = SimulatedTravelManager.get();
        if (manager == null || WAYPOINTS.size() < 2) return null;
        this.landRequested = signature;
        this.landRequestedOnce = true;
        manager.planLandRoute(this, WAYPOINTS, this.getCycle(), signature);
        return null;
    }

    /** One journey to this point (a mission), starting here; its way over land is asked for in startTravel. */
    private TravelPlan missionPlan(BlockPos target) {
        return TravelPlan.toPoint(target);
    }

    /** A mission that finds no way to its target gives up, see onJourneyBlocked. */
    @Override
    protected boolean mayTurnBack(TravelPlan plan) {
        return !plan.route;
    }

    @Override
    protected void onJourneyBlocked(boolean ungenerated) {
        this.tellOwner(ungenerated
                ? Component.translatableWithFallback("chat.recruits.text.leader_world_not_generated_target",
                    "%s: The world is not generated up to the target, we turn back.", this.getName().getString())
                : Component.translatableWithFallback("chat.recruits.text.leader_no_land_way",
                    "%s: No way over land leads to the target, we turn back.", this.getName().getString()));
    }

    @Override
    public void onLandRoute(SeaRoute route) {
        TravelPlan plan = this.getTravelPlan();
        // the way of the journey he is on right now
        if (plan != null && !plan.route && plan.waySignature == route.signature) {
            super.onLandRoute(route);
            return;
        }
        if (route.signature != this.landSignature()) return; // the route was changed meanwhile
        this.landRoute = route;
        this.reportBlockedLegs(route, "chat.recruits.text.leader_no_land_route", "%s: No way over land leads to way point %s.");
    }

    /**
     * Way points the route does not lead to, told once so the route can be put right: where no way leads there
     * (the group waits at the end of the way), and where the world is not generated (there it turns back and goes
     * to and fro between the way points it reaches).
     */
    protected void reportBlockedLegs(SeaRoute route, String noWayKey, String noWayFallback) {
        StringBuilder noWay = new StringBuilder(), ungenerated = new StringBuilder();
        for (int leg = 0; leg < route.legs(); leg++) {
            if (!route.isPartial(leg)) continue;
            StringBuilder list = route.isUngenerated(leg) ? ungenerated : noWay;
            if (list.length() > 0) list.append(", ");
            list.append((leg + 1) % WAYPOINTS.size() + 1);
        }
        String name = this.getName().getString();
        if (noWay.length() > 0) this.tellOwner(Component.translatableWithFallback(noWayKey, noWayFallback, name, noWay.toString()));
        if (ungenerated.length() > 0) this.tellOwner(Component.translatableWithFallback("chat.recruits.text.leader_world_not_generated_route",
                "%s: The world is not generated up to way point %s, there we turn back.", name, ungenerated.toString()));
    }

    protected void tellOwner(Component message) {
        Player owner = this.getOwner();
        if (owner != null) owner.sendSystemMessage(message);
    }

    private int waitSecondsAt(int index) {
        if (index < WAYPOINT_WAIT_SECONDS.size()) return WAYPOINT_WAIT_SECONDS.get(index);
        return getWaitTimeInMin() * 60;
    }

    /**
     * Where a march outside of a patrol is going that may go on out of the world (a mission of a commander), null:
     * none. One point, no route: arrived out of sight of every player the group waits there out of the world.
     */
    @Nullable
    protected BlockPos missionTravelTarget() {
        return null;
    }

    /** Once a second: the plan says where the patrol stands in its route, so it can leave the world at any moment. */
    private void syncTravelPlan() {
        BlockPos mission = this.missionTravelTarget();
        if (mission != null) {
            TravelPlan plan = this.getTravelPlan();
            if (plan == null || plan.route || plan.followsTarget() || plan.points.size() != 1 || !plan.points.get(0).equals(mission)) {
                plan = this.missionPlan(mission);
                this.startTravel(plan);
            }
            plan.water = this.travelsOnWater();
            return;
        }
        if (!this.canPatrolTravel()) {
            if (this.isTravelling()) this.stopTravel();
            return;
        }

        TravelPlan plan = this.getTravelPlan();
        if (plan == null || !plan.route) {
            plan = new TravelPlan();
            plan.route = true;
            this.startTravel(plan);
        }
        if (!plan.points.equals(WAYPOINTS)) {
            plan.points.clear();
            plan.points.addAll(WAYPOINTS);
        }
        plan.waits.clear();
        for (int i = 0; i < WAYPOINTS.size(); i++) plan.waits.add(waitSecondsAt(i));
        plan.index = this.getWaypointIndex();
        plan.cycle = this.getCycle();
        plan.returning = this.returning;
        plan.water = this.travelsOnWater();
        plan.sea = plan.water ? this.currentSeaRoute() : this.currentLandRoute();
        plan.waiting = state == State.WAITING;
        if (plan.waiting && this.getServer() != null) {
            int left = Math.max(0, waitSecondsAt(plan.index) * 20 - this.waitingTime);
            plan.waitUntil = this.getServer().overworld().getGameTime() + left;
        }
    }

    @Override
    protected boolean steersOwnTravel() {
        return true;
    }

    /**
     * A started patrol, on the march or in a fight. Not while it resupplies: there the army is spread out at the
     * upkeep and stays in its chunk like before, until somebody comes back.
     */
    @Override
    public boolean isOnMission() {
        return state == State.PATROLLING || state == State.WAITING || state == State.ATTACKING || state == State.RETREATING;
    }

    /** The chunk goes while the patrol fights: nobody is left here, back on the route. */
    @Override
    public void onTravelStranded() {
        if (!this.isOnMission() || !this.hasIndex()) return;
        if (state != State.PATROLLING && state != State.WAITING) {
            this.enemyArmy = null;
            this.setTarget(null);
            this.setPatrolState(State.PATROLLING);
        }
        this.syncTravelPlan();
    }

    /** Back in the world: the patrol goes on where the simulation got to. */
    @Override
    protected void onTravelResumed() {
        TravelPlan plan = this.getTravelPlan();
        if (plan == null || !plan.route) return;
        // a land route that was found while he was away came with the travel plan
        if (!plan.water && plan.sea != null && plan.sea.signature == this.landSignature()) this.landRoute = plan.sea;

        if (this.army != null) this.army.initRecruits(true);
        this.takeOverTravelPlan(plan);
    }

    /**
     * Orders reach the patrol while it is out of the world (a Messenger found it): this leader takes over where the
     * simulation got to, the orders are carried out on him, and the plan follows - a new route counts from the next
     * step on, a stopped patrol stays where it is. The army is not touched, it is not in a world right now.
     */
    @Override
    @Nullable
    public TravelPlan changeOutOfWorld(TravelPlan plan, Runnable change) {
        if (plan.route) this.takeOverTravelPlan(plan);
        super.changeOutOfWorld(plan, change);
        this.syncTravelPlan();
        return this.getTravelPlan();
    }

    /** The leader stands in his route where the plan says. */
    private void takeOverTravelPlan(TravelPlan plan) {
        if (plan.index >= 0 && plan.index < WAYPOINTS.size()) {
            this.setWaypointIndex(plan.index);
            this.currentWaypoint = WAYPOINTS.get(plan.index);
        }
        this.returning = plan.returning;
        if (plan.waiting && this.getServer() != null) {
            long left = Math.max(0L, plan.waitUntil - this.getServer().overworld().getGameTime());
            this.waitingTime = (int) Math.max(0L, waitSecondsAt(plan.index) * 20L - left);
            this.setPatrolState(State.WAITING);
        } else {
            this.setPatrolState(State.PATROLLING);
        }
    }

    /** The army travels with its leader. */
    @Override
    public List<? extends Entity> getTravelCompany() {
        return this.army == null ? List.of() : this.army.getAllRecruitUnits();
    }

    /** A patrol travels as a simulation, the leader keeps no chunks loaded. */
    @Override
    public boolean shouldLoadChunk() {
        return false;
    }

    public boolean getOtherUpkeepInterruption() {
        if(army != null && army.size() != 0 && army.getAverageHealth() < 25){
            return true;
        }

        if(army != null && army.size() != 0 && army.getAverageMorale() < 40){
            return true;
        }
        return false;
    }

    /**
     * True while this leader fights or retreats on his own terms - a captain
     * at the helm, see CaptainEntity. The ATTACKING and RETREATING states then
     * leave him alone.
     */
    protected boolean leadsOwnFight() {
        return false;
    }

    /** Ticks between two looks for enemies, see {@link #checkForPotentialEnemies()}. */
    protected int getEnemyCheckInterval() {
        return 200;
    }

    protected void checkForPotentialEnemies() {
        if(!level().isClientSide()){
            List<LivingEntity> targets = this.getCommandSenderWorld().getEntitiesOfClass(LivingEntity.class, this.getBoundingBox().inflate(100D)).stream()
                    .filter((target) -> shouldAttack(target) && this.hasLineOfSight(target) && !target.isUnderWater())
                    .toList();

            if(targets.isEmpty()) return;

            this.enemyArmy = new NPCArmy((ServerLevel) level(), targets, null);
            EnemyAction action = EnemyAction.fromIndex(getEnemyAction());
            if (action == EnemyAction.KEEP_PATROLLING) return; // ignore enemies, keep walking
            if(state != State.ATTACKING && canAttackWhilePatrolling()) {
                if (action == EnemyAction.HOLD) {
                    // Stop moving, let recruits fight in place
                    this.getNavigation().stop();
                }
                this.setPatrolState(State.ATTACKING);
            }
        }

    }

    public boolean canAttackWhilePatrolling() {
        EnemyAction action = EnemyAction.fromIndex(getEnemyAction());
        return action == EnemyAction.CHARGE || action == EnemyAction.HOLD;
    }

    @Override
    public void setAggroState(int state) {
        super.setAggroState(state);
        if(army != null){
            RecruitCommanderUtil.setRecruitsAggroState(army.getAllRecruitUnits(),   state);
        }
    }

    protected void handleUpkeepState() {
        if (waitForRecruitsUpkeepTime == 0) {
            boolean allRecruitsResupplied = this.army.getAllRecruitUnits().stream().allMatch(recruit -> recruit.getUpkeepTimer() >= 0);

            if (allRecruitsResupplied) {
                waitForRecruitsUpkeepTime = this.getAgainResupplyTime();
                this.setPatrolState(State.PATROLLING);
            }
        }
    }

    public boolean enemyArmySpotted() {
        if(enemyArmy == null || army == null) return false;

        double distanceToTarget = this.army.getPosition().distanceToSqr(enemyArmy.getPosition());
        if(enemyArmy != null && !enemyArmy.getAllRecruitUnits().isEmpty() && (distanceToTarget < 5000 || Double.isNaN(distanceToTarget)) ){
            attackController.setInitPos(enemyArmy.getPosition());
            return true;
        }
        return false;
    }

    public void handleResupply() {
        if(army == null) return;

        RecruitCommanderUtil.setRecruitsWanderFreely(army.getAllRecruitUnits());
        RecruitCommanderUtil.setRecruitsUpkeep(army.getAllRecruitUnits(), this.getUpkeepPos(), this.getUpkeepUUID());
        this.forcedUpkeep = true;
    }

    public int getResupplyTime() {
        return 1000;
    }

    public int getAgainResupplyTime() {
        return 60*20*10;
    }

    public void resetPatrolling(){
        waitForRecruitsUpkeepTime = 0;
        this.retreating = false;
        this.waitingTime = 0;
        if(army == null) return;
        RecruitCommanderUtil.setRecruitsClearTargets(army.getAllRecruitUnits());

        // the direction to the waypoint - normalizing the positions themselves gave no direction at all
        Vec3 forward = this.currentWaypoint == null ? Vec3.directionFromRotation(0.0F, this.getYRot()) : this.position().vectorTo(this.currentWaypoint.getCenter()).normalize();
        FormationUtils.squareFormation(forward, army.getAllRecruitUnits(), this.position(), 1.25);

        RecruitCommanderUtil.setRecruitsShields(army.getAllRecruitUnits(),false);
    }
    public double getDistanceToReachWaypoint() {
        return 5D;
    }

    protected void moveToCurrentWaypoint() {
        if(this.tickCount % 20 == 0){
            refreshCurrentWaypointY();
            this.getNavigation().moveTo(currentWaypoint.getX(), currentWaypoint.getY(), currentWaypoint.getZ(), PatrolSpeed.fromIndex(getPatrolSpeed()).toSpeed());
            Vec3 forward = this.position().vectorTo(this.currentWaypoint.getCenter());

            if(army != null){
                FormationUtils.lineFormation(forward.normalize(), army.getAllRecruitUnits(), this.position(), 4, 1.75);
                RecruitCommanderUtil.setRecruitsPatrolMoveSpeed(army.getAllRecruitUnits(),0.7F, 60);
            }

            //this.setRecruitsToMove(this.currentWaypoint);
        }

        this.tryJumpOverTerrain();
    }

    public State getLeaderState() {
        return this.state;
    }

    public void setPatrolState(State state){
        this.entityData.set(PATROLLING_STATE, (byte)  state.getIndex());

        if(this.state != this.prevState){
            this.prevState = this.state;
        }
        this.state = state;
    }

    public void sendInfoAboutTarget(LivingEntity target) {
        InfoMode infoMode = InfoMode.fromIndex(getInfoMode());
        if(this.getOwner() != null && infoCooldown == 0 && infoMode != InfoMode.NONE){
            if((infoMode == InfoMode.ALL || infoMode == InfoMode.HOSTILE) && (target.getType().getCategory() == MobCategory.MONSTER || target instanceof Pillager)){
                this.getOwner().sendSystemMessage(HOSTILE_CONTACT(this.getOnPos()));
            }
            else if((infoMode == InfoMode.ALL || infoMode == InfoMode.ENEMY) && (target instanceof Player || target instanceof AbstractRecruitEntity recruitTarget && (recruitTarget.isOwned() || recruitTarget.getTeam() != null))){
                this.getOwner().sendSystemMessage(ENEMY_CONTACT(target.getType().toString(), this.getOnPos()));
            }

            infoCooldown = 20 * 60;
        }
    }

    public boolean hasIndex(){
        return !WAYPOINTS.isEmpty() && WAYPOINTS.size() > getWaypointIndex();
    }

    private boolean timerElapsed() {
        int currentIdx = getWaypointIndex();
        int waitSec;
        if (!WAYPOINT_WAIT_SECONDS.isEmpty() && currentIdx < WAYPOINT_WAIT_SECONDS.size()) {
            waitSec = WAYPOINT_WAIT_SECONDS.get(currentIdx);
        } else {
            waitSec = getWaitTimeInMin() * 60;
        }
        return ++waitingTime > waitSec * 20;
    }

    public void decreaseIndex() {
        int currentIndex = this.getWaypointIndex();
        int nextIndex = currentIndex - 1;
        if (nextIndex >= 0) this.setWaypointIndex(nextIndex);
    }

    public void increaseIndex(){
        int currentIndex = this.getWaypointIndex();
        int nextIndex = currentIndex + 1;

        if(nextIndex < WAYPOINTS.size())
            this.setWaypointIndex(nextIndex);
    }

    public void updateWaypointIndex(){
        int currentIndex = this.getWaypointIndex();
        boolean isCycling = this.getCycle();
        boolean isLastWaypoint = currentIndex == WAYPOINTS.size() - 1;
        boolean isFirstWaypoint = currentIndex == 0;
        if(isCycling && !retreating){
            if(isLastWaypoint){
                this.setWaypointIndex(0);
            }
            else {
                increaseIndex();
            }
        }
        else{
            if(returning || retreating){
                if(isFirstWaypoint){ //is current last waypoint
                    this.returning = false;
                    this.retreating = false;
                }
                else {
                    decreaseIndex();
                }
            }
            else{
                if(isLastWaypoint){
                    this.returning = true;
                }
                else{
                    increaseIndex();
                }
            }
        }
    }

    public String getOwnerName() {
        return ownerName;
    }
    public void setOwnerName(String name) {
        ownerName = name;
    }
    public byte getInfoMode() {
        return this.entityData.get(INFO_MODE);
    }
    public void setInfoMode(byte x) {
        this.entityData.set(INFO_MODE, x);
    }

    public void setCycle(boolean cycle) {
        this.entityData.set(CYCLE, cycle);
    }

    public void setWaitTimeInMin(int wait_time_in_min) {
        this.entityData.set(WAIT_TIME_IN_MIN, wait_time_in_min);
    }

    public void setWaypointIndex(int current_waypoint_index) {
        this.entityData.set(WAYPOINT_INDEX, current_waypoint_index);
    }

    public byte getPatrollingState() {
        return this.entityData.get(PATROLLING_STATE);
    }

    public boolean getCycle() {
        return this.entityData.get(CYCLE);
    }

    public int getWaitTimeInMin() {
        return this.entityData.get(WAIT_TIME_IN_MIN);
    }

    public int getWaypointIndex() {
        return this.entityData.get(WAYPOINT_INDEX);
    }
    @Nullable
    public UUID getRouteID() {
        return this.entityData.get(ROUTE_ID).orElse(null);
    }

    public void setRouteID(UUID uuid) {
        this.entityData.set(ROUTE_ID, Optional.of(uuid));
    }

    public void clearRouteID() {
        this.entityData.set(ROUTE_ID, Optional.empty());
    }

    /** @deprecated Use {@link #setPatrolSpeed(byte)} instead. Kept for backwards-compat. */
    @Deprecated
    public void setFastPatrolling(boolean fastPatrolling) {
        setPatrolSpeed(fastPatrolling ? PatrolSpeed.FAST.getIndex() : PatrolSpeed.NORMAL.getIndex());
    }

    public boolean getFastPatrolling() {
        return getPatrolSpeed() == PatrolSpeed.FAST.getIndex();
    }

    // ---- PatrolSpeed --------------------------------------------------------

    public enum PatrolSpeed {
        SLOW((byte) 0), NORMAL((byte) 1), FAST((byte) 2);
        private final byte index;
        PatrolSpeed(byte index) { this.index = index; }
        public byte getIndex() { return index; }
        public static PatrolSpeed fromIndex(byte index) {
            for (PatrolSpeed s : values()) if (s.index == index) return s;
            return NORMAL;
        }
        public float toSpeed() {
            return switch (this) { case SLOW -> 0.4f; case NORMAL -> 0.6f; case FAST -> 1.0f; };
        }
    }

    public byte getPatrolSpeed() { return this.entityData.get(PATROL_SPEED); }
    public void setPatrolSpeed(byte speed) { this.entityData.set(PATROL_SPEED, speed); }

    // ---- EnemyAction --------------------------------------------------------

    public enum EnemyAction {
        CHARGE((byte) 0), HOLD((byte) 1), KEEP_PATROLLING((byte) 2);
        private final byte index;
        EnemyAction(byte index) { this.index = index; }
        public byte getIndex() { return index; }
        public EnemyAction getNext() {
            EnemyAction[] values = values();
            return values[(ordinal() + 1) % values.length];
        }
        public static EnemyAction fromIndex(byte index) {
            for (EnemyAction a : values()) if (a.index == index) return a;
            return CHARGE;
        }
    }

    public byte getEnemyAction() { return this.entityData.get(ENEMY_ACTION); }
    public void setEnemyAction(byte action) { this.entityData.set(ENEMY_ACTION, action); }

    // ---- Route --------------------------------------------------------------

    /**
     * Loads the waypoints from the assigned RecruitsRoute into WAYPOINTS.
     * Called server-side when patrol is started. Picks the nearest waypoint as
     * the start index.
     */
    /**
     * Resolves the correct surface Y for a waypoint position using the server's
     * heightmap. Keeps the client-supplied XZ but replaces Y with the real
     * surface block so ship navigation receives an accurate water level.
     */
    private BlockPos resolveServerY(BlockPos pos) {
        net.minecraft.world.level.Level level = getCommandSenderWorld();
        // Level#getHeight returns getMinBuildHeight() for chunks that are not loaded. Overwriting the
        // client Y with that put far waypoints at bedrock level, so the leader could never reach them
        // and the route effectively ended at the last loaded waypoint. For unloaded chunks keep the
        // client Y (resolved on the client while that chunk was loaded there); it is re-resolved in
        // moveToCurrentWaypoint() once the chunk is loaded on the server.
        if (!level.hasChunkAt(pos)) {
            int y = net.minecraft.util.Mth.clamp(pos.getY(), level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
            return new BlockPos(pos.getX(), y, pos.getZ());
        }
        int surfaceY = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                pos.getX(), pos.getZ()) - 1;
        int y = Math.max(surfaceY, level.getMinBuildHeight());
        return new BlockPos(pos.getX(), y, pos.getZ());
    }

    /** Re-resolves the current waypoint's Y once its chunk is loaded on the server. */
    public void refreshCurrentWaypointY() {
        if (currentWaypoint == null || !hasIndex()) return;
        if (!this.getCommandSenderWorld().hasChunkAt(currentWaypoint)) return;

        BlockPos resolved = resolveServerY(currentWaypoint);
        if (resolved.getY() == currentWaypoint.getY()) return;

        int index = getWaypointIndex();
        if (WAYPOINTS.get(index).equals(currentWaypoint)) {
            WAYPOINTS.set(index, resolved);
            if (index < WAYPOINT_ITEMS.size()) WAYPOINT_ITEMS.set(index, getItemStackToRender(resolved));
        }
        currentWaypoint = resolved;
    }

        public void loadRouteWaypointsFromData(java.util.List<BlockPos> positions,
                                            java.util.List<Integer> waitSecs) {
        WAYPOINTS.clear();
        WAYPOINT_ITEMS.clear();
        WAYPOINT_WAIT_SECONDS.clear();

        if (positions == null || positions.isEmpty()) return;

        for (int i = 0; i < positions.size(); i++) {
            BlockPos clientPos = positions.get(i);
            // Resolve the correct surface Y server-side so ship navigation gets
            // the real terrain height, not the client-side fallback value.
            BlockPos pos = resolveServerY(clientPos);
            WAYPOINTS.push(pos);
            WAYPOINT_ITEMS.push(getItemStackToRender(pos));
            WAYPOINT_WAIT_SECONDS.add(waitSecs != null && i < waitSecs.size() ? waitSecs.get(i) : 0);
        }

        // Pick the nearest waypoint as start
        int nearestIndex = 0;
        double nearestDist = Double.MAX_VALUE;
        for (int i = 0; i < WAYPOINTS.size(); i++) {
            double d = this.distanceToSqr(WAYPOINTS.get(i).getX(), 0, WAYPOINTS.get(i).getZ());
            if (d < nearestDist) { nearestDist = d; nearestIndex = i; }
        }
        this.setWaypointIndex(nearestIndex);
        this.returning    = false;
        this.waitingTime  = 0;
        this.currentWaypoint = WAYPOINTS.get(nearestIndex);
    }

    @Deprecated
    public void loadRouteWaypoints(com.talhanation.recruits.world.RecruitsRoute route) {
        if (route == null) return;
        java.util.List<BlockPos> positions = new java.util.ArrayList<>();
        java.util.List<Integer>  waits     = new java.util.ArrayList<>();
        for (com.talhanation.recruits.world.RecruitsRoute.Waypoint wp : route.getWaypoints()) {
            positions.add(wp.getPosition());
            waits.add(wp.getAction() != null
                    && wp.getAction().getType() == com.talhanation.recruits.world.RecruitsRoute.WaypointAction.Type.WAIT
                    ? wp.getAction().getWaitSeconds() : 0);
        }
        loadRouteWaypointsFromData(positions, waits);
    }
    public MutableComponent ENEMY_CONTACT(String name, BlockPos pos){
        return Component.translatable("chat.recruits.text.patrol_leader_enemy_contact", this.getName().getString(), name, pos.getX(), pos.getY(), pos.getZ());
    }

    public MutableComponent HOSTILE_CONTACT(BlockPos pos){
        return Component.translatable("chat.recruits.text.patrol_leader_hostile_contact", this.getName().getString(), pos.getX(), pos.getY(), pos.getZ());
    }

    public MutableComponent RETREATING(){
        return Component.translatable("chat.recruits.text.patrol_leader_retreating", this.getName().getString());
    }

    public ItemStack getItemStackToRender(BlockPos pos){
        // Do not force a synchronous chunk load just to pick an icon for a far waypoint.
        if (!this.getCommandSenderWorld().hasChunkAt(pos)) return new ItemStack(Items.MAP);
        BlockState state = this.getCommandSenderWorld().getBlockState(pos);
        ItemStack itemStack;
        if (state.is(Blocks.WATER) || state.is(Blocks.KELP) || state.is(Blocks.KELP_PLANT)){
            if(this instanceof CaptainEntity){
                itemStack = SmallShipsBridge.getShipItem();
                if(itemStack == null) {
                    itemStack = Items.OAK_BOAT.getDefaultInstance();
                }
            }
            else
                itemStack = new BlockItem(Blocks.WATER, new Item.Properties()).getDefaultInstance();

        }
        else if (state.is(Blocks.AIR) || state.is(Blocks.CAVE_AIR)) itemStack = new ItemStack(Items.GRASS_BLOCK);
        else itemStack = new ItemStack(state.getBlock().asItem());

        return itemStack;
    }

    public void addWaypoint(BlockPos pos) {
        ItemStack itemStack = this.getItemStackToRender(pos);

        WAYPOINT_ITEMS.push(itemStack);
        WAYPOINTS.push(pos);
    }

    public int getArmySize() {
        if(army == null) return 0;
        else return army.size();
    }

    public enum State{
        IDLE((byte) 0), //follow, hold pos, protect, wander freely
        PATROLLING((byte) 1), //traveling from first to last or cycle
        PAUSED((byte) 2),
        STOPPED((byte) 3),
        WAITING((byte) 4),
        ATTACKING((byte) 5), //traveling is paused attacking enemies
        RETREATING((byte) 6), //traveling back to first waypoint from current one
        UPKEEP((byte) 7);
        private final byte index;
        State(byte index){
            this.index = index;
        }

        public byte getIndex(){
            return this.index;
        }

        public static State fromIndex(byte index) {
            for (State state : State.values()) {
                if (state.getIndex() == index) {
                    return state;
                }
            }
            throw new IllegalArgumentException("Invalid State index: " + index);
        }
    }


    //FOLLOW
    //0 = wander
    //1 = follow
    //2 = hold position
    //3 = back to position
    //4 = hold my position
    //5 = Protect


    public enum InfoMode{
        ALL((byte) 0),
        NONE((byte) 1),
        ENEMY((byte) 2),
        HOSTILE((byte) 3);

        private final byte index;
        InfoMode(byte index){
            this.index = index;
        }

        public byte getIndex(){
            return this.index;
        }

        public InfoMode getNext(){
            int length = values().length;
            byte newIndex = (byte) (this.index + 1);
            if(newIndex >= length){
                return ALL;
            }
            else
                return fromIndex(newIndex);
        }

        public static InfoMode fromIndex(byte index) {
            for (InfoMode state : InfoMode.values()) {
                if (state.getIndex() == index) {
                    return state;
                }
            }
            throw new IllegalArgumentException("Invalid InfoMode index: " + index);
        }
    }

    @Override
    public void die(DamageSource dmg) {
        super.die(dmg);
        if(army != null && !army.getAllRecruitUnits().isEmpty()){
            RecruitCommanderUtil.setRecruitsWanderFreely(army.getAllRecruitUnits());
            RecruitCommanderUtil.setRecruitsListen(army.getAllRecruitUnits(), true);
        }
        // the group is the owner's again; who of it is not loaded frees himself when he is
        if (!this.level().isClientSide() && this.getGroup() != null && RecruitEvents.recruitsGroupsManager != null) {
            RecruitsGroup group = RecruitEvents.recruitsGroupsManager.getGroup(this.getGroup());
            if (group != null && this.getUUID().equals(group.leaderUUID)) {
                group.leaderUUID = null;
                if (this.getOwnerUUID() != null && this.level() instanceof ServerLevel serverLevel) {
                    RecruitEvents.recruitsGroupsManager.broadCastGroupsToPlayer(serverLevel, this.getOwnerUUID());
                }
            }
        }
    }

    @Override
    public boolean hurt(@NotNull DamageSource dmg, float amt) {
        // through setPatrolState: the state used to be set directly, the client and prevState never heard of it
        if (this.getMaxHealth() * 0.25 > this.getHealth()) this.onLowHealth();
        return super.hurt(dmg, amt);
    }

    public void openSpecialGUI(Player player) {
        if (player instanceof ServerPlayer) {
            NetworkHooks.openScreen((ServerPlayer) player, new MenuProvider() {
                @Override
                public @NotNull Component getDisplayName() {
                    return AbstractLeaderEntity.this.getName();
                }

                @Override
                public AbstractContainerMenu createMenu(int i, @NotNull Inventory playerInventory, @NotNull Player playerEntity) {
                    return new PatrolLeaderContainer(i, playerEntity,  AbstractLeaderEntity.this);
                }
            }, packetBuffer -> {packetBuffer.writeUUID(this.getUUID());});
        } else {
            Main.SIMPLE_CHANNEL.sendToServer(new MessageOpenSpecialScreen(player, this.getUUID()));
        }

        if (player instanceof ServerPlayer) {
            Main.SIMPLE_CHANNEL.send(PacketDistributor.PLAYER.with(() -> (ServerPlayer) player), new MessageToClientUpdateLeaderScreen(this.WAYPOINTS, this.WAYPOINT_ITEMS, this.army.getTotalUnits()));
        }
    }
}










