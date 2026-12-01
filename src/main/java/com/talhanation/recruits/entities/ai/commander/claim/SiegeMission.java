package com.talhanation.recruits.entities.ai.commander.claim;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.FactionEvents;
import com.talhanation.recruits.compat.siegeweapons.Catapult;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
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
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import com.talhanation.recruits.world.RecruitsFaction;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Mission "siege claim", the counterpart of the governor.
 * <pre>
 * VALIDATE -> PLAN -> MARCH_TO_CAMP -> RECON -> EVALUATE --- chance high ----------> open: ASSAULT / walled: CAMP
 *                         \_ ROAD_FIGHT              \------ medium, low, or a must missing -> AWAIT_ORDER
 * AWAIT_ORDER -- attack --> ASSAULT / CAMP    -- re-evaluate --> RECON    -- cancel --> RETURN
 * CAMP -> BOMBARD -- breach open --> ASSAULT -- enough men in the claim --> HOLD -- claim taken --> CAPTURED
 *         \_ enemy sally: CAMP_FIGHT                                         \_ too few left: WITHDRAW -> RETURN
 * CAPTURED: the mission becomes "defend claim" on the claim just taken.
 * Before the storm, if the claim owner must be online for a siege and is not: WAIT_OWNER in the camp.
 * A claim the commander defended and lost while he is still in it: the siege starts at once in HOLD (retake).
 * </pre>
 * The camp keeps a margin to every other enemy claim. Villagers and workers of the claim are spared. An allied
 * faction already besieging the claim is helped (the claim then goes to them, and the commander helps hold it).
 * It follows the rules of the siege in {@code ClaimEvents}: only claims of a faction at war, at least the threshold of
 * attackers in the claim at every siege tick, no taking over the siege of another faction. The commander never
 * declares war himself.
 */
public final class SiegeMission {
    public enum Phase {
        IDLE, VALIDATE, PLAN, MARCH_TO_CAMP, ROAD_FIGHT, RECON, EVALUATE, AWAIT_ORDER,
        CAMP, BOMBARD, CAMP_FIGHT, WAIT_OWNER, ASSAULT, HOLD, CAPTURED, WITHDRAW, RETURN
    }

    /** What the owner can decide while the mission runs. */
    public enum Order { NONE, ATTACK, REEVALUATE, CANCEL }

    private static final int LOOK_INTERVAL = 40;
    /** Waiting for the order to attack, the owner is reminded this often (ticks). */
    private static final int REMINDER_TICKS = 2400;
    private static final int VALIDATE_INTERVAL = 200;
    private static final int BREACH_CHECK_INTERVAL = 200;
    /** The error of the estimate of defenders is drawn anew at most this often (ticks). */
    private static final int INTEL_REDRAW_TICKS = 2400;
    /** Enemies this close to the camp or the battery are a sally (blocks). */
    private static final double CAMP_ALERT = 32.0D;
    /** The battery stands this far from the wall it shoots at (blocks), within the reach of a catapult (30 to 138). */
    private static final double BATTERY_DISTANCE = 50.0D;
    private static final double BATTERY_MAX = 100.0D;
    private static final double BATTERY_SPACING = 6.0D;
    /** The guard of the battery stands this far before it, toward the claim. */
    private static final double BATTERY_GUARD = 12.0D;
    /** The point the stormers hold, this deep in the claim behind the way in. */
    private static final double HOLD_DEPTH = 16.0D;
    private static final int ASSAULT_MAX_TICKS = 3 * 60 * 20;
    /** No breach after this long: scout again, maybe the wall was repaired or another spot is weaker. */
    private static final int BOMBARD_MAX_TICKS = 10 * 60 * 20;
    private static final int HOPELESS_TICKS = 10 * 20;
    /** The camp keeps at least this much more than the camp distance to every other enemy claim (blocks). */
    private static final double CAMP_CLEARANCE = 16.0D;
    /** Directions tried for the camp, in degrees off the straight line from the army to the claim. */
    private static final double[] CAMP_ANGLES = {0, 22.5, -22.5, 45, -45, 67.5, -67.5, 90, -90};

    private final CommanderBrain brain;
    private final CommanderEntity leader;
    private final StateMachine<SiegeMission, Phase> fsm;
    private final WallScout wall = new WallScout();

    @Nullable
    private UUID claimId;
    @Nullable
    private ClaimScout scout;
    /** Where the mission started: the army goes back there when it is over. */
    @Nullable
    private Vec3 home;
    @Nullable
    private Vec3 camp;
    @Nullable
    private Vec3 holdPoint;
    @Nullable
    private SiegeEstimate estimate;
    @Nullable
    private String ownerAtStart;
    private Order order = Order.NONE;
    /** Where to go back after a sally against the camp. */
    private Phase resume = Phase.EVALUATE;

    private int defenderEstimate;
    private double intelNoise;
    private long intelDrawnAt = Long.MIN_VALUE;
    private boolean resumed;
    /** Loaded on the way home (after the siege): straight on home instead of back to the camp. */
    private boolean resumeReturning;
    private boolean marchStarted;
    private boolean reportedOtherSiege;
    private int lookTicks;
    private int validateTicks;
    private int reminderTicks;
    private int hopelessTicks;

    public SiegeMission(CommanderBrain brain, CommanderEntity leader) {
        this.brain = brain;
        this.leader = leader;
        this.fsm = new StateMachine<>(Phase.class, this, Phase.IDLE);
        this.fsm.add(Phase.IDLE, mission -> null);
        this.fsm.add(Phase.VALIDATE, new Validate());
        this.fsm.add(Phase.PLAN, new Plan());
        this.fsm.add(Phase.MARCH_TO_CAMP, new MarchToCamp());
        this.fsm.add(Phase.ROAD_FIGHT, new RoadFight());
        this.fsm.add(Phase.RECON, new Recon());
        this.fsm.add(Phase.EVALUATE, new Evaluate());
        this.fsm.add(Phase.AWAIT_ORDER, new AwaitOrder());
        this.fsm.add(Phase.CAMP, new Camp());
        this.fsm.add(Phase.BOMBARD, new Bombard());
        this.fsm.add(Phase.CAMP_FIGHT, new CampFight());
        this.fsm.add(Phase.WAIT_OWNER, new WaitOwner());
        this.fsm.add(Phase.ASSAULT, new Assault());
        this.fsm.add(Phase.HOLD, new Hold());
        this.fsm.add(Phase.CAPTURED, new Captured());
        this.fsm.add(Phase.WITHDRAW, new Withdraw());
        this.fsm.add(Phase.RETURN, new Return());
        this.fsm.onChange((from, to) -> {
            if (to != Phase.IDLE) brain.reportState("siege", to, "");
        });
    }

    ///////////////////////////////////RULES/////////////////////////////////////////

    /**
     * The nearest claim the commander may besiege: of a faction at war with his own, in the Overworld, no admin
     * claim. However far: the march goes on out of the world as a simulated journey.
     */
    @Nullable
    public static RecruitsClaim findTarget(CommanderEntity leader) {
        if (ClaimEvents.recruitsClaimManager == null) return null;
        RecruitsClaim best = null;
        double bestDistance = Double.MAX_VALUE;
        for (RecruitsClaim claim : ClaimEvents.recruitsClaimManager.getAllClaims()) {
            if (claim == null || checkRules(leader, claim) != null) continue;
            double distance = distanceTo(leader.position(), claim);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = claim;
            }
        }
        return best;
    }

    /** @return null if the commander may besiege the claim, otherwise why not */
    @Nullable
    public static Component checkRules(CommanderEntity leader, RecruitsClaim claim) {
        if (leader.level().dimension() != Level.OVERWORLD) {
            return Component.translatableWithFallback("chat.recruits.text.commander_siege_rule_dimension", "claims exist only in the Overworld");
        }
        if (claim.isRemoved || claim.isAdmin || claim.getOwnerFaction() == null) {
            return Component.translatableWithFallback("chat.recruits.text.commander_siege_rule_claim", "this claim cannot be besieged");
        }
        Team team = leader.getTeam();
        RecruitsFaction faction = team == null || FactionEvents.recruitsFactionManager == null ? null
                : FactionEvents.recruitsFactionManager.getFactionByStringID(team.getName());
        if (faction == null) {
            return Component.translatableWithFallback("chat.recruits.text.commander_siege_rule_faction", "I need a faction to besiege a claim");
        }
        if (FactionEvents.recruitsDiplomacyManager == null || FactionEvents.recruitsDiplomacyManager.getRelation(team.getName(),
                claim.getOwnerFactionStringID()) != RecruitsDiplomacyManager.DiplomacyStatus.ENEMY) {
            return Component.translatableWithFallback("chat.recruits.text.commander_siege_rule_war",
                    "we are not at war with the owner of %s", claim.getName());
        }
        return null;
    }

    private static double distanceTo(Vec3 pos, RecruitsClaim claim) {
        double best = Double.MAX_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            double dx = chunk.getMiddleBlockX() - pos.x;
            double dz = chunk.getMiddleBlockZ() - pos.z;
            best = Math.min(best, dx * dx + dz * dz);
        }
        return Math.sqrt(best);
    }

    ///////////////////////////////////CONTROL/////////////////////////////////////////

    public void start(RecruitsClaim claim) {
        this.claimId = claim.getUUID();
        this.ownerAtStart = claim.getOwnerFactionStringID();
        this.home = this.leader.position();
        this.camp = null;
        this.scout = null;
        this.estimate = null;
        this.order = Order.NONE;
        this.resumed = false;
        this.intelDrawnAt = Long.MIN_VALUE;
        this.fsm.set(Phase.IDLE);
        this.fsm.force(Phase.VALIDATE);
    }

    /**
     * The claim the commander defended fell while he is still in it with enough men: the siege starts right here,
     * in HOLD around where he stands. Coming out of it, the army falls back to this spot.
     */
    public void startRetake(RecruitsClaim claim) {
        this.claimId = claim.getUUID();
        this.ownerAtStart = claim.getOwnerFactionStringID();
        this.home = this.leader.position();
        this.camp = this.leader.position();
        this.scout = new ClaimScout(claim);
        this.estimate = null;
        this.order = Order.NONE;
        this.resumed = false;
        this.intelDrawnAt = Long.MIN_VALUE;
        this.holdPoint = this.surface(this.leader.position());
        this.fsm.set(Phase.IDLE);
        this.fsm.force(Phase.HOLD);
    }

    /** Ends the mission where the army is. The engineers stop shooting at the wall. */
    public void stop() {
        if (this.brain.battle.isRunning()) this.brain.battle.stop();
        this.stopBombardment();
        RecruitCommanderUtil.setRecruitsShields(this.brain.army.units(), false);
        this.claimId = null;
        this.fsm.force(Phase.IDLE);
    }

    /** A decision of the owner, from the screen or carried by a Messenger. */
    public void decide(Order order) {
        this.order = order;
    }

    /**
     * On the way to the camp or back home, formed up: the army may go on as a simulated journey, like a patrol.
     * Arrived out of sight of every player it waits there out of the world until the area is loaded.
     */
    @Nullable
    public BlockPos travelTarget() {
        if (!this.marchStarted) return null;
        if (this.fsm.is(Phase.MARCH_TO_CAMP) && this.camp != null) return BlockPos.containing(this.camp);
        if (this.fsm.is(Phase.RETURN) && this.home != null) return BlockPos.containing(this.home);
        return null;
    }

    public boolean isActive() {
        return !this.fsm.is(Phase.IDLE);
    }

    /** The claim besieged, null without a siege - a captain off its coast lands his soldiers to this commander. */
    @Nullable
    public UUID getClaimId() {
        return this.isActive() ? this.claimId : null;
    }

    public Phase getPhase() {
        return this.fsm.get();
    }

    @Nullable
    public SiegeEstimate getEstimate() {
        return this.estimate;
    }

    /** For the screen: 0 none, 1 running, 2 waiting for the order to attack, 4 attack not possible. */
    public int screenState() {
        if (!this.isActive()) return 0;
        if (this.fsm.is(Phase.AWAIT_ORDER)) return this.estimate != null && this.estimate.blocked ? 4 : 2;
        return 1;
    }

    public void tick() {
        if (!this.isActive()) return;
        this.lookTicks += CommanderBrain.INTERVAL;

        if (this.order == Order.CANCEL) {
            this.order = Order.NONE;
            this.brain.tell(true, "chat.recruits.text.commander_siege_cancelled", "%s: The siege is called off.", this.name());
            this.fsm.force(this.isAtClaim() ? Phase.WITHDRAW : Phase.RETURN);
        }

        this.validateTicks += CommanderBrain.INTERVAL;
        if (this.validateTicks >= VALIDATE_INTERVAL && this.isBeforeHold()) {
            this.validateTicks = 0;
            RecruitsClaim claim = this.claim();
            Component reason = claim == null ? Component.translatableWithFallback("chat.recruits.text.commander_siege_rule_claim",
                    "this claim cannot be besieged") : checkRules(this.leader, claim);
            if (reason != null) {
                this.brain.tell(true, "chat.recruits.text.commander_siege_aborted", "%s: The siege is called off: %s.", this.name(), reason);
                this.fsm.force(this.isAtClaim() ? Phase.WITHDRAW : Phase.RETURN);
            }
        }

        this.fsm.tick(CommanderBrain.INTERVAL);
    }

    private boolean isBeforeHold() {
        Phase phase = this.fsm.get();
        return phase != Phase.HOLD && phase != Phase.CAPTURED && phase != Phase.WITHDRAW && phase != Phase.RETURN && phase != Phase.VALIDATE;
    }

    private boolean isAtClaim() {
        Phase phase = this.fsm.get();
        return phase == Phase.CAMP || phase == Phase.BOMBARD || phase == Phase.CAMP_FIGHT || phase == Phase.ASSAULT
                || phase == Phase.HOLD || phase == Phase.AWAIT_ORDER || phase == Phase.RECON || phase == Phase.EVALUATE;
    }

    private boolean timeToLook() {
        if (this.lookTicks < LOOK_INTERVAL) return false;
        this.lookTicks = 0;
        return true;
    }

    @Nullable
    private RecruitsClaim claim() {
        if (this.claimId == null || ClaimEvents.recruitsClaimManager == null) return null;
        RecruitsClaim claim = ClaimEvents.recruitsClaimManager.getClaim(this.claimId);
        return claim == null || claim.isRemoved ? null : claim;
    }

    private String name() {
        return this.leader.getName().getString();
    }

    private String claimName() {
        RecruitsClaim claim = this.claim();
        return claim != null ? claim.getName() : "?";
    }

    private CommanderRisk risk() {
        return this.brain.getRisk();
    }

    private int threshold() {
        return RecruitsServerConfig.SiegeClaimsRecruitsAmount.get();
    }

    /** Soldiers the army keeps in the claim: the threshold and a margin. */
    private int needed() {
        int threshold = this.threshold();
        return threshold + Math.max(3, (int) Math.ceil(threshold * 0.25D));
    }

    ///////////////////////////////////MARCH/////////////////////////////////////////

    private void marchTo(Vec3 pos, boolean byOrder) {
        this.leader.currentWaypoint = BlockPos.containing(pos.x, this.leader.getY(), pos.z);
        this.marchStarted = false;
        this.brain.march.formUp(byOrder ? 60 * 20 : 5 * 20, byOrder);
    }

    /** Keeps the march going. @return true once it has arrived */
    private boolean marching() {
        if (!this.marchStarted && this.brain.march.isFormed()) {
            this.marchStarted = true;
            this.brain.march.start();
        }
        if (this.marchStarted && this.brain.march.isHalted() && !this.brain.march.hasArrived()) this.brain.march.start();
        return this.marchStarted && this.brain.march.hasArrived();
    }

    ///////////////////////////////////STATES/////////////////////////////////////////

    private final class Validate implements IState<SiegeMission, Phase> {
        @Override
        public Phase tick(SiegeMission mission) {
            // loaded on the way home: the siege is over, no rules to check any more
            if (resumed && resumeReturning) {
                resumed = false;
                resumeReturning = false;
                return Phase.RETURN;
            }
            RecruitsClaim claim = claim();
            Component reason = claim == null ? Component.translatableWithFallback("chat.recruits.text.commander_siege_rule_claim",
                    "this claim cannot be besieged") : checkRules(leader, claim);
            if (reason != null) {
                brain.tell(true, "chat.recruits.text.commander_siege_refused", "%s: I cannot besiege it: %s.", name(), reason);
                brain.stopSiege();
                return null;
            }
            if (claim == null) return null;
            if (scout == null || scout.getClaim() != claim) scout = new ClaimScout(claim);
            if (!resumed) {
                brain.tell(false, "chat.recruits.text.commander_siege_start", "%s: We march on %s.", name(), claim.getName());
            }
            boolean resume = resumed;
            resumed = false;
            if (resume && camp != null) return leader.position().distanceTo(camp) < 24.0D ? Phase.RECON : Phase.MARCH_TO_CAMP;
            return Phase.PLAN;
        }
    }

    /**
     * The camp: outside the claim, on the line from the army to the nearest claimed chunk,
     * {@code CommanderCampDistance} blocks before its border. The ground is checked when the army is there.
     */
    private final class Plan implements IState<SiegeMission, Phase> {
        @Override
        public Phase tick(SiegeMission mission) {
            if (scout == null) return Phase.VALIDATE;
            ChunkPos nearest = scout.nearestChunk(leader.position());
            Vec3 middle = new Vec3(nearest.getMiddleBlockX() + 0.5D, leader.getY(), nearest.getMiddleBlockZ() + 0.5D);
            Vec3 out = WallScout.direction(middle, leader.position());
            double distance = 8.0D + RecruitsServerConfig.CommanderCampDistance.get();
            // other enemy claims around: the camp must not be in reach of them as well
            List<RecruitsClaim> hostile = otherHostileClaims();
            double wanted = distance + CAMP_CLEARANCE;
            Vec3 best = null;
            double bestClear = -Double.MAX_VALUE;
            for (double angle : CAMP_ANGLES) {
                double rad = Math.toRadians(angle);
                Vec3 dir = new Vec3(out.x * Math.cos(rad) - out.z * Math.sin(rad), 0.0D, out.x * Math.sin(rad) + out.z * Math.cos(rad));
                Vec3 spot = middle.add(dir.scale(distance));
                for (int i = 0; i < 8 && scout.contains(spot); i++) spot = spot.add(dir.scale(16.0D));
                double clear = Double.MAX_VALUE;
                for (RecruitsClaim other : hostile) clear = Math.min(clear, distanceTo(spot, other) - 8.0D);
                if (clear >= wanted) {
                    best = spot;
                    bestClear = clear;
                    break;
                }
                if (clear > bestClear) {
                    bestClear = clear;
                    best = spot;
                }
            }
            camp = best;
            if (bestClear < wanted) {
                brain.tell(true, "chat.recruits.text.commander_siege_camp_close",
                        "%s: Another enemy claim is close to every camp spot before %s - the camp stands %s blocks from it.",
                        name(), claimName(), (int) Math.max(0.0D, bestClear));
            }
            return Phase.MARCH_TO_CAMP;
        }
    }

    private final class MarchToCamp implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            if (camp != null) marchTo(camp, true);
        }

        @Override
        public Phase tick(SiegeMission mission) {
            if (camp == null) return Phase.PLAN;
            if (leader.enemyArmy != null && !brain.army.units().isEmpty() && !nearClaim()) return Phase.ROAD_FIGHT;
            return marching() ? Phase.RECON : null;
        }

        @Override
        public void onExit(SiegeMission mission) {
            brain.march.halt(false);
        }
    }

    /** Defenders on the walls do not start a battle on the road: near the claim the siege decides. */
    private boolean nearClaim() {
        return this.scout != null && this.scout.isNear(this.leader.position(), 3);
    }

    private final class RoadFight implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            brain.battle.start(risk(), false, true, null);
        }

        @Override
        public Phase tick(SiegeMission mission) {
            brain.battle.tick();
            CommanderBattle.Result result = brain.battle.result();
            if (result == CommanderBattle.Result.RUNNING) return null;
            leader.enemyArmy = null;
            RecruitCommanderUtil.setRecruitsShields(brain.army.units(), false);
            return result == CommanderBattle.Result.LOST ? Phase.RETURN : Phase.MARCH_TO_CAMP;
        }

        @Override
        public void onExit(SiegeMission mission) {
            if (brain.battle.isRunning()) brain.battle.stop();
        }
    }

    /** At the camp: the ground of the camp, the way in or the weakest wall, and how many defenders there are. */
    private final class Recon implements IState<SiegeMission, Phase> {
        @Override
        public Phase tick(SiegeMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null || scout == null || camp == null || !(leader.level() instanceof ServerLevel level)) return null;

            BlockPos ground = FormationUtils.getPositionOrSurface(level, BlockPos.containing(camp));
            camp = Vec3.atBottomCenterOf(ground);
            scout.survey(level);
            wall.scan(level, scout, camp);

            // how many defenders: the true number with an error that stays until the next real scouting
            List<LivingEntity> defenders = ClaimUtil.getLivingEntitiesInClaim(level, claim,
                    entity -> entity.isAlive() && ClaimScout.mayDefend(entity.getTeam(), claim));
            long now = level.getGameTime();
            if (now - intelDrawnAt >= INTEL_REDRAW_TICKS) {
                double noise = RecruitsServerConfig.CommanderIntelNoise.get();
                intelNoise = (leader.getRandom().nextDouble() * 2.0D - 1.0D) * noise;
                intelDrawnAt = now;
            }
            defenderEstimate = (int) Math.max(0, Math.round(defenders.size() * (1.0D + intelNoise)));
            return Phase.EVALUATE;
        }
    }

    private final class Evaluate implements IState<SiegeMission, Phase> {
        @Override
        public Phase tick(SiegeMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null || !(leader.level() instanceof ServerLevel level)) return null;

            estimate = estimate(level, claim);
            brain.tell(false, "chat.recruits.text.commander_siege_estimate",
                    "%s: %s - %s. Chance of success %s%%.", name(), claim.getName(), estimate.reason, estimate.percent());

            if (!estimate.blocked && estimate.level == SiegeEstimate.Level.HIGH) return proceed();
            return Phase.AWAIT_ORDER;
        }
    }

    private SiegeEstimate estimate(ServerLevel level, RecruitsClaim claim) {
        List<AbstractRecruitEntity> units = this.brain.army.units();
        List<LivingEntity> own = new ArrayList<>(units);
        own.add(this.leader);
        // allies besieging it too fight on our side
        java.util.Set<LivingEntity> mine = new java.util.HashSet<>(own);
        for (LivingEntity ally : ClaimUtil.getLivingEntitiesInClaim(level, claim,
                entity -> entity.isAlive() && ClaimScout.isAttacker(entity, claim) && entity.getTeam() != null
                        && isAlly(entity.getTeam().getName()))) {
            if (!mine.contains(ally)) own.add(ally);
        }
        List<LivingEntity> seen = new ArrayList<>();
        for (LivingEntity defender : ClaimUtil.getLivingEntitiesInClaim(level, claim,
                entity -> entity.isAlive() && ClaimScout.mayDefend(entity.getTeam(), claim))) {
            if (EnemyPicture.isSeen(this.leader, units, defender)) seen.add(defender);
        }

        int ammo = 0;
        int catapults = 0;
        for (SiegeEngineerEntity engineer : this.catapultEngineers()) {
            catapults++;
            ammo += wallAmmo(engineer);
        }
        boolean food = this.brain.army.hasFood() || this.leader.getUpkeepPos() != null || this.leader.getUpkeepUUID() != null;
        return SiegeEstimate.compute(own, seen, this.defenderEstimate, this.wall, ammo, catapults, food, this.threshold(), this.risk());
    }

    /** Explosion pots: the only shot of the catapult that breaks blocks. */
    private static int wallAmmo(SiegeEngineerEntity engineer) {
        int count = 0;
        for (int i = 0; i < engineer.getInventory().getContainerSize(); i++) {
            ItemStack stack = engineer.getInventory().getItem(i);
            String id = stack.getDescriptionId();
            if (!stack.isEmpty() && id.contains("siegeweapons") && id.contains("explosion_pot_item")) count += stack.getCount();
        }
        return count;
    }

    private Phase proceed() {
        this.order = Order.NONE;
        return this.wall.getAccess() == WallScout.Access.OPEN ? this.storm() : Phase.CAMP;
    }

    /** Into the claim - unless the siege could not start anyway because its owner is not online. */
    private Phase storm() {
        RecruitsClaim claim = this.claim();
        return claim != null && this.ownerAway(claim) ? Phase.WAIT_OWNER : Phase.ASSAULT;
    }

    /** The siege needs the claim owner online (config) and he is not. */
    private boolean ownerAway(RecruitsClaim claim) {
        if (!RecruitsServerConfig.SiegeRequiresOwnerOnline.get()) return false;
        var info = claim.getPlayerInfo();
        net.minecraft.server.MinecraftServer server = this.leader.getServer();
        if (info == null || server == null) return false;
        return server.getPlayerList().getPlayer(info.getUUID()) == null;
    }

    /** The owner of the claim is not online: no siege can start. The army waits in its camp and says so. */
    private final class WaitOwner implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            deployCamp();
            reminderTicks = 0;
            this.remind();
        }

        @Override
        public Phase tick(SiegeMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null) return null;
            if (campAttacked()) {
                resume = Phase.WAIT_OWNER;
                return Phase.CAMP_FIGHT;
            }
            if (!ownerAway(claim)) {
                brain.tell(true, "chat.recruits.text.commander_siege_owner_back",
                        "%s: The owner of %s is online. We storm!", name(), claim.getName());
                return Phase.ASSAULT;
            }
            reminderTicks += CommanderBrain.INTERVAL;
            if (reminderTicks >= REMINDER_TICKS) {
                reminderTicks = 0;
                this.remind();
            }
            return null;
        }

        private void remind() {
            brain.tell(true, "chat.recruits.text.commander_siege_owner_offline",
                    "%s: The owner of %s is not online, the siege cannot start. We wait in the camp.", name(), claimName());
        }
    }

    /** Medium or low chance, or a must missing: the army waits in its camp for the owner. */
    private final class AwaitOrder implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            deployCamp();
            reminderTicks = 0;
            remind();
        }

        @Override
        public Phase tick(SiegeMission mission) {
            Order decision = order;
            order = Order.NONE;
            if (decision == Order.REEVALUATE) return Phase.RECON;
            if (decision == Order.ATTACK) {
                if (estimate == null || !estimate.blocked) return proceed();
                brain.tell(true, "chat.recruits.text.commander_siege_attack_blocked", "%s: We cannot attack: %s.", name(),
                        estimate.reason);
            }
            if (campAttacked()) {
                resume = Phase.AWAIT_ORDER;
                return Phase.CAMP_FIGHT;
            }
            reminderTicks += CommanderBrain.INTERVAL;
            if (reminderTicks >= REMINDER_TICKS) {
                reminderTicks = 0;
                remind();
            }
            return null;
        }

        private void remind() {
            if (estimate == null) return;
            if (estimate.blocked) {
                brain.tell(true, "chat.recruits.text.commander_siege_await_blocked",
                        "%s: We wait before %s. An attack is not possible: %s. Re-evaluate or call the siege off in my screen.",
                        name(), claimName(), estimate.reason);
            } else {
                brain.tell(true, "chat.recruits.text.commander_siege_await",
                        "%s: We wait before %s. Chance of success %s%% (%s). Confirm the attack in my screen.",
                        name(), claimName(), estimate.percent(), estimate.reason);
            }
        }
    }

    private final class Camp implements IState<SiegeMission, Phase> {
        @Override
        public Phase tick(SiegeMission mission) {
            deployCamp();
            deployBattery();
            brain.tell(false, "chat.recruits.text.commander_siege_bombard",
                    "%s: The camp stands. The catapults shoot at the wall of %s, %s blocks thick.", name(), claimName(), wall.getThickness());
            return Phase.BOMBARD;
        }
    }

    /** The engineers shoot at the breach, the others guard the battery and the camp. */
    private final class Bombard implements IState<SiegeMission, Phase> {
        private int checkTicks;

        @Override
        public void onEnter(SiegeMission mission) {
            this.checkTicks = 0;
        }

        @Override
        public Phase tick(SiegeMission mission) {
            if (campAttacked()) {
                resume = Phase.BOMBARD;
                return Phase.CAMP_FIGHT;
            }
            if (!(leader.level() instanceof ServerLevel level)) return null;
            this.checkTicks += CommanderBrain.INTERVAL;
            if (this.checkTicks % BREACH_CHECK_INTERVAL != 0) return null;

            if (wall.isBreachOpen(level)) {
                brain.tell(false, "chat.recruits.text.commander_siege_breach", "%s: The wall is broken.", name());
                return storm();
            }

            int ammo = 0;
            for (SiegeEngineerEntity engineer : catapultEngineers()) ammo += wallAmmo(engineer);
            if (ammo == 0) {
                // no resupply on a siege: tell the owner and look at the claim anew
                brain.tell(true, "chat.recruits.text.commander_siege_no_ammo",
                        "%s: The explosion pots are used up and the wall still stands. We evaluate anew.", name());
                stopBombardment();
                return Phase.RECON;
            }
            if (this.checkTicks >= BOMBARD_MAX_TICKS) {
                stopBombardment();
                return Phase.RECON;
            }
            return null;
        }
    }

    /** The defenders sally against the camp or the battery: hold, fight, and go on. */
    private final class CampFight implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            Vec3 center = camp != null ? camp : leader.position();
            brain.battle.start(risk(), true, true, pos -> pos.distanceTo(center) <= CAMP_ALERT * 2.5D);
        }

        @Override
        public Phase tick(SiegeMission mission) {
            brain.battle.tick();
            CommanderBattle.Result result = brain.battle.result();
            if (result == CommanderBattle.Result.RUNNING) return null;
            RecruitCommanderUtil.setRecruitsShields(brain.army.units(), false);
            if (result == CommanderBattle.Result.LOST) return Phase.RETURN;

            Phase back = resume;
            if (back == Phase.BOMBARD) {
                deployCamp();
                deployBattery();
            }
            return back;
        }

        @Override
        public void onExit(SiegeMission mission) {
            if (brain.battle.isRunning()) brain.battle.stop();
        }
    }

    /**
     * Through the gate or the breach: the archers cover from before it, the soldiers on foot and the riders go in to
     * a point one chunk deep in the claim.
     */
    private final class Assault implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            stopBombardment();
            BlockPos entry = wall.getEntry();
            if (entry == null || scout == null) return;
            Vec3 in = wall.getInward();
            Vec3 door = Vec3.atBottomCenterOf(entry);
            holdPoint = surface(door.add(in.scale(HOLD_DEPTH)));

            List<AbstractRecruitEntity> ranged = new ArrayList<>();
            List<AbstractRecruitEntity> storm = new ArrayList<>();
            for (AbstractRecruitEntity recruit : brain.army.units()) {
                ArmyRole role = ArmyRole.of(recruit);
                if (role == ArmyRole.RANGED) ranged.add(recruit);
                else if (role != ArmyRole.SIEGE && role != ArmyRole.SUPPORT) storm.add(recruit);
            }
            if (!ranged.isEmpty()) FormationUtils.lineFormation(in, ranged, door.subtract(in.scale(10.0D)), Math.max(6, ranged.size() / 2), 1.75D, true);
            if (!storm.isEmpty()) {
                FormationUtils.lineFormation(in, storm, holdPoint, 5, 1.75D, false);
                for (AbstractRecruitEntity recruit : storm) {
                    recruit.setShouldBlock(ArmyRole.of(recruit) == ArmyRole.SHIELD);
                    recruit.moveSpeed = 1.0F;
                }
            }
            place(leader, door.subtract(in.scale(14.0D)));
            brain.tell(false, "chat.recruits.text.commander_siege_assault", "%s: Storm %s!", name(), claimName());
        }

        @Override
        public Phase tick(SiegeMission mission) {
            if (!timeToLook() || scout == null) return null;
            if (tooFewToHold()) return Phase.WITHDRAW;

            List<AbstractRecruitEntity> inside = inside();
            int storm = 0;
            for (AbstractRecruitEntity recruit : brain.army.units()) {
                ArmyRole role = ArmyRole.of(recruit);
                if (role != ArmyRole.RANGED && role != ArmyRole.SIEGE && role != ArmyRole.SUPPORT) storm++;
            }
            TargetAssigner.assign(fighters(), enemiesAtClaim(16), false);

            boolean enough = inside.size() >= needed() || (storm > 0 && inside.size() >= storm * 0.8D);
            return enough || fsm.ticksInState() >= ASSAULT_MAX_TICKS ? Phase.HOLD : null;
        }
    }

    /**
     * Holding the siege: always more than the threshold in the claim, a square around the hold point, nobody chases
     * enemies out of it. Low morale is only reported - whoever leaves the claim to wait ends the siege.
     */
    private final class Hold implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            hopelessTicks = 0;
            reportedOtherSiege = false;
            gatherInClaim(true);
        }

        @Override
        public Phase tick(SiegeMission mission) {
            RecruitsClaim claim = claim();
            if (claim == null) return Phase.RETURN;

            String owner = claim.getOwnerFactionStringID();
            Team team = leader.getTeam();
            if (team != null && team.getName().equals(owner)) return Phase.CAPTURED;
            if (ownerAtStart != null && !ownerAtStart.equals(owner)) {
                // taken by an ally we helped: we help them hold it
                if (ClaimScout.mayDefend(team, claim)) {
                    brain.tell(true, "chat.recruits.text.commander_siege_taken_by_ally",
                            "%s: %s was taken by our ally. We help them hold it.", name(), claim.getName());
                    brain.siegeCaptured(claim);
                    return null;
                }
                brain.tell(true, "chat.recruits.text.commander_siege_taken_by_other",
                        "%s: %s was taken by another faction. We go back.", name(), claim.getName());
                return Phase.WITHDRAW;
            }
            if (!timeToLook()) return null;

            if (claim.isUnderSiege && !reportedOtherSiege && !claim.attackingParties.isEmpty() && team != null
                    && claim.attackingParties.get(0) != null && !claim.attackingParties.get(0).getStringID().equals(team.getName())) {
                reportedOtherSiege = true;
                if (isAlly(claim.attackingParties.get(0).getStringID())) {
                    brain.tell(true, "chat.recruits.text.commander_siege_help_ally",
                            "%s: Our ally %s leads this siege - we help them. If it succeeds, the claim goes to them.",
                            name(), claim.attackingParties.get(0).getTeamDisplayName());
                } else {
                    brain.tell(true, "chat.recruits.text.commander_siege_other_holds",
                            "%s: %s leads this siege. If it succeeds, the claim goes to them.", name(), claim.attackingParties.get(0).getTeamDisplayName());
                }
            }

            if (tooFewToHold()) return Phase.WITHDRAW;
            if (inside().size() < threshold() + 2) gatherInClaim(false);

            List<LivingEntity> enemies = enemiesAtClaim(16);
            TargetAssigner.assign(fighters(), enemies, false);

            List<LivingEntity> own = new ArrayList<>(brain.army.units());
            own.add(leader);
            if (!enemies.isEmpty() && ForceEstimator.ratio(own, enemies) < risk().withdrawBelow) hopelessTicks += LOOK_INTERVAL;
            else hopelessTicks = 0;
            return hopelessTicks >= HOPELESS_TICKS ? Phase.WITHDRAW : null;
        }
    }

    private final class Captured implements IState<SiegeMission, Phase> {
        @Override
        public Phase tick(SiegeMission mission) {
            RecruitsClaim claim = claim();
            brain.tell(true, "chat.recruits.text.commander_siege_captured",
                    "%s: %s is ours! We hold it.", name(), claimName());
            if (claim != null) brain.siegeCaptured(claim);
            else brain.stopSiege();
            return null;
        }
    }

    /** Back to the camp, then home. */
    private final class Withdraw implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            if (brain.battle.isRunning()) brain.battle.stop();
            stopBombardment();
            List<AbstractRecruitEntity> units = brain.army.units();
            RecruitCommanderUtil.setRecruitsClearTargets(units);
            RecruitCommanderUtil.setRecruitsShields(units, false);
            brain.tell(true, "chat.recruits.text.commander_siege_withdraw",
                    "%s: We cannot hold the siege of %s and withdraw.", name(), claimName());
            marchTo(camp != null ? camp : leader.position(), false);
        }

        @Override
        public Phase tick(SiegeMission mission) {
            return marching() ? Phase.RETURN : null;
        }

        @Override
        public void onExit(SiegeMission mission) {
            brain.march.halt(false);
        }
    }

    private final class Return implements IState<SiegeMission, Phase> {
        @Override
        public void onEnter(SiegeMission mission) {
            stopBombardment();
            marchTo(home != null ? home : leader.position(), false);
        }

        @Override
        public Phase tick(SiegeMission mission) {
            if (!marching()) return null;
            brain.tell(false, "chat.recruits.text.commander_siege_returned", "%s: We are back.", name());
            brain.stopSiege();
            return null;
        }

        @Override
        public void onExit(SiegeMission mission) {
            brain.march.halt(false);
        }
    }

    ///////////////////////////////////DEPLOYMENT/////////////////////////////////////////

    /** From the camp toward the claim, level. */
    private Vec3 towardClaim() {
        Vec3 from = this.camp != null ? this.camp : this.leader.position();
        BlockPos target = this.wall.getTarget() != null ? this.wall.getTarget() : (this.scout != null ? this.scout.getCore() : null);
        return target == null ? Vec3.directionFromRotation(0.0F, this.leader.getYRot()) : WallScout.direction(from, Vec3.atBottomCenterOf(target));
    }

    /**
     * The camp: shields in front toward the claim, archers behind them, the riders as a reserve at the side,
     * the commander in the middle, everybody else behind.
     */
    private void deployCamp() {
        if (this.camp == null) return;
        Vec3 toward = this.towardClaim();
        Vec3 left = new Vec3(-toward.z, 0.0D, toward.x);
        List<AbstractRecruitEntity> front = new ArrayList<>();
        List<AbstractRecruitEntity> ranged = new ArrayList<>();
        List<AbstractRecruitEntity> riders = new ArrayList<>();
        List<AbstractRecruitEntity> rear = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            recruit.setShouldBlock(false);
            switch (ArmyRole.of(recruit)) {
                case SHIELD, INFANTRY -> front.add(recruit);
                case RANGED -> ranged.add(recruit);
                case CAVALRY, HORSE_ARCHER -> riders.add(recruit);
                case SIEGE -> {
                    if (!this.isOnCatapult(recruit)) rear.add(recruit);
                }
                default -> rear.add(recruit);
            }
        }
        int width = Math.max(6, Math.max(front.size(), ranged.size()) / 2);
        if (!front.isEmpty()) FormationUtils.lineFormation(toward, front, this.camp.add(toward.scale(6.0D)), width, 1.75D, true);
        if (!ranged.isEmpty()) FormationUtils.lineFormation(toward, ranged, this.camp, width, 1.75D, true);
        if (!riders.isEmpty()) FormationUtils.squareFormation(toward, riders, this.camp.add(left.scale(width * 1.75D / 2.0D + 8.0D)), 2.5D, false);
        if (!rear.isEmpty()) FormationUtils.squareFormation(toward, rear, this.camp.subtract(toward.scale(10.0D)), 2.0D, true);
        this.place(this.leader, this.camp.subtract(toward.scale(5.0D)));
    }

    /**
     * The catapults in a fan 50 blocks before the breach, outside the claim; the shields 12 blocks before them
     * toward the claim, the archers between.
     */
    private void deployBattery() {
        BlockPos target = this.wall.getTarget();
        if (target == null || this.camp == null || this.scout == null) return;
        Vec3 wallFace = Vec3.atBottomCenterOf(target);
        Vec3 out = WallScout.direction(wallFace, this.camp);
        Vec3 left = new Vec3(-out.z, 0.0D, out.x);

        double distance = BATTERY_DISTANCE;
        Vec3 battery = wallFace.add(out.scale(distance));
        while (this.scout.contains(battery) && distance < BATTERY_MAX) {
            distance += 8.0D;
            battery = wallFace.add(out.scale(distance));
        }

        List<SiegeEngineerEntity> engineers = this.catapultEngineers();
        for (int i = 0; i < engineers.size(); i++) {
            SiegeEngineerEntity engineer = engineers.get(i);
            Vec3 spot = battery.add(left.scale((i - (engineers.size() - 1) / 2.0D) * BATTERY_SPACING));
            this.place(engineer, spot);
            engineer.setStrategicFirePos(target);
            engineer.setShouldStrategicFire(true);
        }

        List<AbstractRecruitEntity> shields = new ArrayList<>();
        List<AbstractRecruitEntity> ranged = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role == ArmyRole.SHIELD) shields.add(recruit);
            else if (role == ArmyRole.RANGED) ranged.add(recruit);
        }
        Vec3 toward = out.reverse();
        if (!shields.isEmpty()) {
            FormationUtils.lineFormation(toward, shields, battery.add(toward.scale(BATTERY_GUARD)), Math.max(6, shields.size()), 1.75D, true);
            for (AbstractRecruitEntity shield : shields) shield.setShouldBlock(true);
        }
        if (!ranged.isEmpty()) {
            FormationUtils.lineFormation(toward, ranged, battery.add(toward.scale(BATTERY_GUARD / 2.0D)), Math.max(6, ranged.size()), 1.75D, true);
        }
    }

    /** The army goes into the claim and forms one square around the hold point. @param all unused: always everybody */
    private void gatherInClaim(boolean all) {
        if (this.holdPoint == null) return;
        List<AbstractRecruitEntity> going = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role == ArmyRole.SIEGE || role == ArmyRole.SUPPORT) continue;
            going.add(recruit);
        }
        if (going.isEmpty()) return;

        // a plain square around the hold point, the shields in its front rows
        going.sort(java.util.Comparator.comparingInt(recruit -> ArmyRole.of(recruit).isMelee() ? 0 : 1));
        Vec3 look = Vec3.directionFromRotation(0.0F, this.leader.getYRot());
        look = new Vec3(look.x, 0.0D, look.z).normalize();
        int side = (int) Math.ceil(Math.sqrt(going.size()));
        Vec3 front = this.holdPoint.add(look.scale((side - 1) * 2.0D / 2.0D));
        FormationUtils.squareFormation(look, going, front, 2.0D, true);
        for (AbstractRecruitEntity recruit : going) recruit.setShouldBlock(false);
    }

    private void place(AbstractRecruitEntity recruit, Vec3 spot) {
        recruit.setHoldPos(this.surface(spot));
        recruit.setFollowState(3);
        recruit.isInFormation = true;
        recruit.holdFormation = false;
    }

    private Vec3 surface(Vec3 spot) {
        BlockPos ground = FormationUtils.getPositionOrSurface(this.leader.level(), BlockPos.containing(spot.x, spot.y, spot.z));
        return Vec3.atBottomCenterOf(ground);
    }

    private void stopBombardment() {
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (recruit instanceof SiegeEngineerEntity engineer && engineer.getShouldStrategicFire()) engineer.setShouldStrategicFire(false);
        }
    }

    ///////////////////////////////////HELPERS/////////////////////////////////////////

    private boolean isOnCatapult(AbstractRecruitEntity recruit) {
        Entity vehicle = recruit.getVehicle();
        return recruit instanceof SiegeEngineerEntity && vehicle != null && Catapult.isCatapult(vehicle);
    }

    private List<SiegeEngineerEntity> catapultEngineers() {
        List<SiegeEngineerEntity> engineers = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (recruit instanceof SiegeEngineerEntity engineer && this.isOnCatapult(engineer)) engineers.add(engineer);
        }
        return engineers;
    }

    private List<AbstractRecruitEntity> fighters() {
        List<AbstractRecruitEntity> fighters = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role != ArmyRole.SIEGE && role != ArmyRole.SUPPORT) fighters.add(recruit);
        }
        return fighters;
    }

    /** Own soldiers in the claim: they are what the siege counts. */
    private List<AbstractRecruitEntity> inside() {
        List<AbstractRecruitEntity> inside = new ArrayList<>();
        if (this.scout == null) return inside;
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (this.scout.contains(recruit.position())) inside.add(recruit);
        }
        if (this.scout.contains(this.leader.position())) inside.add(this.leader);
        return inside;
    }

    /** The whole army is not enough any more to keep the threshold in the claim. Only the risky ones try anyway. */
    private boolean tooFewToHold() {
        if (this.risk() == CommanderRisk.RISKY) return false;
        return this.brain.army.presentCount() + 1 < this.threshold() + 1;
    }

    /** Enemies in sight in the claim or up to this far outside of it. */
    private List<LivingEntity> enemiesAtClaim(double margin) {
        List<LivingEntity> found = new ArrayList<>();
        RecruitsClaim claim = this.claim();
        if (claim == null || this.scout == null || !(this.leader.level() instanceof ServerLevel level)) return found;
        int chunks = (int) Math.ceil(margin / 16.0D);
        List<AbstractRecruitEntity> own = this.brain.army.units();
        AABB area = this.claimBox(claim, margin);
        for (LivingEntity candidate : level.getEntitiesOfClass(LivingEntity.class, area, LivingEntity::isAlive)) {
            if (candidate == this.leader || !this.leader.shouldAttack(candidate)) continue;
            if (CommanderBrain.isCivilian(candidate)) continue; // spared: they are worth the claim
            if (!this.scout.isNear(candidate.position(), chunks)) continue;
            if (EnemyPicture.isSeen(this.leader, own, candidate)) found.add(candidate);
        }
        return found;
    }

    /** Enemies seen close to the camp or the battery: a sally of the defenders. Looks every two seconds. */
    private boolean campAttacked() {
        if (!this.timeToLook() || this.camp == null || !(this.leader.level() instanceof ServerLevel level)) return false;
        List<Vec3> spots = new ArrayList<>();
        spots.add(this.camp);
        for (SiegeEngineerEntity engineer : this.catapultEngineers()) spots.add(engineer.position());

        List<AbstractRecruitEntity> own = this.brain.army.units();
        AABB area = new AABB(this.camp, this.camp).inflate(CAMP_ALERT + 64.0D, 24.0D, CAMP_ALERT + 64.0D);
        for (LivingEntity candidate : level.getEntitiesOfClass(LivingEntity.class, area, LivingEntity::isAlive)) {
            if (candidate == this.leader || !this.leader.shouldAttack(candidate) || CommanderBrain.isCivilian(candidate)) continue;
            boolean close = false;
            for (Vec3 spot : spots) {
                if (candidate.position().distanceTo(spot) <= CAMP_ALERT) {
                    close = true;
                    break;
                }
            }
            if (close && EnemyPicture.isSeen(this.leader, own, candidate)) {
                this.leader.enemyArmy = null;
                return true;
            }
        }
        return false;
    }

    /** Our faction is allied with this one. */
    private boolean isAlly(String faction) {
        Team team = this.leader.getTeam();
        if (team == null || FactionEvents.recruitsDiplomacyManager == null) return false;
        if (team.getName().equals(faction)) return false;
        return FactionEvents.recruitsDiplomacyManager.getRelation(team.getName(), faction) == RecruitsDiplomacyManager.DiplomacyStatus.ALLY;
    }

    /** Claims of factions at war with ours, except the one besieged. */
    private List<RecruitsClaim> otherHostileClaims() {
        List<RecruitsClaim> hostile = new ArrayList<>();
        Team team = this.leader.getTeam();
        if (team == null || ClaimEvents.recruitsClaimManager == null || FactionEvents.recruitsDiplomacyManager == null) return hostile;
        for (RecruitsClaim claim : ClaimEvents.recruitsClaimManager.getAllClaims()) {
            if (claim == null || claim.isRemoved || claim.getOwnerFaction() == null || claim.getUUID().equals(this.claimId)) continue;
            if (FactionEvents.recruitsDiplomacyManager.getRelation(team.getName(), claim.getOwnerFactionStringID())
                    == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY) {
                hostile.add(claim);
            }
        }
        return hostile;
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

    ///////////////////////////////////STATUS/////////////////////////////////////////

    /** For the status tab of the commander. */
    public void writeStatus(CompoundTag tag) {
        tag.putString("Phase", this.fsm.get().name());
        RecruitsClaim claim = this.claim();
        tag.putString("Claim", claim != null ? claim.getName() : "?");
        if (this.estimate != null) {
            tag.putInt("Chance", this.estimate.percent());
            tag.putString("Reason", Component.Serializer.toJson(this.estimate.reason));
        }
        tag.putInt("Defenders", this.defenderEstimate);
        tag.putString("Access", this.scout == null ? "" : this.wall.getAccess().name());
        tag.putInt("Thickness", this.wall.getThickness());
        if (this.leader.level() instanceof ServerLevel level && this.wall.getAccess() == WallScout.Access.BREACH) {
            tag.putBoolean("BreachOpen", this.wall.isBreachOpen(level));
        }
        int ammo = 0;
        for (SiegeEngineerEntity engineer : this.catapultEngineers()) ammo += wallAmmo(engineer);
        tag.putInt("Ammo", ammo);
        tag.putInt("Inside", this.inside().size());
        tag.putInt("Needed", this.needed());
        if (claim != null) {
            tag.putBoolean("UnderSiege", claim.isUnderSiege);
            tag.putInt("Health", claim.getHealth());
        }
    }

    ///////////////////////////////////DATA/////////////////////////////////////////

    public void save(CompoundTag nbt) {
        if (this.claimId == null || !this.isActive()) return;
        CompoundTag tag = new CompoundTag();
        tag.putUUID("Claim", this.claimId);
        if (this.ownerAtStart != null) tag.putString("Owner", this.ownerAtStart);
        if (this.home != null) {
            tag.putDouble("HomeX", this.home.x);
            tag.putDouble("HomeY", this.home.y);
            tag.putDouble("HomeZ", this.home.z);
        }
        if (this.camp != null) {
            tag.putDouble("CampX", this.camp.x);
            tag.putDouble("CampY", this.camp.y);
            tag.putDouble("CampZ", this.camp.z);
        }
        // a journey out of the world saves and loads him: on the way home he must go on home
        tag.putBoolean("Returning", this.fsm.is(Phase.RETURN) || this.fsm.is(Phase.WITHDRAW));
        nbt.put("SiegeMission", tag);
    }

    /** @return true if a mission was loaded; it goes on from the camp with a new look at the claim */
    public boolean load(CompoundTag nbt) {
        if (!nbt.contains("SiegeMission")) return false;
        CompoundTag tag = nbt.getCompound("SiegeMission");
        if (!tag.hasUUID("Claim")) return false;
        this.claimId = tag.getUUID("Claim");
        this.ownerAtStart = tag.contains("Owner") ? tag.getString("Owner") : null;
        this.home = tag.contains("HomeX") ? new Vec3(tag.getDouble("HomeX"), tag.getDouble("HomeY"), tag.getDouble("HomeZ")) : null;
        this.camp = tag.contains("CampX") ? new Vec3(tag.getDouble("CampX"), tag.getDouble("CampY"), tag.getDouble("CampZ")) : null;
        this.resumeReturning = tag.getBoolean("Returning");
        this.resumed = true;
        this.scout = null;
        this.fsm.set(Phase.VALIDATE);
        return true;
    }
}
