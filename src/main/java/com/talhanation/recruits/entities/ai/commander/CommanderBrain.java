package com.talhanation.recruits.entities.ai.commander;

import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.AbstractLeaderEntity;
import com.talhanation.recruits.entities.AbstractLeaderEntity.State;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderBattle;
import com.talhanation.recruits.entities.ai.commander.battle.EnemyPicture;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.entities.ai.commander.claim.DefendMission;
import com.talhanation.recruits.entities.ai.commander.claim.SiegeMission;
import com.talhanation.recruits.entities.ai.commander.fsm.IState;
import com.talhanation.recruits.entities.ai.commander.fsm.StateMachine;
import com.talhanation.recruits.util.FormationUtils;
import com.talhanation.recruits.util.RecruitCommanderUtil;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What a commander does with his army, run by state machines instead of the switch in
 * {@link AbstractLeaderEntity#tick()} (the captain still uses that one).
 * <pre>
 * CommanderBrain
 *   patrol   IDLE | FORM_UP | TO_WAYPOINT | AT_WAYPOINT | RESUPPLY | ENGAGE | RETREAT | LOOT
 *   march    HALT | FORM_UP | MARCH | REGROUP | STUCK                    ({@link CommanderMarch})
 *   battle   ASSESS | HOLD | ADVANCE | APPROACH | CHARGE | ENGAGE | WITHDRAW | REFORM ({@link CommanderBattle})
 *   defend   the mission "defend claim", instead of the patrol             ({@link DefendMission})
 *   siege    the mission "siege claim", instead of the patrol              ({@link SiegeMission})
 *   army     who belongs to the army and who of them is here             ({@link ArmyTracker})
 * </pre>
 * The patrol tells the march where to go, the march reports when the army is formed or has arrived; in a fight
 * the patrol hands over to the battle and goes on when it is won or lost.
 * <p>
 * To the rest of the mod the commander still shows the patrol state of every leader
 * ({@link AbstractLeaderEntity#getLeaderState()}): the screen, the orders of a Messenger, the save data and the
 * simulated journey all go by it. The brain {@link #publish publishes} that state whenever its own state changes,
 * and a state it did not publish itself is an order from outside ({@link #reconcile()}): start, pause, stop, resume.
 * <pre>
 * patrol state     leader state     simulated journey
 * FORM_UP          PATROLLING       stays in the world
 * TO_WAYPOINT      PATROLLING       may go on out of the world
 * AT_WAYPOINT      WAITING          may go on out of the world
 * RESUPPLY         UPKEEP           stays
 * ENGAGE           ATTACKING        stays
 * </pre>
 * Low morale does not stop the army (there is no waiting for it): it only makes the army weaker in the ratio of
 * strength, see {@link com.talhanation.recruits.entities.ai.commander.battle.ForceEstimator}.
 * <p>
 * Every change of the patrol, the battle and the missions is told to the owner in the chat ({@link #reportState}),
 * unless he turned the reports of this commander off.
 */
public final class CommanderBrain {
    /** Game ticks between two rounds of the brain. */
    public static final int INTERVAL = 10;
    /** How long one round of {@link #command} lasts (ticks): a few rounds, so a late round does not free anybody. */
    private static final int COMMAND_TICKS = 6 * INTERVAL;

    /** A started patrol waits this long for soldiers who are not here yet. */
    private static final int FORM_UP_ORDER_TICKS = 60 * 20;
    /** Loaded in the middle of a patrol, or after a fight: who is not here is not waited for. */
    private static final int FORM_UP_SHORT_TICKS = 5 * 20;
    /** An upkeep within this range of the commander can be used (blocks, squared). As for the resupply of every leader. */
    private static final double UPKEEP_RANGE_SQR = 5000.0D;
    /** An enemy who fled is left alone this long (ticks), see {@link #letGo}. */
    private static final int LET_GO_TICKS = 30 * 20;

    public enum Patrol { IDLE, FORM_UP, TO_WAYPOINT, AT_WAYPOINT, RESUPPLY, ENGAGE, RETREAT, LOOT }

    /** After a won fight the army loots the field this long at most. */
    private static final int LOOT_MAX_TICKS = 3 * 60 * 20;
    /**
     * The field is looted at least this long: the dead drop their things a moment after they fall, and an item on
     * the ground can only be picked up after a short while (ticks).
     */
    private static final int LOOT_MIN_TICKS = 15 * 20;
    /** Nothing left to loot at this many looks in a row (2 seconds apart): the looting is over. */
    private static final int LOOT_EMPTY_LOOKS = 3;
    /** What lies this close to the commander is looted (blocks). */
    private static final double LOOT_RADIUS = 48.0D;
    /** At most this many soldiers on one corpse; an item on the ground is picked up by one. */
    private static final int LOOTERS_PER_CORPSE = 2;
    /** Without an order the commander looks for enemies only this far, as far as a recruit does (blocks). */
    public static final double IDLE_SIGHT = 40.0D;

    private final CommanderEntity leader;
    public final ArmyTracker army;
    public final CommanderMarch march;
    public final CommanderBattle battle;
    public final DefendMission defend;
    public final SiegeMission siege;
    private final StateMachine<CommanderBrain, Patrol> patrol;

    /** The leader state the brain set last. Null right after loading: whatever state he has is taken over. */
    @Nullable
    private State published;
    /** The next form up is the start of a patrol ordered by the owner: wait for everybody, report who is missing. */
    private boolean formUpByOrder;
    /** The army is scattered (resupply): it forms up before it marches on. */
    private boolean needFormUp;
    /** The commander was hit while badly wounded, see {@link #onLowHealth()}. */
    private boolean lowHealth;
    /** Enemies the commander lets go until the game time given, see {@link #letGo}. */
    private final java.util.Map<UUID, Long> letGo = new java.util.HashMap<>();
    /**
     * The fight was started without an order, because the army was attacked (see {@link Idle}). Afterwards the
     * commander does again what he did before, with the leader state he had then.
     */
    private boolean escortFight;
    @Nullable
    private State escortState;
    /** The owner ordered to attack this one, see {@link #orderAttack}. Taken by the next fight. */
    @Nullable
    private LivingEntity orderedTarget;
    /** The looting after the fight goes back to {@link Idle} (the fight was an escort fight), not on with the patrol. */
    private boolean lootReturnIdle;
    /** How bold the commander is in a battle. Null: the default of the server. */
    @Nullable
    private CommanderRisk risk;

    /** The friendly claim whose upkeep the army uses right now, see {@link #updateClaimUpkeep}. Null: none. */
    @Nullable
    private UUID upkeepClaim;
    /** How often he looks which claim he is in (ticks). */
    private static final int CLAIM_UPKEEP_CHECK_TICKS = 100;

    public CommanderBrain(CommanderEntity leader) {
        this.leader = leader;
        this.army = new ArmyTracker(this, leader);
        this.march = new CommanderMarch(this, leader);
        this.battle = new CommanderBattle(this, leader);
        this.defend = new DefendMission(this, leader);
        this.siege = new SiegeMission(this, leader);
        this.patrol = new StateMachine<>(Patrol.class, this, Patrol.IDLE);
        this.patrol.add(Patrol.IDLE, new Idle());
        this.patrol.add(Patrol.FORM_UP, new FormUp());
        this.patrol.add(Patrol.TO_WAYPOINT, new ToWaypoint());
        this.patrol.add(Patrol.AT_WAYPOINT, new AtWaypoint());
        this.patrol.add(Patrol.RESUPPLY, new Resupply());
        this.patrol.add(Patrol.ENGAGE, new Engage());
        this.patrol.add(Patrol.RETREAT, new Retreat());
        this.patrol.add(Patrol.LOOT, new Loot());
        this.patrol.onChange((from, to) -> this.reportState("patrol", to, ""));
    }

    ///////////////////////////////////TICK/////////////////////////////////////////

    /** One round, every {@link #INTERVAL} ticks. */
    public void tick() {
        if (!(this.leader.level() instanceof ServerLevel level)) return;

        this.army.update(level, level.getGameTime());
        this.reconcile();
        this.command(level.getGameTime());

        // on a mission the patrol rests; the leader state shows IDLE, any order of the owner ends the mission
        if (this.defend.isActive() || this.siege.isActive()) {
            this.lowHealth = false;
            if (this.defend.isActive()) this.defend.tick();
            else this.siege.tick();
            this.march.tick();
            this.syncMission();
            return;
        }
        this.syncMission();

        if (this.lowHealth) {
            this.lowHealth = false;
            if (this.canRetreat()) this.patrol.force(Patrol.RETREAT);
        }

        if ((level.getGameTime() + this.leader.getId()) % CLAIM_UPKEEP_CHECK_TICKS < INTERVAL) this.updateClaimUpkeep(level);

        this.patrol.tick(INTERVAL);
        this.march.tick();
    }

    /**
     * As long as the commander has the group he chooses the enemies of his soldiers, with or without an order: they
     * only defend themselves, do not run after archers far away and do not wander. Renewed every round, it runs out
     * on its own a few seconds after the group was taken from him or he died.
     */
    private void command(long gameTime) {
        long until = gameTime + COMMAND_TICKS;
        for (AbstractRecruitEntity recruit : this.army.units()) recruit.commandedUntil = until;
    }

    /**
     * The leader state is not the one the brain published: somebody gave an order (screen, Messenger), or the
     * commander was just loaded. The patrol takes it from there.
     */
    private void reconcile() {
        State actual = this.leader.getLeaderState();
        if (actual == this.published) return;
        boolean loaded = this.published == null;
        // an order of the owner (start, stop, pause) ends a mission
        if (!loaded && this.defend.isActive()) this.endDefend(false);
        if (!loaded && this.siege.isActive()) this.endSiege(false);

        switch (actual) {
            case PATROLLING -> {
                if (!loaded) this.useUpkeepOfFirstWaypoint();
                this.formUpByOrder = !loaded;
                this.patrol.force(Patrol.FORM_UP);
            }
            case WAITING -> this.patrol.force(Patrol.AT_WAYPOINT);
            case UPKEEP -> {
                // loaded while resupplying: the soldiers have their orders already, only the time goes on
                this.patrol.set(Patrol.RESUPPLY);
                this.needFormUp = true;
                this.march.halt(false);
            }
            case ATTACKING, RETREATING -> {
                // loaded in the middle of a fight: sort the army first, the next look around finds the enemy again
                this.formUpByOrder = false;
                this.patrol.force(Patrol.FORM_UP);
            }
            default -> this.patrol.force(Patrol.IDLE); // IDLE, PAUSED, STOPPED
        }
        this.published = this.leader.getLeaderState();
    }

    /** Sets the leader state that goes with the state of the patrol. */
    private void publish(State state) {
        if (this.leader.getLeaderState() != state) this.leader.setPatrolState(state);
        this.published = state;
    }

    ///////////////////////////////////HOOKS OF THE ENTITY/////////////////////////////////////////

    /** The commander himself is walking to a waypoint. */
    public boolean isMarching() {
        return this.patrol.is(Patrol.TO_WAYPOINT) && this.march.isWalking();
    }

    /**
     * The patrol can go on as a simulation right now: on the road or waiting at a waypoint. Everybody who is in the
     * world goes along, also who fell behind - the army is back together when it returns.
     */
    public boolean canTravel() {
        return this.patrol.is(Patrol.AT_WAYPOINT) || this.patrol.is(Patrol.TO_WAYPOINT);
    }

    /**
     * Whether the commander looks for enemies. Without an order he goes by his aggro state like any recruit
     * (neutral: monsters and enemies, aggressive: also foreign recruits), only passive he never looks. The army then
     * fights as an army, see {@link Idle}.
     */
    public boolean looksForEnemies() {
        if (!this.patrol.is(Patrol.IDLE) || this.defend.isActive() || this.siege.isActive()) return true;
        return this.leader.getState() != 3;
    }

    /**
     * Where a mission marches right now, if the march may go on as a simulated journey (to the claim to defend, to
     * the camp before a siege, home after it). Null: not on such a march.
     */
    @Nullable
    public BlockPos missionTravelTarget() {
        if (this.defend.isActive()) return this.defend.travelTarget();
        if (this.siege.isActive()) return this.siege.travelTarget();
        return null;
    }

    /**
     * The way to the claim of his mission ends short: no way over land, or the world is not generated up to there.
     * The mission ends, he stays with his army where he is (the owner was told, see AbstractLeaderEntity).
     */
    public void abortMissionUnreachable() {
        if (this.defend.isActive()) this.endDefend(false);
        if (this.siege.isActive()) this.endSiege(false);
    }

    /** Without an order, see {@link #looksForEnemies()}: he looks around him only as far as a recruit does. */
    public boolean isIdle() {
        return this.patrol.is(Patrol.IDLE) && !this.defend.isActive() && !this.siege.isActive();
    }

    /**
     * Attack order of the owner (command screen, the group of the commander): the army attacks this one and his
     * side, as an army and also when the commander would leave them alone. Ends a mission, like every order.
     */
    public void orderAttack(LivingEntity target) {
        if (this.defend.isActive()) this.endDefend(false);
        if (this.siege.isActive()) this.endSiege(false);
        if (this.army.units().isEmpty()) return;
        if (this.patrol.is(Patrol.ENGAGE)) {
            this.battle.orderAttack(target);
            return;
        }
        if (this.patrol.is(Patrol.IDLE)) {
            this.escortFight = true;
            this.escortState = this.leader.getLeaderState();
        }
        this.orderedTarget = target;
        this.patrol.force(Patrol.ENGAGE);
    }

    /**
     * The commander was hit with less than a quarter of his health left.
     * @return true: the brain takes care of it
     */
    public boolean onLowHealth() {
        // defending a claim he stays until he dies
        if (this.defend.isActive()) return true;
        // on a siege he stands behind his men anyway; in a battle he takes more guards
        if (this.siege.isActive()) {
            if (this.battle.isRunning()) this.battle.onCommanderWounded();
            return true;
        }
        // in a battle he stays and takes more guards (A17), the battle goes on; on the march the patrol turns around
        if (this.patrol.is(Patrol.ENGAGE)) this.battle.onCommanderWounded();
        else this.lowHealth = true;
        return true;
    }

    ///////////////////////////////////DEFEND/////////////////////////////////////////

    /** Order of the owner: defend this claim. The patrol rests until the mission ends. */
    public void startDefend(RecruitsClaim claim) {
        this.startDefend(claim, DefendMission.Resume.NONE);
    }

    /**
     * @param resume NONE: an order, defended until told otherwise. PATROL, WANDER: enemies were met in a claim of
     *               his side on a patrol or wandering freely (F10) - defended until the attack is repulsed, then he
     *               goes on with that.
     */
    private void startDefend(RecruitsClaim claim, DefendMission.Resume resume) {
        if (this.siege.isActive()) this.siege.stop();
        this.patrol.force(Patrol.IDLE);
        this.publish(State.IDLE);
        this.defend.start(claim, resume);
        this.leader.setDefending(true);
        BlockPos center = new BlockPos(claim.getCenter().getMiddleBlockX(), this.leader.getBlockY(), claim.getCenter().getMiddleBlockZ());
        this.useClaimUpkeep(claim, center);
    }

    ///////////////////////////////////UPKEEP OF A CLAIM/////////////////////////////////////////

    /** A patrol starting in a claim of his side resupplies at its upkeep, see {@link #useClaimUpkeep}. */
    private void useUpkeepOfFirstWaypoint() {
        if (this.leader.WAYPOINTS.isEmpty()) return;
        BlockPos first = this.leader.WAYPOINTS.get(0);
        RecruitsClaim claim = com.talhanation.recruits.governor.GovernorManager.getClaimAt(this.leader.level(), first);
        if (claim == null || !com.talhanation.recruits.entities.ai.commander.claim.ClaimScout.mayDefend(this.leader.getTeam(), claim)) return;
        this.useClaimUpkeep(claim, first);
    }

    /**
     * The claim has an Upkeep post (set by its governor): the one nearest to this place becomes the upkeep of the
     * commander and of his soldiers - the claim he defends, or the claim his patrol starts in. A container or a
     * storage area, as the post says.
     * @return false if the claim has none
     */
    private boolean useClaimUpkeep(RecruitsClaim claim, BlockPos near) {
        com.talhanation.recruits.governor.GovernorManager governors = com.talhanation.recruits.governor.GovernorManager.get();
        com.talhanation.recruits.governor.ClaimGovernorData data = governors == null ? null : governors.getData(claim.getUUID());
        com.talhanation.recruits.governor.GovernorPost post = data == null ? null
                : data.getNearest(com.talhanation.recruits.governor.GovernorPost.Type.UPKEEP, Vec3.atCenterOf(near));
        if (post == null) {
            // no governor post: a storage or kitchen of Workers in the claim does as well
            Entity store = this.findWorkersUpkeep(claim, near);
            if (store == null) return false;
            boolean changed = !store.getUUID().equals(this.leader.getUpkeepUUID());
            setUpkeepEntity(this.leader, store.getUUID());
            for (AbstractRecruitEntity recruit : this.army.units()) setUpkeepEntity(recruit, store.getUUID());
            if (changed) {
                this.tell(false, "chat.recruits.text.commander_claim_upkeep", "%s: We take our supplies from the upkeep of %s.",
                        this.leader.getName().getString(), claim.getName());
            }
            return true;
        }

        boolean changed = !post.getPos().equals(this.leader.getUpkeepPos())
                && (post.getEntity() == null || !post.getEntity().equals(this.leader.getUpkeepUUID()));
        com.talhanation.recruits.governor.GovernorGarrison.setUpkeep(this.leader, post);
        for (AbstractRecruitEntity recruit : this.army.units()) com.talhanation.recruits.governor.GovernorGarrison.setUpkeep(recruit, post);
        if (changed) {
            this.tell(false, "chat.recruits.text.commander_claim_upkeep", "%s: We take our supplies from the upkeep of %s.",
                    this.leader.getName().getString(), claim.getName());
        }
        return true;
    }

    /**
     * As long as the commander is in a friendly claim, its upkeep feeds the army: the Upkeep post of its governor,
     * else a storage or kitchen of Workers in the claim. A patrol resupplies at any of its waypoints there (see
     * {@link #isResupplyDue}), and standing still the hungry soldiers who carry nothing to eat go and get it
     * themselves - never in a fight.
     */
    private void updateClaimUpkeep(ServerLevel level) {
        if (this.patrol.is(Patrol.ENGAGE) || this.patrol.is(Patrol.RETREAT) || this.patrol.is(Patrol.LOOT)) return;

        RecruitsClaim claim = com.talhanation.recruits.governor.GovernorManager.getClaimAt(level, this.leader.blockPosition());
        boolean friendly = claim != null && com.talhanation.recruits.entities.ai.commander.claim.ClaimScout.mayDefend(this.leader.getTeam(), claim);
        if (!friendly) {
            this.upkeepClaim = null;
            return;
        }
        if (!claim.getUUID().equals(this.upkeepClaim)) {
            this.upkeepClaim = this.useClaimUpkeep(claim, this.leader.blockPosition()) ? claim.getUUID() : null;
        }
        if (this.upkeepClaim == null || !this.isUpkeepNear()) return;

        // standing still: whoever is hungry and has nothing to eat goes on his own
        if (!(this.patrol.is(Patrol.IDLE) || this.patrol.is(Patrol.AT_WAYPOINT))) return;
        List<AbstractRecruitEntity> hungry = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.army.units()) {
            if (recruit.upkeepInProgress || recruit.forcedUpkeep) continue;
            if (recruit.needsToEat() && !recruit.hasFoodInInv()) hungry.add(recruit);
        }
        if (!hungry.isEmpty()) this.sendToUpkeep(hungry);
    }

    /** A storage or kitchen of Workers in the claim, the nearest one with an inventory. Null: none. */
    @Nullable
    private Entity findWorkersUpkeep(RecruitsClaim claim, BlockPos near) {
        if (!(this.leader.level() instanceof ServerLevel level)) return null;
        Entity best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Entity entity : level.getEntities((Entity) null, new net.minecraft.world.phys.AABB(near).inflate(WORKERS_UPKEEP_SEARCH),
                entity -> entity.isAlive() && entity instanceof net.minecraft.world.Container && isWorkersFoodStore(entity))) {
            if (!com.talhanation.recruits.governor.GovernorManager.isInClaim(claim, entity.blockPosition())) continue;
            double distance = entity.distanceToSqr(Vec3.atCenterOf(near));
            if (distance < bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }
        return best;
    }

    /** How far around him he looks for a storage or kitchen of Workers (blocks). */
    private static final double WORKERS_UPKEEP_SEARCH = 96.0D;

    /** Entities of Workers whose name says storage or kitchen. */
    private static boolean isWorkersFoodStore(Entity entity) {
        net.minecraft.resources.ResourceLocation key = net.minecraft.world.entity.EntityType.getKey(entity.getType());
        if (key == null || !"workers".equals(key.getNamespace())) return false;
        String path = key.getPath();
        return path.contains("storage") || path.contains("kitchen");
    }

    private static void setUpkeepEntity(AbstractRecruitEntity recruit, UUID store) {
        if (store.equals(recruit.getUpkeepUUID()) && recruit.getUpkeepPos() == null) return;
        recruit.setUpkeepUUID(java.util.Optional.of(store));
        recruit.clearUpkeepPos();
    }

    /** Order of the owner, or the claim is lost: the defence ends, the army stays where it is. */
    public void stopDefend() {
        this.endDefend(true);
    }

    private void endDefend(boolean stand) {
        this.defend.stop();
        this.leader.setDefending(false);
        if (stand) this.march.halt(true);
    }

    /**
     * A governor of his owner calls for help: his claim is besieged and its defenders are fewer (Governor G13). He
     * comes unless he has a mission or is retreating, defends the claim until the attack is repulsed and then goes on
     * with his patrol or wanders freely again; standing somewhere without an order, he stays there to defend it.
     * @return true if he comes
     */
    public boolean helpDefend(RecruitsClaim claim) {
        if (this.defend.isActive() || this.siege.isActive() || this.leader.retreating || this.army.units().isEmpty()) return false;
        DefendMission.Resume resume;
        if (!this.patrol.is(Patrol.IDLE) && this.leader.hasIndex()) resume = DefendMission.Resume.PATROL;
        else if (this.leader.getFollowState() == 0) resume = DefendMission.Resume.WANDER;
        else resume = DefendMission.Resume.NONE;
        this.tell(true, "chat.recruits.text.commander_help_governor",
                "%s: The governor of %s calls for help - we march there.", this.leader.getName().getString(), claim.getName());
        this.startDefend(claim, resume);
        return true;
    }

    /**
     * The attack on the claim met on the way is repulsed: the patrol goes on where it was, or he wanders freely
     * again.
     */
    public void endDefendUntilRepulsed(DefendMission.Resume resume) {
        this.endDefend(false);
        if (resume == DefendMission.Resume.PATROL && this.leader.hasIndex()) {
            this.formUpByOrder = false;
            this.patrol.force(Patrol.FORM_UP);
            return;
        }
        this.publish(State.IDLE);
        this.leader.setFollowState(0); // wander freely, as before
    }

    /**
     * Enemies met on the patrol, or while wandering freely, stand in a claim of his own side or of an ally - a
     * village there is attacked (F10): the commander defends that claim. Not on a retreat. Enemies that count:
     * recruits, players and raiders (pillagers, vindicators, ravagers ...), not ordinary monsters.
     * @return true if he does
     */
    private boolean defendClaimOnContact(DefendMission.Resume resume) {
        if (this.leader.enemyArmy == null || this.leader.retreating || this.army.units().isEmpty()) return false;
        if (!(this.leader.level() instanceof ServerLevel level)) return false;
        for (LivingEntity enemy : this.leader.enemyArmy.getAllUnits()) {
            if (enemy == null || !enemy.isAlive()) continue;
            if (!(enemy instanceof AbstractRecruitEntity || enemy instanceof Player || enemy instanceof Raider)) continue;
            RecruitsClaim claim = com.talhanation.recruits.governor.GovernorManager.getClaimAt(level, enemy.blockPosition());
            if (claim == null || !com.talhanation.recruits.entities.ai.commander.claim.ClaimScout.mayDefend(this.leader.getTeam(), claim)) continue;
            this.tell(true, "chat.recruits.text.commander_patrol_defend",
                    "%s: Enemies in %s - we defend it, then we go on.", this.leader.getName().getString(), claim.getName());
            this.startDefend(claim, resume);
            return true;
        }
        return false;
    }

    ///////////////////////////////////ENEMIES HE LEAVES ALONE/////////////////////////////////////////

    /** These enemies fled (A15): nobody runs after them, they are left alone for a while. */
    public void letGo(java.util.Collection<? extends LivingEntity> enemies) {
        long until = this.leader.level().getGameTime() + LET_GO_TICKS;
        for (LivingEntity enemy : enemies) this.letGo.put(enemy.getUUID(), until);
    }

    /**
     * The commander leaves this enemy alone: he fled a moment ago (see {@link #letGo}), or he stands in a claim of
     * another faction the commander is not in himself - he is not followed in there, that would be a siege (F9).
     */
    public boolean ignores(LivingEntity enemy) {
        long now = this.leader.level().getGameTime();
        Long until = this.letGo.get(enemy.getUUID());
        if (until != null) {
            if (until > now) return true;
            this.letGo.remove(enemy.getUUID());
        }
        if (this.letGo.size() > 64) this.letGo.values().removeIf(time -> time <= now);
        // a claim taken is worth its people: villagers and workers are spared on a siege
        if (this.siege.isActive() && isCivilian(enemy)) return true;
        return this.inForeignClaim(enemy);
    }

    /** Villagers, traders and the workers of the Workers mod (known by the namespace of their type). */
    public static boolean isCivilian(LivingEntity entity) {
        if (entity instanceof net.minecraft.world.entity.npc.AbstractVillager) return true;
        net.minecraft.resources.ResourceLocation key = net.minecraft.world.entity.EntityType.getKey(entity.getType());
        return key != null && "workers".equals(key.getNamespace());
    }

    private boolean inForeignClaim(LivingEntity enemy) {
        if (this.siege.isActive()) return false;
        Level level = this.leader.level();
        RecruitsClaim claim = com.talhanation.recruits.governor.GovernorManager.getClaimAt(level, enemy.blockPosition());
        if (claim == null || com.talhanation.recruits.entities.ai.commander.claim.ClaimScout.mayDefend(this.leader.getTeam(), claim)) return false;
        RecruitsClaim own = com.talhanation.recruits.governor.GovernorManager.getClaimAt(level, this.leader.blockPosition());
        return own == null || !own.getUUID().equals(claim.getUUID());
    }

    ///////////////////////////////////REPORTS/////////////////////////////////////////

    /**
     * Tells the owner in the chat what the commander does now: every change of the patrol, the battle and the
     * missions, e.g. "Commander - battle: Charge (stronger, everybody charges, ratio 1.8)". Not when he turned the
     * reports of this commander off.
     */
    public void reportState(String layer, Enum<?> state, String reason) {
        Player owner = this.leader.getOwner();
        if (owner == null) return;
        if (AbstractLeaderEntity.InfoMode.fromIndex(this.leader.getInfoMode()) == AbstractLeaderEntity.InfoMode.NONE) return;
        String lower = state.name().toLowerCase(java.util.Locale.ROOT);
        String readable = Character.toUpperCase(lower.charAt(0)) + lower.substring(1).replace('_', ' ');
        Component name = Component.translatableWithFallback("gui.recruits.commander.phase." + lower, readable);
        Component layerName = Component.translatableWithFallback("chat.recruits.text.commander_layer_" + layer, layer);
        Component line = reason.isEmpty()
                ? Component.translatableWithFallback("chat.recruits.text.commander_state", "[%s] %s: %s",
                        this.leader.getName().getString(), layerName, name)
                : Component.translatableWithFallback("chat.recruits.text.commander_state_reason", "[%s] %s: %s (%s)",
                        this.leader.getName().getString(), layerName, name, reason);
        owner.sendSystemMessage(line.copy().withStyle(net.minecraft.ChatFormatting.GRAY));
    }

    ///////////////////////////////////SIEGE/////////////////////////////////////////

    /** Order of the owner: besiege this claim. The patrol rests until the mission ends. */
    public void startSiege(RecruitsClaim claim) {
        if (this.defend.isActive()) this.endDefend(false);
        this.patrol.force(Patrol.IDLE);
        this.publish(State.IDLE);
        this.siege.start(claim);
        this.syncMission();
    }

    /** The siege is over or called off: the army stays where it is. */
    public void stopSiege() {
        this.endSiege(true);
    }

    /**
     * The claim he defended fell, and he is still in it with enough men: he besieges it at once to take it back,
     * no camp, no march - the siege starts where the army stands.
     */
    public void retake(RecruitsClaim claim) {
        if (this.defend.isActive()) this.endDefend(false);
        this.patrol.force(Patrol.IDLE);
        this.publish(State.IDLE);
        this.siege.startRetake(claim);
        this.syncMission();
    }

    /** The claim is taken: the army stays and defends it. */
    public void siegeCaptured(RecruitsClaim claim) {
        this.siege.stop();
        this.startDefend(claim);
        this.syncMission();
    }

    private void endSiege(boolean stand) {
        this.siege.stop();
        if (stand) this.march.halt(true);
        this.syncMission();
    }

    /** What the screen shows about the missions. */
    private void syncMission() {
        this.leader.setRisk(this.getRisk().ordinal());
        this.leader.setSiegeState(this.siege.screenState());
        this.leader.setSiegeChance(this.siege.getEstimate() == null ? 0 : this.siege.getEstimate().percent());
    }

    public CommanderRisk getRisk() {
        return this.risk != null ? this.risk : RecruitsServerConfig.CommanderDefaultRisk.get();
    }

    public void setRisk(CommanderRisk risk) {
        this.risk = risk;
    }

    private boolean canRetreat() {
        return !this.patrol.is(Patrol.IDLE) && !this.patrol.is(Patrol.RESUPPLY) && !this.leader.retreating && this.leader.hasIndex();
    }

    /** The chunk goes while the patrol is busy on the spot: nobody is left here, back on the route. */
    public void onStranded() {
        if (this.patrol.is(Patrol.LOOT)) {
            this.patrol.force(this.lootReturnIdle ? Patrol.IDLE : Patrol.TO_WAYPOINT);
            return;
        }
        if (this.escortFight && this.patrol.is(Patrol.ENGAGE)) {
            this.leader.enemyArmy = null;
            this.patrol.force(Patrol.IDLE);
            return;
        }
        if (this.patrol.is(Patrol.FORM_UP) || this.patrol.is(Patrol.ENGAGE)) {
            this.leader.enemyArmy = null;
            this.patrol.force(Patrol.TO_WAYPOINT);
        }
    }

    /** Back in the world after the simulated part of the patrol: the army stands together, no forming up. */
    public void onTravelResumed() {
        if (this.leader.getLeaderState() == State.WAITING) {
            this.patrol.set(Patrol.AT_WAYPOINT);
            this.march.halt(true);
        } else {
            this.patrol.set(Patrol.TO_WAYPOINT);
            this.march.start();
        }
        this.published = this.leader.getLeaderState();
    }

    ///////////////////////////////////PATROL/////////////////////////////////////////

    /**
     * No order: the commander does what his owner tells him (follow, move to a position, hold, the upkeep) and the
     * army goes with him wherever that is. He looks for no enemies, but if somebody attacks him or his soldiers the
     * whole army fights - as an army, led by the battle - and then follows him again.
     */
    private final class Idle implements IState<CommanderBrain, Patrol> {
        @Override
        public void onEnter(CommanderBrain brain) {
            // stopped or paused by the owner: the leader follows him, see MessagePatrolLeaderSetPatrolState
            march.halt(false);
            march.resetEscort();
            leader.enemyArmy = null;
        }

        @Override
        public void onExit(CommanderBrain brain) {
            march.stopEscortWait();
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            if (army.units().isEmpty()) return null;
            march.escort();
            boolean sighted = leader.enemyArmy != null && leader.enemyArmy.size() > 0;
            // wandering freely he defends a claim of his side he comes across under attack (F10)
            if (sighted && leader.getFollowState() == 0 && defendClaimOnContact(DefendMission.Resume.WANDER)) return null;
            if (!sighted && !attacked()) return null;
            escortFight = true;
            escortState = leader.getLeaderState();
            return Patrol.ENGAGE;
        }
    }

    /** Somebody hurt the commander or one of his soldiers a moment ago, and he is an enemy. */
    private boolean attacked() {
        LivingEntity attacker = this.leader.getLastHurtByMob();
        if (attacker != null && attacker.isAlive() && this.leader.shouldAttack(attacker)) return true;
        for (LivingEntity other : EnemyPicture.attackersOf(this.army.units())) {
            if (this.leader.shouldAttack(other)) return true;
        }
        return false;
    }

    private final class FormUp implements IState<CommanderBrain, Patrol> {
        @Override
        public void onEnter(CommanderBrain brain) {
            publish(State.PATROLLING);
            needFormUp = false;
            ensureWaypoint();
            march.formUp(formUpByOrder ? FORM_UP_ORDER_TICKS : FORM_UP_SHORT_TICKS, formUpByOrder);
            formUpByOrder = false;
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            if (!leader.hasIndex()) return endPatrol();
            if (contact()) return Patrol.ENGAGE;
            if (defend.isActive()) return null;
            return march.isFormed() ? Patrol.TO_WAYPOINT : null;
        }
    }

    private final class ToWaypoint implements IState<CommanderBrain, Patrol> {
        @Override
        public void onEnter(CommanderBrain brain) {
            publish(State.PATROLLING);
            ensureWaypoint();
            march.start();
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            if (!leader.hasIndex()) return endPatrol();
            ensureWaypoint();
            if (contact()) return Patrol.ENGAGE;
            if (defend.isActive()) return null;

            if (march.hasArrived()) {
                if (isResupplyDue()) return Patrol.RESUPPLY;
                leader.resetWaypointWait();
                return Patrol.AT_WAYPOINT;
            }
            if (march.isHalted()) march.start();
            return null;
        }
    }

    private final class AtWaypoint implements IState<CommanderBrain, Patrol> {
        @Override
        public void onEnter(CommanderBrain brain) {
            publish(State.WAITING);
            march.halt(true);
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            if (!leader.hasIndex()) return endPatrol();
            if (contact()) return Patrol.ENGAGE;
            if (defend.isActive()) return null;
            // on a retreat nobody waits
            if (!leader.retreating && !leader.waitAtWaypoint(INTERVAL)) return null;

            leader.updateWaypointIndex();
            leader.currentWaypoint = leader.WAYPOINTS.get(leader.getWaypointIndex());

            return needFormUp ? Patrol.FORM_UP : Patrol.TO_WAYPOINT;
        }
    }

    private final class Resupply implements IState<CommanderBrain, Patrol> {
        @Override
        public void onEnter(CommanderBrain brain) {
            publish(State.UPKEEP);
            march.halt(false);
            leader.handleResupply();
            leader.setUpkeepWait(leader.getResupplyTime());
            leader.retreating = false;
            needFormUp = true;
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            if (leader.getUpkeepWait() > 0) return null;
            leader.setUpkeepWait(leader.getAgainResupplyTime());
            leader.resetWaypointWait();
            return Patrol.AT_WAYPOINT;
        }
    }

    /** The fight is led by the {@link CommanderBattle}; the patrol waits for its outcome. */
    private final class Engage implements IState<CommanderBrain, Patrol> {
        @Override
        public void onEnter(CommanderBrain brain) {
            publish(State.ATTACKING);
            march.halt(false);
            if (leader.enemyArmy != null) {
                List<LivingEntity> enemies = leader.enemyArmy.getAllUnits();
                if (!enemies.isEmpty()) leader.sendInfoAboutTarget(enemies.get(0));
            }
            LivingEntity ordered = orderedTarget;
            orderedTarget = null;
            boolean holdOnly = ordered == null && leader.getEnemyAction() == AbstractLeaderEntity.EnemyAction.HOLD.getIndex();
            battle.start(getRisk(), holdOnly, true, null);
            if (ordered != null && ordered.isAlive()) {
                battle.orderAttack(ordered);
                leader.sendInfoAboutTarget(ordered);
            }
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            battle.tick();
            CommanderBattle.Result result = battle.result();
            if (result == CommanderBattle.Result.RUNNING) return null;

            leader.enemyArmy = null;
            formUpByOrder = false;
            // won: the field is looted first, then on with what he did before
            if (result == CommanderBattle.Result.WON) {
                lootReturnIdle = escortFight;
                return Patrol.LOOT;
            }
            if (escortFight) {
                // attacked without an order: afterwards back to what he did before, the army follows him again
                escortFight = false;
                List<AbstractRecruitEntity> units = army.units();
                RecruitCommanderUtil.setRecruitsClearTargets(units);
                RecruitCommanderUtil.setRecruitsShields(units, false);
                publish(escortState != null ? escortState : State.IDLE);
                escortState = null;
                return Patrol.IDLE;
            }
            if (result == CommanderBattle.Result.LOST) return canRetreat() ? Patrol.RETREAT : Patrol.FORM_UP;

            List<AbstractRecruitEntity> units = army.units();
            RecruitCommanderUtil.setRecruitsClearTargets(units);
            RecruitCommanderUtil.setRecruitsShields(units, false);
            return Patrol.FORM_UP;
        }

        @Override
        public void onExit(CommanderBrain brain) {
            // stopped by an order, or the chunk went: nobody leads the battle any more
            if (battle.isRunning()) battle.stop();
            escortFight = false;
        }
    }

    /**
     * After a won fight: the soldiers loot the dead - corpses (Corpse, RpgZ) up to two men each, items on the ground
     * one man each - for at most a minute. Each soldier goes to his spot; the looting itself is done by the
     * recruit, see RecruitFieldLootGoal and the pick up of items. A new enemy ends it.
     */
    private final class Loot implements IState<CommanderBrain, Patrol> {
        private final java.util.Map<Integer, Entity> spots = new java.util.HashMap<>();
        private int emptyLooks;

        @Override
        public void onEnter(CommanderBrain brain) {
            spots.clear();
            emptyLooks = 0;
            List<AbstractRecruitEntity> units = army.units();
            RecruitCommanderUtil.setRecruitsClearTargets(units);
            RecruitCommanderUtil.setRecruitsShields(units, false);
            RecruitCommanderUtil.setRecruitsMoveSpeed(units, 1.0F);
            march.halt(true);
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            boolean fight = lootReturnIdle ? enemyInSight() : contact();
            if (defend.isActive()) return null; // enemies in a claim of his side: he defends it
            if (fight || attacked()) {
                escortFight = lootReturnIdle;
                if (escortFight && escortState == null) escortState = State.IDLE;
                return Patrol.ENGAGE;
            }
            if (fsmTicks() >= LOOT_MAX_TICKS) return finish();
            // a new look every two seconds; the soldiers need that long to get somewhere anyway
            if (fsmTicks() % 40 != 0) return null;

            List<Entity> loot = findLoot();
            if (loot.isEmpty()) {
                emptyLooks++;
                if (emptyLooks >= LOOT_EMPTY_LOOKS && fsmTicks() >= LOOT_MIN_TICKS) return finish();
                return null;
            }
            emptyLooks = 0;
            assign(loot);
            return null;
        }

        @Override
        public void onExit(CommanderBrain brain) {
            spots.clear();
        }

        private List<Entity> findLoot() {
            List<Entity> loot = new ArrayList<>();
            if (!(leader.level() instanceof ServerLevel level)) return loot;
            net.minecraft.world.phys.AABB area = leader.getBoundingBox().inflate(LOOT_RADIUS, 8.0D, LOOT_RADIUS);
            if (RecruitsServerConfig.RecruitsFieldLooting.get() && com.talhanation.recruits.compat.corpse.LootableCorpses.isAnyCorpseModLoaded()) {
                for (Entity corpse : com.talhanation.recruits.compat.corpse.LootableCorpses.findCorpses(level, area)) {
                    net.minecraft.world.Container container = com.talhanation.recruits.compat.corpse.LootableCorpses.getContainer(corpse);
                    if (container != null && !container.isEmpty()) loot.add(corpse);
                }
            }
            for (net.minecraft.world.entity.item.ItemEntity item : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area,
                    item -> item.isAlive() && !item.hasPickUpDelay())) {
                if (wantedByAnyone(item)) loot.add(item);
            }
            return loot;
        }

        private boolean wantedByAnyone(net.minecraft.world.entity.item.ItemEntity item) {
            for (AbstractRecruitEntity recruit : army.units()) {
                if (recruit.wantsToPickUp(item.getItem())) return true;
            }
            return false;
        }

        /** Every spot gets its men, nearest first; who is left over waits where he stands. */
        private void assign(List<Entity> loot) {
            java.util.Map<Entity, Integer> taken = new java.util.HashMap<>();
            List<AbstractRecruitEntity> free = new ArrayList<>();
            for (AbstractRecruitEntity recruit : army.units()) {
                Entity spot = spots.get(recruit.getId());
                if (spot != null && spot.isAlive() && loot.contains(spot) && taken.getOrDefault(spot, 0) < capacity(spot)) {
                    taken.merge(spot, 1, Integer::sum);
                } else {
                    spots.remove(recruit.getId());
                    free.add(recruit);
                }
            }
            for (AbstractRecruitEntity recruit : free) {
                Entity best = null;
                double bestSqr = Double.MAX_VALUE;
                for (Entity spot : loot) {
                    if (taken.getOrDefault(spot, 0) >= capacity(spot)) continue;
                    if (spot instanceof net.minecraft.world.entity.item.ItemEntity item && !recruit.wantsToPickUp(item.getItem())) continue;
                    double distance = recruit.distanceToSqr(spot);
                    if (distance < bestSqr) {
                        bestSqr = distance;
                        best = spot;
                    }
                }
                if (best == null) continue;
                taken.merge(best, 1, Integer::sum);
                spots.put(recruit.getId(), best);
                recruit.setTarget(null);
                recruit.holdFormation = false;
                recruit.isInFormation = false;
                recruit.setHoldPos(best.position());
                if (recruit.getFollowState() != 3) recruit.setFollowState(3);
            }
        }

        private int capacity(Entity spot) {
            return spot instanceof net.minecraft.world.entity.item.ItemEntity ? 1 : LOOTERS_PER_CORPSE;
        }

        private Patrol finish() {
            if (lootReturnIdle) {
                lootReturnIdle = false;
                escortFight = false;
                publish(escortState != null ? escortState : State.IDLE);
                escortState = null;
                return Patrol.IDLE;
            }
            return Patrol.FORM_UP;
        }
    }

    private int fsmTicks() {
        return this.patrol.ticksInState();
    }

    /** Turns the patrol around. The way back to the first waypoint is an ordinary march, only nobody waits or fights. */
    private final class Retreat implements IState<CommanderBrain, Patrol> {
        @Override
        public void onEnter(CommanderBrain brain) {
            leader.retreating = true;
            leader.enemyArmy = null;
            leader.setTarget(null);

            Player owner = leader.getOwner();
            if (owner != null) owner.sendSystemMessage(leader.RETREATING());

            List<AbstractRecruitEntity> units = army.units();
            RecruitCommanderUtil.setRecruitsClearTargets(units);
            RecruitCommanderUtil.setRecruitsShields(units, false);

            // back to where he came from right away, not on to the next waypoint first
            if (leader.hasIndex() && leader.getWaypointIndex() > 0) {
                leader.decreaseIndex();
                leader.currentWaypoint = leader.WAYPOINTS.get(leader.getWaypointIndex());
            }
        }

        @Override
        public Patrol tick(CommanderBrain brain) {
            return Patrol.TO_WAYPOINT;
        }
    }

    ///////////////////////////////////HELPERS/////////////////////////////////////////

    /** No route (any more): the patrol is over. */
    private Patrol endPatrol() {
        this.publish(State.IDLE);
        return Patrol.IDLE;
    }

    private void ensureWaypoint() {
        if (this.leader.currentWaypoint == null && this.leader.hasIndex()) {
            this.leader.currentWaypoint = this.leader.WAYPOINTS.get(this.leader.getWaypointIndex());
        }
    }

    /**
     * On the patrol: enemies in sight. In a claim of his side they are fought as the defence of that claim (F10);
     * otherwise the army takes them on - not on a retreat and not when told to keep patrolling.
     * @return true: fight them as a field battle
     */
    private boolean contact() {
        if (this.leader.enemyArmy == null) return false;
        if (this.defendClaimOnContact(DefendMission.Resume.PATROL)) return false;
        return this.enemyInSight();
    }

    /**
     * Enemies were seen (see {@code CommanderEntity#checkForPotentialEnemies}) and the army takes them on.
     * Not on a retreat, not when told to keep patrolling, and not without an army: then every soldier just defends
     * himself. Keeping on patrolling the column holds its formation ("hold", see {@link #marchHolds}): it runs at
     * nobody, only who comes within reach is struck (F11).
     */
    private boolean enemyInSight() {
        if (this.leader.enemyArmy == null) return false;
        boolean keepPatrolling = this.leader.getEnemyAction() == AbstractLeaderEntity.EnemyAction.KEEP_PATROLLING.getIndex();
        boolean fights = !this.leader.retreating && !keepPatrolling
                && this.leader.army != null && this.leader.army.size() > 0;
        if (!fights || this.leader.enemyArmy.size() == 0) {
            this.leader.enemyArmy = null;
            return false;
        }
        return true;
    }

    /**
     * Resupply at the first waypoint, if the upkeep is near: when the last time is long enough ago, after a retreat,
     * or when the army is hurt or low on morale.
     */
    private boolean isResupplyDue() {
        // a container or an entity (a storage area of a claim, see useClaimUpkeep); at the first waypoint, or at
        // any while he is in a friendly claim that feeds him (see updateClaimUpkeep)
        if (this.leader.getWaypointIndex() != 0 && this.upkeepClaim == null) return false;
        if (!this.isUpkeepNear()) return false;
        return this.leader.getUpkeepWait() == 0 || this.leader.retreating
                || this.army.averageHealthShare() < 0.5D || this.army.isMoraleLow();
    }

    /** The marching column holds its formation: told to keep on patrolling, it runs at no enemy (F11). */
    public boolean marchHolds() {
        return !this.patrol.is(Patrol.IDLE)
                && this.leader.getEnemyAction() == AbstractLeaderEntity.EnemyAction.KEEP_PATROLLING.getIndex();
    }

    private boolean isUpkeepNear() {
        BlockPos pos = this.leader.getUpkeepPos();
        if (pos != null) return pos.distSqr(this.leader.getOnPos()) < UPKEEP_RANGE_SQR;

        // the upkeep can be an entity as well, e.g. a storage of Workers
        UUID id = this.leader.getUpkeepUUID();
        if (id == null || !(this.leader.level() instanceof ServerLevel level)) return false;
        Entity entity = level.getEntity(id);
        return entity != null && entity.distanceToSqr(this.leader) < UPKEEP_RANGE_SQR;
    }

    /** They keep their place in the formation and come back to it when they are done. */
    private void sendToUpkeep(List<AbstractRecruitEntity> recruits) {
        BlockPos pos = this.leader.getUpkeepPos();
        if (pos != null) {
            RecruitCommanderUtil.setRecruitsUpkeep(new ArrayList<>(recruits), pos, this.leader.getUpkeepUUID());
            return;
        }
        for (AbstractRecruitEntity recruit : recruits) {
            recruit.setUpkeepTimer(0);
            recruit.setTarget(null);
            recruit.forcedUpkeep = true;
        }
    }

    /**
     * A message to the owner, if he is online and in this dimension.
     * @param always   false: not when he turned the reports of this commander off
     * @param fallback the English text, shown when the language file has no entry for the key
     */
    public void tell(boolean always, String key, String fallback, Object... args) {
        Player owner = this.leader.getOwner();
        if (owner == null) return;
        if (!always && AbstractLeaderEntity.InfoMode.fromIndex(this.leader.getInfoMode()) == AbstractLeaderEntity.InfoMode.NONE) return;
        owner.sendSystemMessage(Component.translatableWithFallback(key, fallback, args));
    }

    ///////////////////////////////////STATUS/////////////////////////////////////////

    /** Everything the status tab shows. Built when the owner asks, once a second at most. */
    public CompoundTag status() {
        CompoundTag tag = new CompoundTag();
        if (this.defend.isActive()) {
            tag.putString("Mission", "defend");
            this.defend.writeStatus(tag);
        } else if (this.siege.isActive()) {
            tag.putString("Mission", "siege");
            this.siege.writeStatus(tag);
        } else {
            tag.putString("Mission", this.patrol.is(Patrol.IDLE) ? "none" : "patrol");
            tag.putString("Phase", this.patrol.is(Patrol.IDLE) ? "" : this.patrol.get().name());
            if (!this.patrol.is(Patrol.IDLE)) {
                tag.putInt("Waypoint", this.leader.getWaypointIndex());
                tag.putInt("Waypoints", this.leader.WAYPOINTS.size());
            }
        }
        tag.putString("March", this.march.getPhase().name());
        if (this.battle.isRunning()) {
            tag.putBoolean("Fighting", true);
            tag.putString("Battle", this.battle.getPhase().name());
            tag.putDouble("Ratio", Math.min(99.0D, this.battle.getRatio()));
        }
        tag.putInt("Present", this.army.presentCount());
        tag.putInt("Size", this.army.size());
        tag.putInt("Morale", (int) Math.round(this.army.averageMorale()));
        tag.putInt("LowMorale", (int) Math.round(this.army.shareBelowMorale(20.0F) * 100.0D));
        tag.putInt("Risk", this.getRisk().ordinal());
        return tag;
    }

    ///////////////////////////////////DATA/////////////////////////////////////////

    public void save(CompoundTag nbt) {
        CompoundTag tag = new CompoundTag();
        if (this.risk != null) tag.putInt("Risk", this.risk.ordinal());
        this.defend.save(tag);
        this.siege.save(tag);
        this.army.save(tag);
        nbt.put("CommanderBrain", tag);
    }

    public void load(CompoundTag nbt) {
        if (!nbt.contains("CommanderBrain")) return;
        CompoundTag tag = nbt.getCompound("CommanderBrain");
        this.risk = tag.contains("Risk") ? CommanderRisk.fromIndex(tag.getInt("Risk")) : null;
        this.leader.setDefending(this.defend.load(tag));
        if (!this.defend.isActive()) this.siege.load(tag);
        this.army.load(tag);
    }
}
