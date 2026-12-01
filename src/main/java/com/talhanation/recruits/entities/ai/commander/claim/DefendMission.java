package com.talhanation.recruits.entities.ai.commander.claim;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.IHasTargetPriority;
import com.talhanation.recruits.entities.SiegeEngineerEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.battle.ArmyRole;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderBattle;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.entities.ai.commander.battle.EnemyPicture;
import com.talhanation.recruits.entities.ai.commander.battle.ForceEstimator;
import com.talhanation.recruits.entities.ai.commander.battle.TargetAssigner;
import com.talhanation.recruits.entities.ai.commander.fsm.IState;
import com.talhanation.recruits.entities.ai.commander.fsm.StateMachine;
import com.talhanation.recruits.util.ClaimUtil;
import com.talhanation.recruits.util.FormationUtils;
import com.talhanation.recruits.util.RecruitCommanderUtil;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Mission "defend claim": at any cost.
 * <p>
 * The rule of the siege it is built on (see {@code ClaimEvents#tickActiveSieges}): the number of defenders does
 * not slow a siege down. It only ends when fewer attackers than the threshold stand in the claim at a siege tick.
 * So attackers <b>in</b> the claim always come first.
 * <pre>
 * VALIDATE --> MARCH --> SURVEY --> DEPLOY --> GUARD
 *                 \_ enemy on the way: ROAD_FIGHT, then on
 * GUARD ---- enemy in the claim -----> INTERCEPT ------ won -------> RECOVER --> DEPLOY
 * GUARD ---- the claim is besieged --> COUNTER_SIEGE -- siege over -> RECOVER
 * INTERCEPT, COUNTER_SIEGE -- hopeless for 10 s --> LAST_STAND -- better or enemy gone --> back / RECOVER
 * </pre>
 * Nobody leaves the claim: enemies outside are left to the archers, who strays out is called back. Enemies climbing
 * the wall on ladders are awaited on top of the wall. The only ones who ever ride out are the riders, against an
 * enemy battery that is hardly guarded. Defending together with a governor or allies, the commander fills the
 * places they leave thin.
 * There is no withdrawal, and the commander does not fall back when he is wounded: he stays until he dies.
 * Low morale does not make the army wait, it only counts in the ratio of strength.
 * <p>
 * Enemies already at the claim when the mission starts are intercepted at once, before the march to the core and
 * the survey. Started because a patrol or a freely wandering commander met enemies in a claim of his side
 * ({@link Resume}), the mission ends once the attack is repulsed and he goes on as before.
 */
public final class DefendMission {
    public enum Phase { IDLE, VALIDATE, MARCH, ROAD_FIGHT, SURVEY, DEPLOY, GUARD, INTERCEPT, COUNTER_SIEGE, LAST_STAND, RECOVER }

    private static final int LOOK_INTERVAL = 40;
    private static final int VALIDATE_INTERVAL = 200;
    /** Enemies this many chunks around the claim are watched: the archers shoot at them, nobody goes out. */
    private static final int GUARD_CHUNKS = 2;
    /** Inside this many chunks around the claim enemies count for the last stand. */
    private static final int ZONE_CHUNKS = 1;
    /** This many soldiers search out each attacker hidden in the claim. */
    private static final int HUNTERS_PER_HIDDEN = 2;
    /** This many soldiers wait on top of the wall where a ladder stands ... */
    private static final int LADDER_GUARDS = 3;
    /** ... until nobody climbed it for this long (ticks). */
    private static final int LADDER_FORGET_TICKS = 30 * 20;
    /** A soldier who strayed out of the claim goes back this far inside (blocks). */
    private static final double INSIDE_MARGIN = 3.0D;
    /** Archers stand on high spots up to this far from where the attack is expected (blocks, squared). */
    private static final double ARCHER_SPOT_RANGE_SQR = 32.0D * 32.0D;
    /** At most this share of the soldiers on foot guard gates and holes, the rest is the reserve in the core. */
    private static final double OPENING_SHARE = 0.7D;
    /** Soldiers per opening: at least, at most. */
    private static final int OPENING_MIN = 2;
    private static final int OPENING_MAX = 6;
    /** A gate gets more: there is room, and whoever comes in is received there at once. */
    private static final int GATE_MAX = 10;
    /** The group at a gate stands this far inside it (blocks). */
    private static final double GATE_INSIDE = 2.0D;
    /** Defenders of others (a governor, allies) this close to a gate, hole or high spot count as standing there (blocks). */
    private static final double COVERED_RANGE = 8.0D;
    /** Hopeless this long, the army falls back into the core. */
    private static final int HOPELESS_TICKS = 10 * 20;
    /** In the last stand, enemies this close to the core are fought (blocks, squared). */
    private static final double LAST_STAND_REACH_SQR = 24.0D * 24.0D;
    /** The cavalry rides out against a battery only with this many riders ... */
    private static final int SALLY_MIN_RIDERS = 3;
    /** ... when the battery has at most this many guards besides its engineers ... */
    private static final int SALLY_MAX_GUARDS = 2;
    /** ... and the riders are this much stronger than the battery and its guard: success is likely. */
    private static final double SALLY_RATIO = 1.25D;
    /** Guards of an enemy battery stand this close to it (blocks, squared). */
    private static final double BATTERY_GUARD_SQR = 16.0D * 16.0D;
    /** Batteries are looked for this far around the claim (blocks). */
    private static final double BATTERY_RANGE = 96.0D;

    private final CommanderBrain brain;
    private final CommanderEntity leader;
    private final StateMachine<DefendMission, Phase> fsm;

    @Nullable
    private UUID claimId;
    @Nullable
    private ClaimScout scout;
    /** Where the last attack came from, level, seen from the core. */
    @Nullable
    private Vec3 lastContact;
    /** What the commander did before, see {@link #start}. */
    public enum Resume {
        /** An order of the owner: defended until told otherwise. */
        NONE,
        /** Met on a patrol: defended until the attack is repulsed, then the patrol goes on. */
        PATROL,
        /** Met while wandering freely: defended until the attack is repulsed, then he wanders on. */
        WANDER
    }

    private Resume resume = Resume.NONE;
    /** The claim was surveyed (gates, holes, high spots) since the mission started. */
    private boolean surveyed;
    private boolean sallying;
    /** Top of the wall at a ladder enemies climb -> game time it was last climbed. */
    private final java.util.Map<BlockPos, Long> ladders = new java.util.HashMap<>();
    /** Soldier -> attacker hidden in the claim (house, cave, tunnel) he searches for, see {@link #huntHidden}. */
    private final java.util.Map<UUID, LivingEntity> hunters = new java.util.HashMap<>();
    /** Soldier -> top of the wall at the ladder he waits at. */
    private final java.util.Map<UUID, BlockPos> ladderGuards = new java.util.HashMap<>();
    private boolean marchStarted;
    /** Tell the owner that the mission begins: on his order, not every time the commander is loaded. */
    private boolean announce;
    private int lookTicks;
    private int validateTicks;
    private int hopelessTicks;

    public DefendMission(CommanderBrain brain, CommanderEntity leader) {
        this.brain = brain;
        this.leader = leader;
        this.fsm = new StateMachine<>(Phase.class, this, Phase.IDLE);
        this.fsm.add(Phase.IDLE, mission -> null);
        this.fsm.add(Phase.VALIDATE, new Validate());
        this.fsm.add(Phase.MARCH, new March());
        this.fsm.add(Phase.ROAD_FIGHT, new RoadFight());
        this.fsm.add(Phase.SURVEY, new Survey());
        this.fsm.add(Phase.DEPLOY, new Deploy());
        this.fsm.add(Phase.GUARD, new Guard());
        this.fsm.add(Phase.INTERCEPT, new Intercept());
        this.fsm.add(Phase.COUNTER_SIEGE, new CounterSiege());
        this.fsm.add(Phase.LAST_STAND, new LastStand());
        this.fsm.add(Phase.RECOVER, new Recover());
        this.fsm.onChange((from, to) -> {
            if (to != Phase.IDLE) brain.reportState("defend", to, "");
        });
    }

    ///////////////////////////////////CONTROL/////////////////////////////////////////

    /**
     * @param resume NONE: an order of the owner, defend it until told otherwise. PATROL, WANDER: enemies were met in
     *               this claim on the way - defend it until the attack is repulsed, then go on with that.
     */
    public void start(RecruitsClaim claim, Resume resume) {
        this.claimId = claim.getUUID();
        this.resume = resume;
        this.surveyed = false;
        this.scout = null;
        this.lastContact = null;
        this.sallying = false;
        this.ladders.clear();
        this.ladderGuards.clear();
        this.announce = true;
        this.fsm.set(Phase.IDLE);
        this.fsm.force(Phase.VALIDATE);
    }

    /** Ends the mission. The soldiers keep the place they have. */
    public void stop() {
        if (this.brain.battle.isRunning()) this.brain.battle.stop();
        RecruitCommanderUtil.setRecruitsShields(this.brain.army.units(), false);
        this.claimId = null;
        this.scout = null;
        this.fsm.force(Phase.IDLE);
    }

    /**
     * On the way to the claim, formed up: the army may go on as a simulated journey to its core, like a patrol.
     * Arrived out of sight of every player it waits there out of the world until the area is loaded.
     */
    @Nullable
    public BlockPos travelTarget() {
        return this.fsm.is(Phase.MARCH) && this.marchStarted && this.scout != null ? this.scout.getCore() : null;
    }

    public boolean isActive() {
        return !this.fsm.is(Phase.IDLE);
    }

    public Phase getPhase() {
        return this.fsm.get();
    }

    @Nullable
    public UUID getClaimId() {
        return this.claimId;
    }

    public void tick() {
        if (!this.isActive()) return;
        this.lookTicks += CommanderBrain.INTERVAL;
        this.validateTicks += CommanderBrain.INTERVAL;
        if (this.validateTicks >= VALIDATE_INTERVAL && !this.fsm.is(Phase.VALIDATE)) {
            this.validateTicks = 0;
            if (this.claim() == null) {
                this.endBecauseLost();
                return;
            }
        }
        this.fsm.tick(CommanderBrain.INTERVAL);
    }

    /** Every {@link #LOOK_INTERVAL} ticks the mission looks around; in between it only keeps going. */
    private boolean timeToLook() {
        if (this.lookTicks < LOOK_INTERVAL) return false;
        this.lookTicks = 0;
        return true;
    }

    /** The claim, as long as it still exists and still may be defended by the commander. */
    @Nullable
    private RecruitsClaim claim() {
        if (this.claimId == null || ClaimEvents.recruitsClaimManager == null) return null;
        RecruitsClaim claim = ClaimEvents.recruitsClaimManager.getClaim(this.claimId);
        if (claim == null || claim.isRemoved || !ClaimScout.mayDefend(this.leader.getTeam(), claim)) return null;
        return claim;
    }

    /**
     * The claim is no longer ours to defend. Taken by the enemy while the commander is still in it with enough men
     * to start a siege: he takes it back at once. Otherwise he stops.
     */
    private void endBecauseLost() {
        RecruitsClaim claim = this.claimId == null || ClaimEvents.recruitsClaimManager == null ? null
                : ClaimEvents.recruitsClaimManager.getClaim(this.claimId);
        boolean inside = this.scout != null && this.scout.contains(this.leader.position());
        boolean enough = this.brain.army.presentCount() + 1 >= com.talhanation.recruits.config.RecruitsServerConfig.SiegeClaimsRecruitsAmount.get();
        if (claim != null && !claim.isRemoved && inside && enough && SiegeMission.checkRules(this.leader, claim) == null) {
            this.brain.tell(true, "chat.recruits.text.commander_defend_retake",
                    "%s: %s has fallen - we are still inside and take it back.", this.name(), claim.getName());
            this.brain.retake(claim);
            return;
        }
        this.brain.tell(true, "chat.recruits.text.commander_defend_lost",
                "%s: The claim is no longer ours to defend. I stop here.", this.name());
        this.brain.stopDefend();
    }

    private String name() {
        return this.leader.getName().getString();
    }

    private String claimName() {
        return this.scout != null ? this.scout.getClaim().getName() : "?";
    }

    private CommanderRisk risk() {
        return this.brain.getRisk();
    }

    ///////////////////////////////////STATES/////////////////////////////////////////

    private final class Validate implements IState<DefendMission, Phase> {
        @Override
        public Phase tick(DefendMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null) {
                brain.tell(true, "chat.recruits.text.commander_defend_invalid",
                        "%s: I can only defend a claim of my faction or of an ally.", name());
                brain.stopDefend();
                return null;
            }
            if (scout == null || scout.getClaim() != claim) scout = new ClaimScout(claim);
            if (announce) {
                announce = false;
                brain.tell(false, "chat.recruits.text.commander_defend_start",
                        "%s: We defend %s.", name(), claim.getName());
            }

            // the attack is under way: at them at once, the march to the core and the survey wait
            if (!brain.army.units().isEmpty()) {
                if (claim.isUnderSiege) return Phase.COUNTER_SIEGE;
                // only in the claim: outside nobody goes out to them
                List<LivingEntity> enemies = enemiesNear(0);
                if (!enemies.isEmpty()) {
                    lastContact = direction(EnemyPicture.center(enemies, leader.position()));
                    return Phase.INTERCEPT;
                }
            }
            if (resume != Resume.NONE) return Phase.RECOVER; // nobody here (any more): go on as before

            Vec3 core = Vec3.atBottomCenterOf(scout.getCore());
            boolean there = scout.contains(leader.position()) && leader.position().distanceTo(core) < 24.0D;
            return there ? Phase.SURVEY : Phase.MARCH;
        }
    }

    /** To the core of the claim, like a patrol to its waypoint. */
    private final class March implements IState<DefendMission, Phase> {
        @Override
        public void onEnter(DefendMission mission) {
            if (scout == null) return;
            leader.currentWaypoint = scout.getCore();
            marchStarted = false;
            brain.march.formUp(60 * 20, true);
        }

        @Override
        public Phase tick(DefendMission mission) {
            if (scout == null) return Phase.VALIDATE;
            if (leader.enemyArmy != null && !brain.army.units().isEmpty()) return Phase.ROAD_FIGHT;

            if (!marchStarted && brain.march.isFormed()) {
                marchStarted = true;
                brain.march.start();
            }
            if (marchStarted && brain.march.isHalted() && !brain.march.hasArrived()) brain.march.start();

            Vec3 core = Vec3.atBottomCenterOf(scout.getCore());
            boolean there = brain.march.hasArrived() || (scout.contains(leader.position()) && leader.position().distanceTo(core) < 16.0D);
            return there ? Phase.SURVEY : null;
        }

        @Override
        public void onExit(DefendMission mission) {
            brain.march.halt(false);
        }
    }

    /** Attacked on the way: an ordinary battle, then on to the claim. */
    private final class RoadFight implements IState<DefendMission, Phase> {
        @Override
        public void onEnter(DefendMission mission) {
            brain.battle.start(risk(), false, true, null);
        }

        @Override
        public Phase tick(DefendMission mission) {
            brain.battle.tick();
            if (brain.battle.result() == CommanderBattle.Result.RUNNING) return null;
            leader.enemyArmy = null;
            RecruitCommanderUtil.setRecruitsShields(brain.army.units(), false);
            return Phase.MARCH;
        }

        @Override
        public void onExit(DefendMission mission) {
            if (brain.battle.isRunning()) brain.battle.stop();
        }
    }

    private final class Survey implements IState<DefendMission, Phase> {
        @Override
        public Phase tick(DefendMission mission) {
            if (scout == null || !(leader.level() instanceof ServerLevel level)) return Phase.VALIDATE;
            scout.survey(level);
            surveyed = true;
            return Phase.DEPLOY;
        }
    }

    /**
     * Archers on the high spots on the side the attack is expected from, the soldiers on foot as a reserve in the
     * core, the cavalry next to it as a quick force, the engineers inside the wall.
     */
    private final class Deploy implements IState<DefendMission, Phase> {
        @Override
        public void onEnter(DefendMission mission) {
            deploy();
        }

        @Override
        public Phase tick(DefendMission mission) {
            return Phase.GUARD;
        }
    }

    private final class Guard implements IState<DefendMission, Phase> {
        @Override
        public Phase tick(DefendMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null || scout == null) return null; // the check in tick() ends the mission
            if (claim.isUnderSiege) return Phase.COUNTER_SIEGE;
            if (!timeToLook()) return null;
            if (leader.level() instanceof ServerLevel level && manLadders(level, claim)) deploy(); // ladders gone: back to the posts
            keepInside();
            // in the claim: at them; outside: only the archers shoot, nobody goes out to them
            List<LivingEntity> inside = enemiesNear(0);
            if (!inside.isEmpty()) {
                lastContact = direction(EnemyPicture.center(inside, leader.position()));
                return Phase.INTERCEPT;
            }
            List<LivingEntity> outside = enemiesNear(GUARD_CHUNKS);
            if (!outside.isEmpty()) {
                lastContact = direction(EnemyPicture.center(outside, leader.position()));
                TargetAssigner.assign(shooters(), outside, false);
            }
            return null;
        }
    }

    /** A battle against the enemies in the claim; nobody leaves it, nobody withdraws. */
    private final class Intercept implements IState<DefendMission, Phase> {
        @Override
        public void onEnter(DefendMission mission) {
            hopelessTicks = 0;
            ClaimScout zone = scout;
            // the battle sees what the guard that started it saw: the enemies in the claim
            brain.battle.start(risk(), false, false, pos -> zone != null && zone.contains(pos));
            brain.battle.setDetached(ladderGuards.keySet());
        }

        @Override
        public Phase tick(DefendMission mission) {
            RecruitsClaim claim = claim();
            if (claim != null && claim.isUnderSiege) return Phase.COUNTER_SIEGE;
            if (claim != null && timeToLook() && leader.level() instanceof ServerLevel level) {
                manLadders(level, claim);
                brain.battle.setDetached(ladderGuards.keySet());
                keepInside();
            }
            brain.battle.tick();
            if (brain.battle.result() != CommanderBattle.Result.RUNNING) return Phase.RECOVER;
            if (lookTicks == 0) shootOutside();

            if (brain.battle.getRatio() < risk().withdrawBelow) hopelessTicks += CommanderBrain.INTERVAL;
            else hopelessTicks = 0;
            return hopelessTicks >= HOPELESS_TICKS ? Phase.LAST_STAND : null;
        }

        @Override
        public void onExit(DefendMission mission) {
            if (brain.battle.isRunning()) brain.battle.stop();
        }
    }

    /**
     * Everything on the attackers in the claim: each one of them killed brings the siege closer to its end.
     * The archers stay where they stand and shoot, all others are free.
     */
    private final class CounterSiege implements IState<DefendMission, Phase> {
        @Override
        public void onEnter(DefendMission mission) {
            hopelessTicks = 0;
            sallying = false;
            brain.tell(true, "chat.recruits.text.commander_defend_siege",
                    "%s: %s is under siege. We fight the attackers in the claim.", name(), claimName());
            for (AbstractRecruitEntity recruit : brain.army.units()) {
                recruit.setShouldBlock(false);
                ArmyRole role = ArmyRole.of(recruit);
                if (role == ArmyRole.RANGED || role == ArmyRole.SIEGE || role == ArmyRole.SUPPORT) continue;
                free(recruit);
            }
            lookTicks = LOOK_INTERVAL; // look at once
        }

        @Override
        public Phase tick(DefendMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null || !(leader.level() instanceof ServerLevel level)) return null;
            if (!timeToLook()) return null;

            List<LivingEntity> attackers = ClaimUtil.getLivingEntitiesInClaim(level, claim,
                    entity -> entity.isAlive() && ClaimScout.isAttacker(entity, claim));
            if (attackers.isEmpty()) return claim.isUnderSiege ? null : Phase.RECOVER;

            manLadders(level, claim);
            List<AbstractRecruitEntity> fighters = fighters();
            List<AbstractRecruitEntity> riders = sally(level, claim, fighters);
            fighters.removeAll(riders);
            fighters.removeIf(recruit -> ladderGuards.containsKey(recruit.getUUID()));
            huntHidden(attackers);
            fighters.removeIf(recruit -> hunters.containsKey(recruit.getUUID()));
            keepInside();
            TargetAssigner.assign(fighters, attackers, false);
            shootOutside();
            setEngineerPriority(attackers);

            return hopeless(attackers) ? Phase.LAST_STAND : null;
        }

        @Override
        public void onExit(DefendMission mission) {
            sallying = false;
            hunters.clear();
        }
    }

    /** Back into the core, a ring around it, nobody gives way any further. */
    private final class LastStand implements IState<DefendMission, Phase> {
        @Override
        public void onEnter(DefendMission mission) {
            brain.tell(true, "chat.recruits.text.commander_defend_last_stand",
                    "%s: The enemy is too strong. We hold the core of %s to the last man.", name(), claimName());
            if (scout != null) ring(brain.army.units(), Vec3.atBottomCenterOf(scout.getCore()));
            lookTicks = LOOK_INTERVAL;
            hopelessTicks = 0;
        }

        @Override
        public Phase tick(DefendMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null || scout == null || !timeToLook()) return null;

            List<LivingEntity> enemies = enemiesNear(ZONE_CHUNKS);
            if (enemies.isEmpty() && !claim.isUnderSiege) return Phase.RECOVER;

            Vec3 core = Vec3.atBottomCenterOf(scout.getCore());
            List<LivingEntity> close = new ArrayList<>();
            for (LivingEntity enemy : enemies) {
                if (enemy.position().distanceToSqr(core) <= LAST_STAND_REACH_SQR) close.add(enemy);
            }
            TargetAssigner.assign(fighters(), close, false);
            keepInside();
            // better again: back out of the core
            List<LivingEntity> own = new ArrayList<>(brain.army.units());
            own.add(leader);
            if (!enemies.isEmpty() && ForceEstimator.ratio(own, enemies) >= 1.0D) {
                return claim.isUnderSiege ? Phase.COUNTER_SIEGE : Phase.INTERCEPT;
            }
            return null;
        }

        @Override
        public int minDwellTicks() {
            return 200;
        }
    }

    private final class Recover implements IState<DefendMission, Phase> {
        @Override
        public Phase tick(DefendMission mission) {
            List<AbstractRecruitEntity> units = brain.army.units();
            RecruitCommanderUtil.setRecruitsClearTargets(units);
            for (AbstractRecruitEntity recruit : units) {
                recruit.setShouldBlock(false);
                recruit.holdFormation = false;
            }
            leader.enemyArmy = null;
            brain.tell(false, "chat.recruits.text.commander_defend_repulsed",
                    "%s: The attack on %s is repulsed.", name(), claimName());
            if (resume != Resume.NONE) {
                brain.endDefendUntilRepulsed(resume);
                return null;
            }
            // intercepted at once on arrival: the survey is still to do
            return surveyed ? Phase.DEPLOY : Phase.MARCH;
        }
    }

    ///////////////////////////////////DEPLOYMENT/////////////////////////////////////////

    private void deploy() {
        if (this.scout == null) return;
        // who waits on the wall at a ladder stays there
        List<AbstractRecruitEntity> units = new ArrayList<>(this.brain.army.units());
        units.removeIf(recruit -> this.ladderGuards.containsKey(recruit.getUUID()));
        Vec3 core = Vec3.atBottomCenterOf(this.scout.getCore());

        List<AbstractRecruitEntity> ranged = new ArrayList<>();
        List<AbstractRecruitEntity> foot = new ArrayList<>();
        List<AbstractRecruitEntity> riders = new ArrayList<>();
        List<AbstractRecruitEntity> engineers = new ArrayList<>();
        for (AbstractRecruitEntity recruit : units) {
            recruit.setShouldBlock(false);
            switch (ArmyRole.of(recruit)) {
                case RANGED -> ranged.add(recruit);
                case CAVALRY, HORSE_ARCHER -> riders.add(recruit);
                case SIEGE -> engineers.add(recruit);
                default -> foot.add(recruit);
            }
        }

        Vec3 side = this.lastContact != null ? this.lastContact : this.scout.likelyAttackSide();
        List<AbstractRecruitEntity> friends = this.otherDefenders();
        Vec3 look = side != null ? side : Vec3.directionFromRotation(0.0F, this.leader.getYRot());

        // archers: the high spots toward the attack, the rest in a row inside the border there
        if (!ranged.isEmpty()) {
            List<BlockPos> spots = new ArrayList<>(this.scout.getHighSpots());
            // a governor or allies already stand there: the high spots where they are fewest first
            spots.sort(Comparator.comparingInt(spot -> covered(friends, Vec3.atBottomCenterOf(spot))));
            if (side != null) {
                BlockPos border = this.scout.borderToward(side);
                spots.removeIf(spot -> spot.distSqr(border) > ARCHER_SPOT_RANGE_SQR);
                spots.sort(Comparator.comparingInt((BlockPos spot) -> covered(friends, Vec3.atBottomCenterOf(spot)))
                        .thenComparingDouble(spot -> spot.distSqr(border)));
            }
            List<AbstractRecruitEntity> rest = new ArrayList<>();
            for (int i = 0; i < ranged.size(); i++) {
                // without an expected side (and nobody else there) the archers are spread over all high spots
                boolean spread = side == null && friends.isEmpty();
                int index = !spread ? i : (spots.isEmpty() ? -1 : (int) ((long) i * spots.size() / ranged.size()));
                if (index >= 0 && index < spots.size()) place(ranged.get(i), Vec3.atBottomCenterOf(spots.get(index)));
                else rest.add(ranged.get(i));
            }
            if (!rest.isEmpty()) {
                Vec3 row = side != null
                        ? Vec3.atBottomCenterOf(this.scout.borderToward(side)).subtract(side.scale(4.0D))
                        : core.add(look.scale(10.0D));
                FormationUtils.lineFormation(look, rest, row, Math.max(6, rest.size()), 1.75D, true);
            }
        }

        // gates and holes in the wall: a few soldiers on foot each, the shields first; the rest is the reserve
        List<AbstractRecruitEntity> reserve = this.guardOpenings(foot, side, friends);

        // the reserve in the core, the riders next to it
        if (!reserve.isEmpty()) FormationUtils.squareFormation(look, reserve, core, 2.0D, false);
        if (!riders.isEmpty()) {
            Vec3 left = new Vec3(-look.z, 0.0D, look.x);
            FormationUtils.squareFormation(look, riders, core.add(left.scale(10.0D)), 2.5D, false);
        }
        // the engineers inside the wall, toward the attack
        if (!engineers.isEmpty()) {
            Vec3 battery = side != null
                    ? Vec3.atBottomCenterOf(this.scout.borderToward(side)).subtract(side.scale(12.0D))
                    : core.subtract(look.scale(6.0D));
            FormationUtils.lineFormation(look, engineers, battery, Math.max(3, engineers.size()), 6.0D, true);
        }

        for (AbstractRecruitEntity recruit : units) recruit.moveSpeed = 1.0F;
        this.keepDry(units);
        place(this.leader, core);
    }

    /** How far a place may move to dry ground (blocks). */
    private static final int DRY_SEARCH = 10;

    /** The formations do not know the water: whoever got a place in it gets the nearest dry ground instead. */
    private void keepDry(List<AbstractRecruitEntity> units) {
        for (AbstractRecruitEntity recruit : units) {
            Vec3 hold = recruit.getHoldPos();
            if (hold == null) continue;
            BlockPos spot = BlockPos.containing(hold.x, hold.y, hold.z);
            if (!ClaimScout.isWet(recruit.level(), spot)) continue;
            recruit.setHoldPos(Vec3.atBottomCenterOf(ClaimScout.dryGround(recruit.level(), spot, DRY_SEARCH)));
        }
    }

    /**
     * Where one gets in - gates and holes in the wall - soldiers stand facing out. At a gate a bigger group stands a
     * little inside it: there is room, and whoever comes through is received at once. Where a governor or allies
     * already stand, fewer are needed; the thinnest places come first, then toward the expected attack (otherwise
     * gates, then the widest).
     * @return the soldiers left for the reserve
     */
    private List<AbstractRecruitEntity> guardOpenings(List<AbstractRecruitEntity> foot, @Nullable Vec3 side,
                                                      List<AbstractRecruitEntity> friends) {
        if (this.scout == null || foot.isEmpty() || this.scout.getOpenings().isEmpty()) return foot;
        List<ClaimScout.Opening> openings = new ArrayList<>(this.scout.getOpenings());
        Comparator<ClaimScout.Opening> order = Comparator.comparingInt(opening -> covered(friends, opening.spot()));
        if (side != null) {
            Vec3 border = Vec3.atBottomCenterOf(this.scout.borderToward(side));
            order = order.thenComparingDouble(opening -> opening.spot().distanceToSqr(border));
        } else {
            order = order.thenComparing((ClaimScout.Opening opening) -> !opening.gate())
                    .thenComparing(Comparator.comparingInt((ClaimScout.Opening opening) -> opening.width()).reversed());
        }
        openings.sort(order);

        List<AbstractRecruitEntity> pool = new ArrayList<>(foot);
        pool.sort(Comparator.comparingInt(recruit -> ArmyRole.of(recruit) == ArmyRole.SHIELD ? 0 : 1));
        int budget = (int) Math.floor(foot.size() * OPENING_SHARE);

        for (ClaimScout.Opening opening : openings) {
            int max = opening.gate() ? GATE_MAX : OPENING_MAX;
            int wanted = Math.max(OPENING_MIN, Math.min(max, opening.gate() ? opening.width() * 2 : (opening.width() + 1) / 2));
            // who of the others stands there already counts
            wanted -= covered(friends, opening.spot());
            if (wanted < OPENING_MIN) continue;
            int count = Math.min(wanted, Math.min(budget, pool.size()));
            if (count < OPENING_MIN) break;
            List<AbstractRecruitEntity> guards = new ArrayList<>(pool.subList(0, count));
            pool.subList(0, count).clear();
            budget -= count;
            Vec3 out = opening.inward().scale(-1.0D);
            if (opening.gate()) {
                // a block a little inside the gate, as wide as the gate, the shields in front
                int width = Math.max(2, Math.min(count, opening.width()));
                Vec3 front = opening.spot().add(opening.inward().scale(GATE_INSIDE));
                FormationUtils.lineFormation(out, guards, front, width, 1.5D, true);
            } else {
                FormationUtils.lineFormation(out, guards, opening.spot(), count, 1.5D, true);
            }
        }
        return pool;
    }

    /** One soldier on one spot - never in the water: then the nearest dry ground. */
    private void place(AbstractRecruitEntity recruit, Vec3 spot) {
        BlockPos ground = FormationUtils.getPositionOrSurface(recruit.level(), BlockPos.containing(spot.x, spot.y, spot.z));
        ground = ClaimScout.dryGround(recruit.level(), ground, DRY_SEARCH);
        recruit.setHoldPos(Vec3.atBottomCenterOf(ground));
        recruit.setFollowState(3);
        recruit.isInFormation = true;
        recruit.holdFormation = false;
    }

    /** A ring around the core. They fight what comes within reach of their place, no further. */
    private void ring(List<AbstractRecruitEntity> units, Vec3 center) {
        if (units.isEmpty()) return;
        double radius = Math.max(4.0D, 2.5D * units.size() / (2.0D * Math.PI));
        for (int i = 0; i < units.size(); i++) {
            double angle = 2.0D * Math.PI * i / units.size();
            AbstractRecruitEntity recruit = units.get(i);
            this.place(recruit, center.add(Math.cos(angle) * radius, 0.0D, Math.sin(angle) * radius));
            recruit.setShouldBlock(ArmyRole.of(recruit) == ArmyRole.SHIELD);
        }
        this.place(this.leader, center);
    }

    /** Free to fight wherever the enemy is. */
    private static void free(AbstractRecruitEntity recruit) {
        recruit.holdFormation = false;
        recruit.isInFormation = false;
        recruit.setFollowState(0);
        recruit.moveSpeed = 1.0F;
    }

    ///////////////////////////////////HELPERS/////////////////////////////////////////

    /** Enemies the commander or his soldiers can see, in the claim or up to this many chunks around it. */
    private List<LivingEntity> enemiesNear(int chunksAround) {
        List<LivingEntity> found = new ArrayList<>();
        RecruitsClaim claim = this.claim();
        if (claim == null || this.scout == null || !(this.leader.level() instanceof ServerLevel level)) return found;

        AABB area = this.claimBox(claim, chunksAround * 16 + 8);
        List<AbstractRecruitEntity> own = this.brain.army.units();
        for (LivingEntity candidate : level.getEntitiesOfClass(LivingEntity.class, area, LivingEntity::isAlive)) {
            if (candidate == this.leader || !this.leader.shouldAttack(candidate)) continue;
            if (!this.scout.isNear(candidate.position(), chunksAround)) continue;
            if (EnemyPicture.isSeen(this.leader, own, candidate)) found.add(candidate);
        }
        return found;
    }

    private AABB claimBox(RecruitsClaim claim, double margin) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            minX = Math.min(minX, chunk.getMinBlockX());
            minZ = Math.min(minZ, chunk.getMinBlockZ());
            maxX = Math.max(maxX, chunk.getMaxBlockX() + 1);
            maxZ = Math.max(maxZ, chunk.getMaxBlockZ() + 1);
        }
        double y = this.leader.getY();
        return new AABB(minX - margin, y - 48.0D, minZ - margin, maxX + margin, y + 48.0D, maxZ + margin);
    }

    /**
     * The archers also shoot at enemies outside the claim, as far as they reach - who has no enemy in the claim takes
     * one outside. They shoot from where they stand, nobody goes out.
     */
    private void shootOutside() {
        List<AbstractRecruitEntity> idle = new ArrayList<>();
        for (AbstractRecruitEntity shooter : this.shooters()) {
            LivingEntity target = shooter.getTarget();
            if (target == null || !target.isAlive()) idle.add(shooter);
        }
        if (idle.isEmpty()) return;
        List<LivingEntity> outside = this.enemiesNear(GUARD_CHUNKS);
        if (this.scout != null) outside.removeIf(enemy -> this.scout.contains(enemy.position()));
        if (!outside.isEmpty()) TargetAssigner.assign(idle, outside, false);
    }

    /**
     * Who else defends the claim: soldiers of its faction or an ally that are not in this army - the garrison of a
     * governor, the men of another commander.
     */
    private List<AbstractRecruitEntity> otherDefenders() {
        List<AbstractRecruitEntity> found = new ArrayList<>();
        RecruitsClaim claim = this.claim();
        if (claim == null || this.scout == null || !(this.leader.level() instanceof ServerLevel level)) return found;
        java.util.Set<UUID> own = new java.util.HashSet<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) own.add(recruit.getUUID());
        ClaimScout scout = this.scout;
        for (AbstractRecruitEntity recruit : level.getEntitiesOfClass(AbstractRecruitEntity.class, this.claimBox(claim, 0),
                recruit -> recruit.isAlive() && !own.contains(recruit.getUUID()) && scout.contains(recruit.position())
                        && ClaimScout.mayDefend(recruit.getTeam(), claim))) {
            found.add(recruit);
        }
        return found;
    }

    /** How many of these stand close to the spot. */
    private static int covered(List<AbstractRecruitEntity> friends, Vec3 spot) {
        int count = 0;
        for (AbstractRecruitEntity friend : friends) {
            if (friend.position().distanceToSqr(spot) <= COVERED_RANGE * COVERED_RANGE) count++;
        }
        return count;
    }

    private List<AbstractRecruitEntity> shooters() {
        List<AbstractRecruitEntity> shooters = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (ArmyRole.of(recruit).shoots()) shooters.add(recruit);
        }
        return shooters;
    }

    /**
     * Attackers in the claim nobody sees - in a house, a cave, a tunnel under it - still count for the siege. Two
     * soldiers on foot each go where such an attacker is and search him out, also under the ground. Only when
     * defending; besieging, hidden defenders do not matter.
     */
    private void huntHidden(List<LivingEntity> attackers) {
        List<AbstractRecruitEntity> own = this.brain.army.units();
        List<LivingEntity> hidden = new ArrayList<>();
        for (LivingEntity attacker : attackers) {
            if (!EnemyPicture.isSeen(this.leader, own, attacker)) hidden.add(attacker);
        }
        java.util.Set<UUID> present = new java.util.HashSet<>();
        for (AbstractRecruitEntity recruit : own) present.add(recruit.getUUID());
        this.hunters.entrySet().removeIf(entry -> !present.contains(entry.getKey()) || !hidden.contains(entry.getValue()));

        for (LivingEntity target : hidden) {
            int have = 0;
            for (LivingEntity hunted : this.hunters.values()) if (hunted == target) have++;
            while (have < HUNTERS_PER_HIDDEN) {
                AbstractRecruitEntity best = null;
                double bestSqr = Double.MAX_VALUE;
                for (AbstractRecruitEntity recruit : own) {
                    if (!ArmyRole.of(recruit).isMelee() || this.hunters.containsKey(recruit.getUUID())
                            || this.ladderGuards.containsKey(recruit.getUUID())) continue;
                    double distance = recruit.distanceToSqr(target);
                    if (distance < bestSqr) {
                        bestSqr = distance;
                        best = recruit;
                    }
                }
                if (best == null) break;
                this.hunters.put(best.getUUID(), target);
                have++;
            }
        }
        for (AbstractRecruitEntity recruit : own) {
            LivingEntity target = this.hunters.get(recruit.getUUID());
            if (target == null) continue;
            recruit.setHoldPos(target.position());
            if (recruit.getFollowState() != 3) recruit.setFollowState(3);
            recruit.holdFormation = false;
            recruit.isInFormation = false;
            recruit.setTarget(target);
        }
    }

    ///////////////////////////////////STAY IN THE CLAIM/////////////////////////////////////////

    /**
     * Nobody leaves the claim: whoever is outside of it - after an enemy, pushed out - drops his target and goes
     * back a few blocks inside. Not the cavalry riding out against a battery, not who waits on the wall at a ladder.
     */
    private void keepInside() {
        if (this.scout == null) return;
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (this.scout.contains(recruit.position())) continue;
            if (this.ladderGuards.containsKey(recruit.getUUID())) continue;
            if (this.sallying && ArmyRole.of(recruit).isMounted()) continue;
            recruit.setTarget(null);
            this.place(recruit, this.insidePoint(recruit.position()));
        }
    }

    /** The first point on the way from here to the core that lies a few blocks inside the claim. */
    private Vec3 insidePoint(Vec3 from) {
        Vec3 core = Vec3.atBottomCenterOf(this.scout.getCore());
        Vec3 way = new Vec3(core.x - from.x, 0.0D, core.z - from.z);
        double length = way.length();
        if (length < 1.0D) return core;
        Vec3 dir = way.scale(1.0D / length);
        for (double along = 1.0D; along < length; along += 1.0D) {
            Vec3 point = from.add(dir.scale(along));
            if (this.scout.contains(point)) return point.add(dir.scale(Math.min(INSIDE_MARGIN, length - along)));
        }
        return core;
    }

    ///////////////////////////////////LADDERS/////////////////////////////////////////

    /**
     * Enemies climbing a ladder at the wall: a few soldiers on foot go up onto the wall where the ladder ends and
     * wait there ("hold"): they strike whoever comes up, nobody climbs down to them. The battle leaves them alone.
     * A ladder nobody climbed for 30 seconds is forgotten, its soldiers are free again.
     * @return true if ladders were forgotten and the soldiers there are free again
     */
    private boolean manLadders(ServerLevel level, RecruitsClaim claim) {
        if (this.scout == null) return false;
        long now = level.getGameTime();
        ClaimScout scout = this.scout;
        for (LivingEntity climber : level.getEntitiesOfClass(LivingEntity.class, this.claimBox(claim, 16),
                entity -> entity.isAlive() && entity.onClimbable() && this.leader.shouldAttack(entity) && scout.isNear(entity.position(), 1))) {
            BlockPos top = this.wallTop(level, climber.blockPosition());
            if (top == null) continue;
            if (!this.ladders.containsKey(top)) {
                this.brain.tell(true, "chat.recruits.text.commander_defend_ladder",
                        "%s: The enemy climbs the wall at %s, %s, %s. We wait for him on top.", this.name(), top.getX(), top.getY(), top.getZ());
            }
            this.ladders.put(top, now);
        }
        boolean forgot = this.ladders.values().removeIf(time -> now - time > LADDER_FORGET_TICKS);
        this.ladderGuards.values().removeIf(top -> !this.ladders.containsKey(top));

        java.util.Map<UUID, AbstractRecruitEntity> present = new java.util.HashMap<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) present.put(recruit.getUUID(), recruit);
        this.ladderGuards.keySet().retainAll(present.keySet());

        for (BlockPos top : this.ladders.keySet()) {
            int have = 0;
            for (BlockPos guarded : this.ladderGuards.values()) if (guarded.equals(top)) have++;
            Vec3 spot = Vec3.atBottomCenterOf(top);
            while (have < LADDER_GUARDS) {
                AbstractRecruitEntity best = null;
                double bestSqr = Double.MAX_VALUE;
                for (AbstractRecruitEntity recruit : present.values()) {
                    if (this.ladderGuards.containsKey(recruit.getUUID()) || !ArmyRole.of(recruit).isMelee()) continue;
                    double distance = recruit.position().distanceToSqr(spot);
                    if (distance < bestSqr) {
                        bestSqr = distance;
                        best = recruit;
                    }
                }
                if (best == null) break;
                this.ladderGuards.put(best.getUUID(), top);
                have++;
            }
        }
        for (java.util.Map.Entry<UUID, BlockPos> entry : this.ladderGuards.entrySet()) {
            AbstractRecruitEntity recruit = present.get(entry.getKey());
            if (recruit == null) continue;
            this.place(recruit, Vec3.atBottomCenterOf(entry.getValue()));
            recruit.holdFormation = true; // wait up there, strike who comes, follow nobody down
        }
        return forgot;
    }

    /**
     * Where one stands on the wall at the top of the ladder at this place: next to its top block, solid ground
     * with room above it, the one nearest the core. Null if there is none.
     */
    @Nullable
    private BlockPos wallTop(ServerLevel level, BlockPos at) {
        BlockPos top = at;
        for (int i = 0; i < 32 && level.getBlockState(top.above()).is(net.minecraft.tags.BlockTags.CLIMBABLE); i++) top = top.above();
        if (!level.getBlockState(top).is(net.minecraft.tags.BlockTags.CLIMBABLE)) return null;
        Vec3 core = Vec3.atBottomCenterOf(this.scout.getCore());
        BlockPos best = null;
        double bestSqr = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos ground = top.offset(dx, dy, dz);
                    BlockPos feet = ground.above();
                    if (!level.getBlockState(ground).isFaceSturdy(level, ground, net.minecraft.core.Direction.UP)) continue;
                    if (level.getBlockState(feet).blocksMotion() || level.getBlockState(feet.above()).blocksMotion()) continue;
                    double distance = Vec3.atBottomCenterOf(feet).distanceToSqr(core);
                    if (distance < bestSqr) {
                        bestSqr = distance;
                        best = feet.immutable();
                    }
                }
            }
        }
        return best;
    }

    private List<AbstractRecruitEntity> fighters() {
        List<AbstractRecruitEntity> fighters = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role != ArmyRole.SIEGE && role != ArmyRole.SUPPORT) fighters.add(recruit);
        }
        return fighters;
    }

    /** Hopeless for a while: own strength against the attackers below the limit of the risk setting. */
    private boolean hopeless(List<LivingEntity> enemies) {
        List<LivingEntity> own = new ArrayList<>(this.brain.army.units());
        own.add(this.leader);
        if (ForceEstimator.ratio(own, enemies) < this.risk().withdrawBelow) this.hopelessTicks += LOOK_INTERVAL;
        else this.hopelessTicks = 0;
        return this.hopelessTicks >= HOPELESS_TICKS;
    }

    /**
     * An enemy battery shoots at the claim from outside: the riders - cavalry and horse archers, nobody on foot -
     * ride out against its engineers, but only when hardly anybody guards it and success is likely: at most
     * {@link #SALLY_MAX_GUARDS} guards and the riders 1.25 times as strong. The only time anybody leaves the claim.
     * @return the riders who ride out, empty if nobody does
     */
    private List<AbstractRecruitEntity> sally(ServerLevel level, RecruitsClaim claim, List<AbstractRecruitEntity> fighters) {
        List<AbstractRecruitEntity> riders = new ArrayList<>();
        if (this.scout == null) return riders;
        for (AbstractRecruitEntity recruit : fighters) {
            if (ArmyRole.of(recruit).isMounted()) riders.add(recruit);
        }
        if (riders.size() < SALLY_MIN_RIDERS) return List.of();

        AABB area = this.claimBox(claim, BATTERY_RANGE);
        ClaimScout scout = this.scout;
        List<LivingEntity> battery = new ArrayList<>(level.getEntitiesOfClass(SiegeEngineerEntity.class, area,
                engineer -> engineer.isAlive() && ClaimScout.isAttacker(engineer, claim) && !scout.contains(engineer.position())));
        if (battery.isEmpty()) {
            this.sallying = false;
            return List.of();
        }

        List<LivingEntity> enemies = new ArrayList<>(battery);
        int guards = 0;
        for (LivingEntity guard : level.getEntitiesOfClass(LivingEntity.class, area,
                entity -> entity.isAlive() && ClaimScout.isAttacker(entity, claim) && !(entity instanceof SiegeEngineerEntity))) {
            for (LivingEntity engineer : battery) {
                if (guard.distanceToSqr(engineer) <= BATTERY_GUARD_SQR) {
                    enemies.add(guard);
                    guards++;
                    break;
                }
            }
        }
        if (guards > SALLY_MAX_GUARDS || ForceEstimator.ratio(new ArrayList<LivingEntity>(riders), enemies) < SALLY_RATIO) {
            this.sallying = false;
            return List.of();
        }

        if (!this.sallying) {
            this.sallying = true;
            this.brain.tell(false, "chat.recruits.text.commander_defend_sally",
                    "%s: Our cavalry rides out against the enemy battery.", this.name());
        }
        for (AbstractRecruitEntity rider : riders) free(rider);
        // the engineers first: they are what hurts the walls
        TargetAssigner.assign(riders, battery, false);
        return riders;
    }

    /**
     * The own engineers shoot at what matters most: enemy engineers if there are any, otherwise whichever is the
     * bigger part of the attackers, riders or soldiers on foot.
     */
    private void setEngineerPriority(List<LivingEntity> attackers) {
        int riders = 0;
        int engineers = 0;
        for (LivingEntity attacker : attackers) {
            ArmyRole role = ArmyRole.of(attacker);
            if (role == ArmyRole.SIEGE) engineers++;
            else if (role.isMounted()) riders++;
        }
        IHasTargetPriority.TargetPriority priority;
        if (engineers > 0) priority = IHasTargetPriority.TargetPriority.SIEGE_WEAPONS;
        else if (riders * 2 > attackers.size()) priority = IHasTargetPriority.TargetPriority.CAVALRY;
        else priority = IHasTargetPriority.TargetPriority.INFANTRY;

        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (recruit instanceof SiegeEngineerEntity engineer && engineer.getTargetPriority() != priority.getIndex()) {
                engineer.setTargetPriority(priority);
            }
        }
    }

    /** Level direction from the core toward this point. */
    @Nullable
    private Vec3 direction(Vec3 to) {
        if (this.scout == null) return null;
        Vec3 core = Vec3.atBottomCenterOf(this.scout.getCore());
        Vec3 flat = new Vec3(to.x - core.x, 0.0D, to.z - core.z);
        return flat.lengthSqr() < 1.0D ? null : flat.normalize();
    }

    ///////////////////////////////////STATUS/////////////////////////////////////////

    /** For the status tab of the commander. */
    public void writeStatus(CompoundTag tag) {
        tag.putString("Phase", this.fsm.get().name());
        RecruitsClaim claim = this.claim();
        tag.putString("Claim", claim != null ? claim.getName() : "?");
        tag.putBoolean("UnderSiege", claim != null && claim.isUnderSiege);
    }

    ///////////////////////////////////DATA/////////////////////////////////////////

    public void save(CompoundTag nbt) {
        if (this.claimId == null || !this.isActive()) return;
        CompoundTag tag = new CompoundTag();
        tag.putUUID("Claim", this.claimId);
        tag.putInt("Resume", this.resume.ordinal());
        if (this.lastContact != null) {
            tag.putDouble("ContactX", this.lastContact.x);
            tag.putDouble("ContactZ", this.lastContact.z);
        }
        nbt.put("DefendMission", tag);
    }

    /** @return true if a mission was loaded; it starts over with checking the claim */
    public boolean load(CompoundTag nbt) {
        if (!nbt.contains("DefendMission")) return false;
        CompoundTag tag = nbt.getCompound("DefendMission");
        if (!tag.hasUUID("Claim")) return false;
        this.claimId = tag.getUUID("Claim");
        int resume = tag.getInt("Resume");
        this.resume = resume >= 0 && resume < Resume.values().length ? Resume.values()[resume] : Resume.NONE;
        this.surveyed = false;
        this.lastContact = tag.contains("ContactX") ? new Vec3(tag.getDouble("ContactX"), 0.0D, tag.getDouble("ContactZ")) : null;
        this.scout = null;
        this.fsm.set(Phase.VALIDATE);
        return true;
    }
}
