package com.talhanation.recruits.entities.ai.commander.battle;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.fsm.IState;
import com.talhanation.recruits.entities.ai.commander.fsm.StateMachine;
import com.talhanation.recruits.util.FormationUtils;
import com.talhanation.recruits.util.RecruitCommanderUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ToolActions;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * A field battle. Every look the commander decides what fits the situation ({@link #decide()}), the state machine
 * keeps every state a few seconds so the army does not flip back and forth.
 * <pre>
 * enemy seen further than 40 -----------------------------> MOVE_IN (straight to 40 blocks before him, no
 *                                                           forming on the way; he may drop out of sight)
 * only monsters ------------------------------------------> HOLD (square, "hold": strike who comes, run after nobody)
 * ordered, or clearly stronger --- enemy further than 30 --> APPROACH (line, no stop) --> CHARGE
 *                              \-- enemy within 30 -------> CHARGE (everybody: attack order on his enemy)
 * enemies on several sides -------------------------------> HOLD (square of the whole army on one spot)
 * clearly weaker and not yet in reach --------------------> WITHDRAW (run, shields down, no stand)
 * order HOLD ---------------------------------------------> HOLD (line) ---- enemy at the line --> ENGAGE in place
 * about as strong ----------------------------------------> ADVANCE (slowly, shields up, archers behind) --> ENGAGE
 * ENGAGE, CHARGE --- enemy flees: he is let go, nobody pursues ---> REFORM --> won
 * </pre>
 * The brain starts a battle with {@link #start} and asks {@link #result()} until it is over.
 */
public final class CommanderBattle {
    public enum Phase { IDLE, ASSESS, MOVE_IN, HOLD, ADVANCE, APPROACH, CHARGE, ENGAGE, WITHDRAW, REFORM }

    public enum Result { RUNNING, WON, LOST }

    /** The look around and the choice of targets run every this many ticks ... */
    private static final int ASSESS_INTERVAL = 40;
    /** ... and this often once the armies fight, so nobody stands around without an enemy for long. */
    private static final int ENGAGE_INTERVAL = 20;
    /** Shorter than this a state does not last (ticks): 5 seconds between two states. */
    private static final int MIN_DWELL = 100;
    /** An enemy seen further away than this: the army goes straight to this distance first (blocks) ... */
    private static final double MOVE_IN_RANGE = 40.0D;
    /** ... and stands this much inside it when it gets there, so it does not stop right at the edge (blocks) ... */
    private static final double MOVE_IN_MARGIN = 6.0D;
    /** ... out of sight, it goes this close to where he was seen last to find him again (blocks) ... */
    private static final double MOVE_IN_SEARCH = 8.0D;
    /** ... its goal follows the enemy only once he moved this far (blocks) ... */
    private static final double MOVE_IN_RETARGET = 12.0D;
    /** ... and it gives up after this long (ticks). */
    private static final int MOVE_IN_MAX_TICKS = 90 * 20;
    private static final double SPACING = 1.75D;
    /** In the melee the infantry closes ranks ("Tight"), shoulder to shoulder. */
    private static final double TIGHT_SPACING = 1.2D;
    /** In the melee the line works its way forward this far per look (blocks): slowly, together, shields up. */
    private static final double PUSH_STEP = 3.0D;
    /** It stops when the nearest enemy is this close in front of it (blocks): that is the fight. */
    private static final double PUSH_CONTACT = 2.5D;
    /** The enemy stands more than this many degrees beside the line: it turns toward him. */
    private static final double PUSH_TURN_DEGREES = 35.0D;
    /** The archers stand this far behind the last row on foot. */
    private static final double RANGED_BEHIND = 7.0D;
    /** The commander stands this far behind his archers. */
    private static final double COMMANDER_BEHIND = 4.0D;
    /** The cavalry stands this far outside the ends of the line. */
    private static final double FLANK_GAP = 6.0D;
    /** A clearly stronger army goes in formation up to this distance, then everybody charges (blocks). */
    private static final double CHARGE_DISTANCE = 30.0D;
    /** The line meets the enemy at this distance: the melee starts (blocks, measured toward the enemy). */
    private static final double CONTACT_DISTANCE = 14.0D;
    /** A weaker army gives way only while the enemy is further than this; closer it fights (blocks). */
    private static final double ESCAPE_DISTANCE = 12.0D;
    /** The enemy backs off this far beyond the contact distance: the melee is over, the army decides anew. */
    private static final double BREAK_OFF_MARGIN = 10.0D;
    /**
     * Under fire the shields go up, and a raised shield slows its bearer to about half. So that the line stays a
     * line, everybody on foot without a shield walks at this pace then.
     */
    private static final float SHIELD_PACE = 0.55F;
    /** An enemy who fights in melee this close: shield down, fight him (blocks, squared). */
    private static final double MELEE_NEAR_SQR = 6.0D * 6.0D;
    /** Any enemy this close, also an archer (blocks, squared). */
    private static final double ANY_NEAR_SQR = 3.0D * 3.0D;
    /** Hit by an arrow or bolt: the shield stays up this long (ticks). */
    private static final int SHOT_AT_TICKS = 5 * 20;
    /** One step of the slowly advancing line (blocks) ... */
    private static final double STEP = 8.0D;
    /** ... and at most this long while the enemy is still far away, also when approaching. */
    private static final double MAX_STEP = 20.0D;
    private static final int STEP_MAX_TICKS = 6 * 20;
    /** The approaching line moves on this far every second, without waiting for anybody (blocks). */
    private static final double APPROACH_STEP = 5.0D;
    /** A withdrawal is over at this distance to the enemy (blocks) ... */
    private static final double WITHDRAW_SAFE = 48.0D;
    /** ... the army runs this far at a time ... */
    private static final double WITHDRAW_LEG = 24.0D;
    /** ... at this pace ... */
    private static final float WITHDRAW_PACE = 1.3F;
    /** ... and gives the battle up after this long at the latest (ticks). */
    private static final int WITHDRAW_MAX_TICKS = 60 * 20;
    private static final int REFORM_MAX_TICKS = 10 * 20;
    /** A soldier this close to his place stands in the line (blocks, squared). */
    private static final double IN_LINE_SQR = 3.0D * 3.0D;
    /** How many looks of the enemy center are kept to see whether he flees. */
    private static final int MOVEMENT_SAMPLES = 5;
    /** Monsters this close are a threat: the army holds against them (blocks). */
    private static final double MONSTERS_NEAR = 24.0D;
    /** No monster that close for this long, or the hold lasted this long: the monsters are left alone (ticks). */
    private static final int MONSTERS_CALM_TICKS = 5 * 20;
    private static final int MONSTERS_MAX_TICKS = 30 * 20;
    /** Enemies this close count for whether the army is surrounded (blocks). */
    private static final double SURROUND_RANGE = 32.0D;
    /** Surrounded: the enemies around the army leave no empty sector wider than this. */
    private static final double SURROUND_MAX_GAP = Math.toRadians(200.0D);
    /** The square of the whole army, spacing (blocks). */
    private static final double SQUARE_SPACING = 2.0D;
    /** This share of the army stays with the commander as his guard, see {@link #guardCommander} ... */
    private static final double GUARD_SHARE = 0.15D;
    /** ... and this share once he is badly wounded: he stays and fights, with more men around him. */
    private static final double WOUNDED_GUARD_SHARE = 0.30D;
    /** With fewer soldiers he has no guard: every man is needed in the line. */
    private static final int GUARD_MIN_ARMY = 4;
    /** The guards stand this far around him (blocks) ... */
    private static final double GUARD_RADIUS = 2.5D;
    /** ... and fight who comes this close to him (blocks, squared). */
    private static final double GUARD_REACH_SQR = 10.0D * 10.0D;
    /** In the melee a soldier further from his enemy than this walks to him first (blocks, squared). */
    private static final double CLOSE_IN_SQR = 16.0D * 16.0D;
    /** Further than the half width of the line plus this from the middle of the army a soldier straggles (blocks). */
    private static final double STRAGGLE_MARGIN = 8.0D;
    /** ... and is back with them this much closer (blocks). */
    private static final double STRAGGLE_BACK = 4.0D;
    /** A straggler runs back at this pace, shield down. */
    private static final float STRAGGLER_PACE = 1.3F;
    /** The way the shields face is renewed every round; it holds this long (ticks). */
    private static final long SHIELD_FACING_TICKS = 30L;
    /** Cannon balls are watched this far around the army (blocks) ... */
    private static final double CANNON_WATCH = 64.0D;
    /** ... whoever stands this close to where one will come down gets out of the way (blocks) ... */
    private static final double CANNON_RADIUS = 3.0D;
    /** ... by at most this many steps (blocks), more is not worth it ... */
    private static final double CANNON_MAX_STEP = 4.0D;
    /** ... and stays there until the ball is down, this long at most (ticks). */
    private static final int CANNON_DODGE_TICKS = 2 * 20;
    /** The flight of a ball is followed this many ticks ahead. */
    private static final int CANNON_FLIGHT_TICKS = 80;
    /** Fall of a ball per tick, when it cannot be measured yet. */
    private static final double CANNON_GRAVITY = 0.05D;

    private final CommanderBrain brain;
    private final CommanderEntity leader;
    private final StateMachine<CommanderBattle, Phase> fsm;
    private final EnemyPicture enemy = new EnemyPicture();
    private final Deque<Vec3> enemyCenters = new ArrayDeque<>();
    /** The guard of the commander: never in the line, never in the charge. See {@link #guardCommander}. */
    private final Set<UUID> guards = new HashSet<>();
    /** Soldiers a mission uses elsewhere (e.g. on the wall at a ladder): not in the line, not in the charge. */
    private final Set<UUID> detached = new HashSet<>();
    /** Entity ids of the soldiers sent at the enemy, see {@link #closeIn}. */
    private final Set<Integer> released = new HashSet<>();
    /** Entity id of a soldier -> game time until which his shield stays up, see {@link #updateShields}. */
    private final Map<Integer, Long> shotAt = new HashMap<>();
    /** Entity id -> where he stepped out of the way of a cannon ball, and until when, see {@link #dodgeCannonBalls}. */
    private final Map<Integer, Vec3> dodgeSpot = new HashMap<>();
    private final Map<Integer, Long> dodgeUntil = new HashMap<>();
    /** Entity id of a cannon ball -> game time and vertical speed when last seen, to measure its fall. */
    private final Map<Integer, double[]> ballSeen = new HashMap<>();

    private Result result = Result.RUNNING;
    private CommanderRisk risk = CommanderRisk.NORMAL;
    /** Hold the line, never advance (enemy action HOLD). */
    private boolean holdOnly;
    /** The army may give the battle up. */
    private boolean allowWithdraw = true;
    /** The line holds where it stands, also in the melee: order HOLD, the square. */
    private boolean holdGround;
    /** HOLD as a square of the whole army on one spot (monsters, surrounded) instead of a line. */
    private boolean square;
    /** The shape HOLD formed last, see {@link #square}. */
    private boolean formedSquare;
    /** Where the square stands; it does not wander with the army. */
    @Nullable
    private Vec3 squareCenter;
    private boolean surrounded;
    private boolean wounded;
    /** Nobody fights, advances or pursues outside of it. Null: no limit. */
    @Nullable
    private Predicate<Vec3> zone;
    private boolean reportedStart;

    private double ratio = 1.0D;
    private int assessTicks;
    private int emptyLooks;
    /** Front center of the line. */
    @Nullable
    private Vec3 anchor;
    /** From the line to the enemy, level. */
    private Vec3 forward = new Vec3(1.0D, 0.0D, 0.0D);
    private int stepTicks;
    /** Where the enemy was seen last: the army goes there also when he is out of sight for a moment. */
    @Nullable
    private Vec3 lastEnemyCenter;
    /** The goal of {@link Phase#MOVE_IN}. */
    @Nullable
    private Vec3 moveInGoal;
    /** Ticks since a monster came within {@link #MONSTERS_NEAR}. */
    private int calmTicks;
    /** Game time the enemy was seen last, see {@link #enemyGone()}. */
    private long lastSeenAt;
    /** Out of sight this long, the enemy is gone - not after two looks: a tree or a hill hides him a while. */
    private static final int GONE_TICKS = 10 * 20;
    /** Monsters that do not come: the army goes this close to them (blocks), within reach of the line. */
    private static final double MONSTERS_APPROACH = 12.0D;
    /** Where the withdrawing army runs to. */
    @Nullable
    private Vec3 withdrawTo;

    public CommanderBattle(CommanderBrain brain, CommanderEntity leader) {
        this.brain = brain;
        this.leader = leader;
        this.fsm = new StateMachine<>(Phase.class, this, Phase.IDLE);
        this.fsm.add(Phase.IDLE, battle -> null);
        this.fsm.add(Phase.ASSESS, new Assess());
        this.fsm.add(Phase.MOVE_IN, new MoveIn());
        this.fsm.add(Phase.HOLD, new Hold());
        this.fsm.add(Phase.ADVANCE, new Advance(false));
        this.fsm.add(Phase.APPROACH, new Advance(true));
        this.fsm.add(Phase.CHARGE, new Charge());
        this.fsm.add(Phase.ENGAGE, new Engage());
        this.fsm.add(Phase.WITHDRAW, new Withdraw());
        this.fsm.add(Phase.REFORM, new Reform());
        this.fsm.onChange((from, to) -> {
            // the end is told as won or lost
            if (to != Phase.IDLE) this.brain.reportState("battle", to, this.describe(to));
        });
    }

    ///////////////////////////////////CONTROL/////////////////////////////////////////

    /**
     * @param holdOnly      hold the line, never advance
     * @param allowWithdraw false: the battle is fought to the end
     * @param zone          only enemies in it count, and nobody leaves it; null: no limit
     */
    public void start(CommanderRisk risk, boolean holdOnly, boolean allowWithdraw, @Nullable Predicate<Vec3> zone) {
        this.risk = risk;
        this.zone = zone;
        this.holdOnly = holdOnly;
        this.allowWithdraw = allowWithdraw;
        this.result = Result.RUNNING;
        this.wounded = false;
        this.reportedStart = false;
        this.emptyLooks = 0;
        this.lastSeenAt = this.leader.level().getGameTime();
        this.assessTicks = ASSESS_INTERVAL; // look at once
        this.enemyCenters.clear();
        this.shotAt.clear();
        this.released.clear();
        this.guards.clear();
        this.detached.clear();
        this.dodgeSpot.clear();
        this.dodgeUntil.clear();
        this.ballSeen.clear();
        this.enemy.order(null);
        this.anchor = null;
        this.squareCenter = null;
        this.withdrawTo = null;
        this.lastEnemyCenter = null;
        this.moveInGoal = null;
        this.fsm.set(Phase.IDLE);
        this.fsm.force(Phase.ASSESS);
    }

    /**
     * Order of the owner: attack this one and his side. The commander goes at them whatever the strength, also
     * when his aggro state would leave them alone.
     */
    public void orderAttack(LivingEntity target) {
        this.enemy.order(target);
        this.assessTicks = ASSESS_INTERVAL; // look at once
    }

    /** These soldiers are not part of the battle; the mission leads them itself. Replaces the earlier set. */
    public void setDetached(java.util.Collection<UUID> soldiers) {
        this.detached.clear();
        this.detached.addAll(soldiers);
    }

    /** Ends the battle at once, e.g. on an order of the owner. The soldiers are left as they are. */
    public void stop() {
        this.fsm.force(Phase.IDLE);
    }

    public void tick() {
        if (this.fsm.is(Phase.IDLE)) return;
        if (!(this.leader.level() instanceof ServerLevel level)) return;

        this.assessTicks += CommanderBrain.INTERVAL;
        if (this.assessTicks >= (this.engaged() ? ENGAGE_INTERVAL : ASSESS_INTERVAL)) {
            this.assessTicks = 0;
            this.look(level);
        }
        this.fsm.tick(CommanderBrain.INTERVAL);
        if (!this.fsm.is(Phase.IDLE)) {
            this.updateShields(level.getGameTime());
            this.guardCommander();
            this.dodgeCannonBalls(level, level.getGameTime());
        }
    }

    public Result result() {
        return this.result;
    }

    public boolean isRunning() {
        return !this.fsm.is(Phase.IDLE);
    }

    public Phase getPhase() {
        return this.fsm.get();
    }

    /** The ratio of strength at the last look. */
    public double getRatio() {
        return this.ratio;
    }

    /**
     * The commander is badly wounded: he does not fall back, he takes more men as his guard and fights on.
     */
    public void onCommanderWounded() {
        if (this.wounded) return;
        this.wounded = true;
        this.brain.tell(true, "chat.recruits.text.commander_battle_wounded",
                "%s: I am badly wounded. More men guard me, we fight on.", this.leader.getName().getString());
        this.chooseGuards();
    }

    /** A short reason for the chat, see {@link CommanderBrain#reportState}. */
    private String describe(Phase phase) {
        String r = String.format("%.1f", this.ratio);
        return switch (phase) {
            case ASSESS -> "enemy in sight";
            case MOVE_IN -> this.enemy.isEmpty() ? "enemy out of sight, going to where he was seen"
                    : "enemy far away, going straight to " + (int) MOVE_IN_RANGE + " blocks before him";
            case HOLD -> this.square ? (this.enemy.isOnlyMonsters() ? "monsters, square, hold" : "surrounded, square, hold")
                    : "order hold, the line stands";
            case ADVANCE -> "about as strong, slow advance, shields up, ratio " + r;
            case APPROACH -> this.enemy.isOrdered() ? "ordered attack, advancing in formation" : "stronger, advancing in formation, ratio " + r;
            case CHARGE -> this.enemy.isOrdered() ? "ordered attack, everybody charges" : "stronger, everybody charges, ratio " + r;
            case ENGAGE -> this.holdGround ? "melee, the line holds its ground" : "melee, the line pushes";
            case WITHDRAW -> "too strong, we fall back, ratio " + r;
            case REFORM -> "enemy gone, forming up";
            default -> "";
        };
    }

    ///////////////////////////////////LOOK/////////////////////////////////////////

    private void look(ServerLevel level) {
        List<AbstractRecruitEntity> own = this.brain.army.units();
        this.enemy.update(level, this.leader, own, this.zone, this.brain::ignores);

        if (this.enemy.isEmpty()) {
            this.emptyLooks++;
            return;
        }
        this.emptyLooks = 0;
        this.lastSeenAt = level.getGameTime();

        List<LivingEntity> ownFighters = new ArrayList<>(own);
        ownFighters.add(this.leader);
        this.ratio = ForceEstimator.ratio(ownFighters, this.enemy.target());

        Vec3 center = this.enemy.targetCenter();
        if (center != null) {
            this.lastEnemyCenter = center;
            this.enemyCenters.addLast(center);
            while (this.enemyCenters.size() > MOVEMENT_SAMPLES) this.enemyCenters.removeFirst();
        }
        this.surrounded = this.computeSurrounded(EnemyPicture.center(own, this.leader.position()));

        this.chooseGuards();
        if (this.fsm.is(Phase.CHARGE)) {
            TargetAssigner.assign(this.fighters(), this.enemy.target(), false);
            this.closeIn();
            this.followCharge();
        } else if (this.fsm.is(Phase.ENGAGE)) {
            TargetAssigner.assign(this.fighters(), this.enemy.target(), this.enemy.isOnlyMonsters());
            this.closeIn();
            this.pushLine();
        } else if (!this.fsm.is(Phase.WITHDRAW) && !this.fsm.is(Phase.MOVE_IN)) {
            // in the line or the square only the archers have targets, the others strike who comes within reach
            TargetAssigner.assign(this.shooters(), this.enemy.target(), this.enemy.isOnlyMonsters());
            this.holdMeleeTargets();
        }
    }

    /**
     * What fits the situation now (A6, A10, A24, F3-F7):
     * <ul>
     *     <li>only monsters: hold in a square, strike who comes</li>
     *     <li>ordered, or clearly stronger: in formation up to 30 blocks, then everybody charges</li>
     *     <li>enemies on several sides: a square of the whole army</li>
     *     <li>clearly weaker and the enemy not yet in reach: withdraw</li>
     *     <li>otherwise: the line - it waits when the order is to hold, else it advances
     *     slowly; at the enemy it fights</li>
     * </ul>
     */
    private Phase decide() {
        double gap = this.gap();
        // far away: first straight there, the line forms only within 40 blocks - else it forms again and again
        // while he is still out of reach (and often out of sight)
        boolean weak = this.allowWithdraw && this.ratio < this.risk.withdrawBelow && !this.enemy.isOrdered();
        if (gap > MOVE_IN_RANGE && !this.holdOnly && !weak && !this.onlyMonsters()) return Phase.MOVE_IN;
        if (this.onlyMonsters()) {
            this.square = true;
            this.holdGround = true;
            return Phase.HOLD;
        }
        boolean ordered = this.enemy.isOrdered();
        if (ordered || (!this.holdOnly && this.ratio >= this.risk.attackFrom)) {
            this.holdGround = false;
            return gap <= CHARGE_DISTANCE ? Phase.CHARGE : Phase.APPROACH;
        }
        if (this.surrounded) {
            this.square = true;
            this.holdGround = true;
            return Phase.HOLD;
        }
        if (this.allowWithdraw && this.ratio < this.risk.withdrawBelow && gap > ESCAPE_DISTANCE) return Phase.WITHDRAW;
        this.square = false;
        this.holdGround = this.holdOnly;
        if (gap <= CONTACT_DISTANCE) return Phase.ENGAGE;
        return this.holdGround ? Phase.HOLD : Phase.ADVANCE;
    }

    /** The enemies close by leave no wide empty sector around the army: they are on several sides. */
    private boolean computeSurrounded(Vec3 center) {
        List<Double> angles = new ArrayList<>();
        double rangeSqr = SURROUND_RANGE * SURROUND_RANGE;
        for (LivingEntity enemy : this.enemy.all()) {
            double dx = enemy.getX() - center.x;
            double dz = enemy.getZ() - center.z;
            if (dx * dx + dz * dz > rangeSqr) continue;
            angles.add(Math.atan2(dz, dx));
        }
        if (angles.size() < 3) return false;
        angles.sort(Double::compare);
        double maxGap = 2.0D * Math.PI - (angles.get(angles.size() - 1) - angles.get(0));
        for (int i = 1; i < angles.size(); i++) maxGap = Math.max(maxGap, angles.get(i) - angles.get(i - 1));
        return maxGap < SURROUND_MAX_GAP;
    }

    /**
     * The attack goal of a soldier only starts within 32 blocks and when he sees his enemy. Whoever is further away,
     * or has a house between them, walks to where his enemy stands; close enough, the attack goal takes over. His
     * place is moved with the enemy every look.
     */
    private void closeIn() {
        for (AbstractRecruitEntity recruit : this.troops()) {
            if (!this.released.contains(recruit.getId())) continue;
            // archers and horse archers keep their distance and shoot, the bow goal does that
            if (ArmyRole.of(recruit).shoots()) continue;
            LivingEntity target = recruit.getTarget();
            if (target == null || !target.isAlive()) continue;
            boolean far = recruit.distanceToSqr(target) > CLOSE_IN_SQR || !recruit.getSensing().hasLineOfSight(target);
            if (!far && recruit.getFollowState() != 3) continue;
            // the place at the enemy: the attack goal still runs, it only fights around its place (20 blocks)
            recruit.setHoldPos(target.position());
            if (recruit.getFollowState() != 3) recruit.setFollowState(3);
            recruit.holdFormation = false;
            recruit.isInFormation = false;
        }
    }

    ///////////////////////////////////GUARD/////////////////////////////////////////

    /** The army without the guard of the commander: who stands in the line and charges. */
    private List<AbstractRecruitEntity> troops() {
        List<AbstractRecruitEntity> units = this.brain.army.units();
        if (this.guards.isEmpty() && this.detached.isEmpty()) return units;
        List<AbstractRecruitEntity> troops = new ArrayList<>(units.size());
        for (AbstractRecruitEntity recruit : units) {
            if (!this.guards.contains(recruit.getUUID()) && !this.detached.contains(recruit.getUUID())) troops.add(recruit);
        }
        return troops;
    }

    /**
     * About 15 % of the army stays with the commander so he is not the first to fall, 30 % once he is badly wounded:
     * the strongest - most health, armour and experience. Fallen guards are replaced at the next look; engineers and
     * companions never guard.
     */
    private void chooseGuards() {
        List<AbstractRecruitEntity> units = this.brain.army.units();
        double share = this.wounded ? WOUNDED_GUARD_SHARE : GUARD_SHARE;
        int wanted = units.size() < GUARD_MIN_ARMY ? 0 : (int) Math.ceil(units.size() * share);

        Set<UUID> present = new HashSet<>();
        for (AbstractRecruitEntity recruit : units) present.add(recruit.getUUID());
        this.guards.retainAll(present);
        if (this.guards.size() >= wanted) return;

        List<AbstractRecruitEntity> candidates = new ArrayList<>();
        for (AbstractRecruitEntity recruit : units) {
            if (this.guards.contains(recruit.getUUID()) || this.detached.contains(recruit.getUUID())) continue;
            ArmyRole role = ArmyRole.of(recruit);
            if (role == ArmyRole.SIEGE || role == ArmyRole.SUPPORT) continue;
            candidates.add(recruit);
        }
        candidates.sort((a, b) -> Double.compare(guardScore(b), guardScore(a)));
        for (int i = 0; i < candidates.size() && this.guards.size() < wanted; i++) {
            AbstractRecruitEntity guard = candidates.get(i);
            this.guards.add(guard.getUUID());
            this.released.remove(guard.getId());
            guard.setTarget(null);
        }
    }

    private static double guardScore(AbstractRecruitEntity recruit) {
        return recruit.getHealth() + recruit.getArmorValue() + recruit.getXpLevel() * 2.0D;
    }

    /**
     * The guard stands in a ring around the commander, wherever he is - behind the line, in the square,
     * withdrawing. It fights only who comes close to him and does not run after anybody.
     */
    private void guardCommander() {
        if (this.guards.isEmpty()) return;
        List<AbstractRecruitEntity> guard = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (this.guards.contains(recruit.getUUID())) guard.add(recruit);
        }
        if (guard.isEmpty()) return;

        Vec3 center = this.leader.position();
        LivingEntity threat = null;
        double threatSqr = GUARD_REACH_SQR;
        for (LivingEntity enemy : this.enemy.target()) {
            double distance = enemy.distanceToSqr(this.leader);
            if (distance < threatSqr) {
                threatSqr = distance;
                threat = enemy;
            }
        }

        // the ring opens toward the enemy: half the guard in front of him, the rest at his sides and back
        double start = Math.atan2(this.forward.z, this.forward.x);
        int size = guard.size();
        boolean running = this.fsm.is(Phase.WITHDRAW);
        for (int i = 0; i < size; i++) {
            AbstractRecruitEntity recruit = guard.get(i);
            double angle = start + (2.0D * Math.PI * i) / size;
            Vec3 spot = center.add(Math.cos(angle) * GUARD_RADIUS, 0.0D, Math.sin(angle) * GUARD_RADIUS);
            Vec3 hold = recruit.getHoldPos();
            if (hold == null || hold.distanceToSqr(spot) > 4.0D) {
                BlockPos ground = FormationUtils.getPositionOrSurface(this.leader.level(), BlockPos.containing(spot.x, spot.y, spot.z));
                recruit.setHoldPos(Vec3.atBottomCenterOf(ground));
            }
            if (recruit.getFollowState() != 3) recruit.setFollowState(3);
            recruit.holdFormation = false;
            recruit.isInFormation = false;
            recruit.moveSpeed = running ? WITHDRAW_PACE : 1.0F;

            LivingEntity target = recruit.getTarget();
            if (threat != null) {
                if (target == null || !target.isAlive() || target.distanceToSqr(this.leader) > GUARD_REACH_SQR) recruit.setTarget(threat);
            } else if (target != null && target.distanceToSqr(this.leader) > GUARD_REACH_SQR) {
                recruit.setTarget(null);
            }
        }
    }

    /** The armies fight, everybody has his own enemy. */
    private boolean engaged() {
        return this.fsm.is(Phase.ENGAGE) || this.fsm.is(Phase.CHARGE);
    }

    /**
     * In the line or the square a soldier on foot or horse fights only who stands right in front of him. An older
     * target further away would hold him: the attack goal comes before the walk to his place.
     */
    private void holdMeleeTargets() {
        double self = AbstractRecruitEntity.COMMANDED_SELF_DEFENCE * AbstractRecruitEntity.COMMANDED_SELF_DEFENCE;
        for (AbstractRecruitEntity recruit : this.troops()) {
            if (ArmyRole.of(recruit).shoots()) continue;
            LivingEntity target = recruit.getTarget();
            if (target != null && recruit.distanceToSqr(target) > self) recruit.setTarget(null);
        }
    }

    /** No enemy in sight for two looks in a row and for {@link #GONE_TICKS}. */
    private boolean enemyGone() {
        return this.emptyLooks >= 2 && this.leader.level().getGameTime() - this.lastSeenAt >= GONE_TICKS;
    }

    /**
     * Monsters, but no pillagers: those the square receives. Pillagers and the other illagers are an army that
     * shoots from afar - they are attacked like one (charge, approach), never waited for.
     */
    private boolean onlyMonsters() {
        return this.enemy.isOnlyMonsters() && !hasRaiders(this.enemy.all());
    }

    /** Pillagers and the other illagers are never left alone: they raid villages. */
    private static boolean hasRaiders(List<LivingEntity> enemies) {
        for (LivingEntity enemy : enemies) {
            if (enemy instanceof net.minecraft.world.entity.raid.Raider) return true;
        }
        return false;
    }

    /** Out of sight: first where he was seen last (MOVE_IN), only there and still nobody the battle is over. */
    private Phase searchOrReform() {
        return this.lastEnemyCenter != null ? Phase.MOVE_IN : Phase.REFORM;
    }

    /** The enemy group moves away from the line. */
    private boolean enemyFlees() {
        if (this.enemyCenters.size() < 3 || this.anchor == null) return false;
        double then = this.enemyCenters.getFirst().distanceTo(this.anchor);
        double now = this.enemyCenters.getLast().distanceTo(this.anchor);
        return now - then > 6.0D && now > 12.0D;
    }

    /** He flees: he is let go (A15), nobody runs after him. */
    private Phase letHimGo() {
        this.brain.letGo(this.enemy.target());
        this.brain.tell(false, "chat.recruits.text.commander_battle_let_go",
                "%s: The enemy flees, we let him go.", this.leader.getName().getString());
        return Phase.REFORM;
    }

    private double distanceToFront() {
        return this.enemy.distanceTo(this.front());
    }

    /**
     * How far the enemy front is from our line, measured toward the enemy. The line counts, not the one soldier
     * who stands furthest ahead - otherwise one straggler starts the melee for everybody.
     */
    private double gap() {
        if (this.anchor == null) return this.distanceToFront();
        double best = Double.MAX_VALUE;
        for (LivingEntity enemy : this.enemy.target()) {
            double ahead = (enemy.getX() - this.anchor.x) * this.forward.x + (enemy.getZ() - this.anchor.z) * this.forward.z;
            if (ahead < best) best = ahead;
        }
        return best == Double.MAX_VALUE ? Double.MAX_VALUE : Math.max(0.0D, best);
    }

    /** May the line move there: inside the zone, or - still outside of it - toward it. */
    private boolean mayStep(Vec3 next) {
        return this.zone == null || this.zone.test(next) || this.anchor == null || !this.zone.test(this.anchor);
    }

    ///////////////////////////////////STATES/////////////////////////////////////////

    /**
     * The enemy is further than 40 blocks: the army goes straight to 40 blocks before where he was seen last. The
     * soldiers walk directly to their places in the line there - nobody forms on the way. He may drop out of
     * sight meanwhile; only when the army is there and still sees nobody the battle is over.
     */
    private final class MoveIn implements IState<CommanderBattle, Phase> {
        @Override
        public void onEnter(CommanderBattle battle) {
            moveInGoal = null;
            RecruitCommanderUtil.setRecruitsMoveSpeed(troops(), 1.0F);
            this.aim();
        }

        @Override
        public Phase tick(CommanderBattle battle) {
            if (lastEnemyCenter == null) return enemyGone() ? Phase.REFORM : null;
            Vec3 ownCenter = EnemyPicture.center(troops(), leader.position());
            double distance = enemy.isEmpty() ? horizontal(ownCenter, lastEnemyCenter) : distanceToFront();
            // monsters (pillagers too) are fought up close: the army goes right to them
            double range = onlyMonsters() ? MONSTERS_NEAR : MOVE_IN_RANGE;
            if (!enemy.isEmpty() && distance <= range) {
                Phase next = decide();
                return next == Phase.MOVE_IN ? null : next;
            }
            boolean there = moveInGoal != null && horizontal(leader.position(), moveInGoal) < 8.0D;
            if ((there && enemyGone()) || fsm.ticksInState() >= MOVE_IN_MAX_TICKS) return Phase.REFORM;
            // still far, or he changed his mind: only a decision that is not "go there" (e.g. withdraw) counts
            if (!enemy.isEmpty()) {
                Phase next = decide();
                if (next != Phase.MOVE_IN) return next;
            }
            if (fsm.ticksInState() % ASSESS_INTERVAL == 0) this.aim();
            return null;
        }

        @Override
        public int minDwellTicks() {
            return MIN_DWELL;
        }

        /**
         * The goal 34 blocks before him - out of sight, close to where he was seen last, to find him again. Set again
         * only when he moved on, so nobody re-forms on the way.
         */
        private void aim() {
            if (lastEnemyCenter == null) return;
            Vec3 ownCenter = EnemyPicture.center(troops(), leader.position());
            Vec3 toward = level(lastEnemyCenter.subtract(ownCenter));
            double before = enemy.isEmpty() ? MOVE_IN_SEARCH : onlyMonsters() ? MONSTERS_APPROACH : MOVE_IN_RANGE - MOVE_IN_MARGIN;
            Vec3 goal = lastEnemyCenter.subtract(toward.scale(before));
            if (moveInGoal != null && horizontal(moveInGoal, goal) < MOVE_IN_RETARGET) return;
            // already closer than that: stay where we are
            if (horizontal(ownCenter, lastEnemyCenter) <= before) goal = ownCenter;
            // nobody leaves the zone (defending: the claim) - then straight to where he is, he stands in it
            if (zone != null && !zone.test(goal)) goal = lastEnemyCenter;
            moveInGoal = goal;
            forward = toward;
            anchor = goal;
            formLine(false);
        }
    }

    private final class Assess implements IState<CommanderBattle, Phase> {
        @Override
        public Phase tick(CommanderBattle battle) {
            if (enemyGone()) return end(Result.WON);
            if (enemy.isEmpty()) return null; // wait for the first look

            if (!reportedStart) {
                reportedStart = true;
                brain.tell(false, "chat.recruits.text.commander_battle_contact",
                        "%s: %s enemies in sight, ratio of strength %s.",
                        leader.getName().getString(), enemy.target().size(), String.format("%.1f", ratio));
            }
            // the line forms where the army stands, facing the enemy - no stop, the next state moves it at once
            Vec3 enemyCenter = enemy.targetCenter();
            Vec3 ownCenter = EnemyPicture.center(troops(), leader.position());
            if (enemyCenter != null) forward = level(enemyCenter.subtract(ownCenter));
            anchor = ownCenter.add(forward.scale(3.0D));
            return decide();
        }
    }

    /**
     * The army stands and lets the enemy come: a line toward him (order hold, high ground), or a square of the
     * whole army on one spot (monsters, surrounded). Everybody strikes who comes within reach, nobody runs after
     * anybody ("hold"); the archers shoot.
     */
    private final class Hold implements IState<CommanderBattle, Phase> {
        @Override
        public void onEnter(CommanderBattle battle) {
            calmTicks = 0;
            squareCenter = null;
            form();
        }

        @Override
        public Phase tick(CommanderBattle battle) {
            if (enemyGone()) return searchOrReform();
            if (enemy.isOnlyMonsters()) {
                // monsters that do not come - pillagers shooting from afar - the army goes to them
                calmTicks = distanceToFront() <= MONSTERS_NEAR ? 0 : calmTicks + CommanderBrain.INTERVAL;
                if (calmTicks >= MONSTERS_CALM_TICKS) return Phase.MOVE_IN;
                if (fsm.ticksInState() >= MONSTERS_MAX_TICKS && !hasRaiders(enemy.all())) {
                    brain.letGo(enemy.all());
                    return Phase.REFORM;
                }
            }
            Phase next = decide();
            if (next != Phase.HOLD) return next;
            if (square != formedSquare || fsm.ticksInState() % ASSESS_INTERVAL == 0) form();
            return null;
        }

        @Override
        public int minDwellTicks() {
            return MIN_DWELL;
        }

        private void form() {
            formedSquare = square;
            if (square) formSquare();
            else formLine(true);
        }
    }

    /**
     * The line moves toward the enemy. Slowly (about as strong): step by step, aligning after each, shields up,
     * the archers right behind the infantry. Approaching (stronger): without stopping, up to where everybody
     * charges.
     */
    private final class Advance implements IState<CommanderBattle, Phase> {
        private final boolean fast;
        private final Phase self;

        Advance(boolean fast) {
            this.fast = fast;
            this.self = fast ? Phase.APPROACH : Phase.ADVANCE;
        }

        @Override
        public void onEnter(CommanderBattle battle) {
            stepTicks = STEP_MAX_TICKS; // first step at once
        }

        @Override
        public Phase tick(CommanderBattle battle) {
            // out of sight on the way: go where he was seen, do not stop and form anew
            if (enemyGone()) return lastEnemyCenter != null ? Phase.MOVE_IN : Phase.REFORM;
            if (enemy.isEmpty()) return null; // one look without him: keep going
            Phase next = decide();
            if (next != this.self) return next;

            stepTicks += CommanderBrain.INTERVAL;
            boolean aligned = inLineShare() >= 0.6D;
            boolean due = this.fast ? stepTicks >= 20 : (aligned && stepTicks >= 20) || stepTicks >= STEP_MAX_TICKS;
            if (due) {
                stepTicks = 0;
                Vec3 enemyCenter = enemy.targetCenter();
                if (enemyCenter != null && anchor != null) forward = level(enemyCenter.subtract(anchor));
                if (anchor != null) {
                    double stop = this.fast ? CHARGE_DISTANCE : CONTACT_DISTANCE;
                    // far away long steps, close by short ones - the line never runs into the enemy unformed
                    // approaching the line walks on every second, about as far as a soldier walks in one
                    double step = this.fast ? APPROACH_STEP
                            : Math.max(STEP, Math.min(MAX_STEP, (gap() - stop) * 0.6D));
                    Vec3 next2 = anchor.add(forward.scale(step));
                    // at the edge of the zone the line stays and lets the enemy come
                    if (mayStep(next2)) anchor = next2;
                }
                formLine(true);
            }
            return null;
        }

        @Override
        public int minDwellTicks() {
            return MIN_DWELL;
        }
    }

    /**
     * Clearly stronger, or ordered: everybody gets the attack order - his enemy as target, and he goes where his
     * enemy is. The archers follow right behind the melee and shoot, the guard stays with the commander.
     */
    private final class Charge implements IState<CommanderBattle, Phase> {
        @Override
        public void onEnter(CommanderBattle battle) {
            List<AbstractRecruitEntity> units = troops();
            RecruitCommanderUtil.setRecruitsMoveSpeed(units, 1.0F);
            released.clear();
            for (AbstractRecruitEntity recruit : units) {
                ArmyRole role = ArmyRole.of(recruit);
                if (role.shoots() || role == ArmyRole.SIEGE || role == ArmyRole.SUPPORT) continue;
                recruit.holdFormation = false;
                recruit.isInFormation = false;
                recruit.setShouldBlock(false);
                released.add(recruit.getId());
            }
            TargetAssigner.assign(fighters(), enemy.target(), false);
            closeIn();
            followCharge();
        }

        @Override
        public Phase tick(CommanderBattle battle) {
            if (enemyGone()) return searchOrReform();
            if (enemyFlees()) return letHimGo();
            if (allowWithdraw && ratio < risk.withdrawBelow && gap() > ESCAPE_DISTANCE && !enemy.isOrdered()) return Phase.WITHDRAW;
            return null;
        }

        @Override
        public int minDwellTicks() {
            return MIN_DWELL;
        }
    }

    /**
     * The line meets the enemy: the infantry never runs off alone, it stays a closed line ("Hold", "Tight") that
     * works its way forward (see {@link #pushLine}) - or holds its ground. Only the riders go free.
     */
    private final class Engage implements IState<CommanderBattle, Phase> {
        @Override
        public void onEnter(CommanderBattle battle) {
            List<AbstractRecruitEntity> units = troops();
            RecruitCommanderUtil.setRecruitsMoveSpeed(units, 1.0F);
            released.clear();
            for (AbstractRecruitEntity recruit : units) {
                // holding its ground the whole line stays, the riders too
                if (holdGround || !ArmyRole.of(recruit).isMounted()) continue;
                recruit.holdFormation = false;
                recruit.isInFormation = false;
                recruit.setFollowState(0);
                released.add(recruit.getId());
            }
            if (anchor == null) anchor = leader.position();
            formLine(true);
            placeCommander();
            TargetAssigner.assign(fighters(), enemy.target(), enemy.isOnlyMonsters());
            closeIn();
        }

        @Override
        public Phase tick(CommanderBattle battle) {
            if (enemyGone()) return searchOrReform();
            if (enemyFlees()) return letHimGo();
            Phase next = decide();
            // stronger now: everybody at them; or the enemy stepped back: decide anew
            if (next == Phase.CHARGE || next == Phase.WITHDRAW || next == Phase.HOLD && square) return next;
            if (next != Phase.ENGAGE && gap() > CONTACT_DISTANCE + BREAK_OFF_MARGIN) return next;
            return null;
        }

        @Override
        public int minDwellTicks() {
            return MIN_DWELL;
        }
    }

    /** The battle is won: gather, shields down, and back to the brain. */
    private final class Reform implements IState<CommanderBattle, Phase> {
        @Override
        public void onEnter(CommanderBattle battle) {
            List<AbstractRecruitEntity> units = troops();
            RecruitCommanderUtil.setRecruitsClearTargets(units);
            released.clear();
            for (AbstractRecruitEntity recruit : units) {
                recruit.setShouldBlock(false);
                recruit.holdFormation = false;
            }
            if (!units.isEmpty()) {
                Vec3 look = Vec3.directionFromRotation(0.0F, leader.getYRot());
                FormationUtils.squareFormation(look, units, leader.position(), 2.0D, false);
            }
        }

        @Override
        public Phase tick(CommanderBattle battle) {
            if (inLineShare() < 0.8D && fsm.ticksInState() < REFORM_MAX_TICKS) return null;
            brain.tell(false, "chat.recruits.text.commander_battle_won",
                    "%s: The battle is won.", leader.getName().getString());
            return end(Result.WON);
        }
    }

    /**
     * Too strong an enemy, and he is not yet on us: the army flees - no standing, no turning round, shields
     * down - as fast as it can, until he is far enough away.
     */
    private final class Withdraw implements IState<CommanderBattle, Phase> {
        @Override
        public void onEnter(CommanderBattle battle) {
            Vec3 enemyCenter = enemy.targetCenter();
            Vec3 ownCenter = EnemyPicture.center(troops(), leader.position());
            if (enemyCenter != null) forward = level(enemyCenter.subtract(ownCenter));
            withdrawTo = ownCenter.subtract(forward.scale(WITHDRAW_LEG));
            released.clear();
            RecruitCommanderUtil.setRecruitsClearTargets(troops());
            run();

            BlockPos pos = leader.blockPosition();
            brain.tell(true, "chat.recruits.text.commander_battle_withdraw",
                    "%s: The enemy is too strong (ratio %s). We withdraw from %s, %s, %s.",
                    leader.getName().getString(), String.format("%.1f", ratio), pos.getX(), pos.getY(), pos.getZ());
        }

        @Override
        public Phase tick(CommanderBattle battle) {
            boolean safe = enemy.isEmpty() || distanceToFront() >= WITHDRAW_SAFE;
            if (safe || fsm.ticksInState() >= WITHDRAW_MAX_TICKS) {
                brain.tell(true, "chat.recruits.text.commander_battle_lost",
                        "%s: We have broken off the battle and fall back.", leader.getName().getString());
                return end(Result.LOST);
            }
            // there and the enemy still close: on, another leg
            if (withdrawTo != null && leader.position().distanceToSqr(withdrawTo) < 8.0D * 8.0D) {
                withdrawTo = withdrawTo.subtract(forward.scale(WITHDRAW_LEG));
                run();
            } else if (fsm.ticksInState() % ASSESS_INTERVAL == 0) {
                run();
            }
            return null;
        }

        private void run() {
            if (withdrawTo == null) return;
            List<AbstractRecruitEntity> troops = troops();
            Vec3 away = forward.scale(-1.0D);
            // a block of soldiers, its front away from the enemy; "hold": who passes an enemy strikes, nobody stops
            int side = Math.max(1, (int) Math.ceil(Math.sqrt(troops.size())));
            if (!troops.isEmpty()) FormationUtils.squareFormation(away, troops, withdrawTo.add(away.scale(side * SQUARE_SPACING / 2.0D)), SQUARE_SPACING, true);
            for (AbstractRecruitEntity recruit : troops) recruit.moveSpeed = WITHDRAW_PACE;
            anchor = withdrawTo;
            BlockPos ground = FormationUtils.getPositionOrSurface(leader.level(), BlockPos.containing(withdrawTo.x, withdrawTo.y, withdrawTo.z));
            leader.setHoldPos(Vec3.atBottomCenterOf(ground));
            if (leader.getFollowState() != 3) leader.setFollowState(3);
        }
    }

    ///////////////////////////////////FORMATIONS/////////////////////////////////////////

    /**
     * The battle line across the way to the enemy.
     * <pre>
     *            enemy
     *   cav   [ shields      ]   cav
     *         [ infantry     ]
     *         [ archers      ]      7 blocks behind
     *            commander          4 blocks behind
     *         [ engineers, others ]
     * </pre>
     * The shields are raised by {@link #updateShields}; who has none walks at the pace of the shields then.
     * @param hold the soldiers on foot do not leave their place for an enemy
     */
    private void formLine(boolean hold) {
        if (this.anchor == null) return;
        List<AbstractRecruitEntity> front = new ArrayList<>();
        List<AbstractRecruitEntity> ranged = new ArrayList<>();
        List<AbstractRecruitEntity> riders = new ArrayList<>();
        List<AbstractRecruitEntity> rear = new ArrayList<>();
        List<AbstractRecruitEntity> infantry = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.troops()) {
            if (this.released.contains(recruit.getId())) continue; // charging riders are not in the line
            switch (ArmyRole.of(recruit)) {
                case SHIELD -> front.add(recruit);
                case INFANTRY -> infantry.add(recruit);
                case RANGED -> ranged.add(recruit);
                case CAVALRY, HORSE_ARCHER -> riders.add(recruit);
                default -> rear.add(recruit);
            }
        }
        front.addAll(infantry); // shields fill the first row(s)

        int width = this.lineWidth(Math.max(front.size(), ranged.size()));
        Vec3 left = new Vec3(-this.forward.z, 0.0D, this.forward.x);
        double rowDepth = SPACING * 1.75D;
        int frontRows = front.isEmpty() ? 0 : (front.size() + width - 1) / width;

        Vec3 rangedPos = this.anchor.subtract(this.forward.scale(frontRows * rowDepth + (front.isEmpty() ? 0.0D : RANGED_BEHIND)));
        int rangedRows = ranged.isEmpty() ? 0 : (ranged.size() + width - 1) / width;
        Vec3 rearPos = rangedPos.subtract(this.forward.scale(rangedRows * rowDepth + COMMANDER_BEHIND + 3.0D));

        // in the melee the infantry closes ranks
        double frontSpacing = this.fsm.is(Phase.ENGAGE) ? TIGHT_SPACING : SPACING;
        if (!front.isEmpty()) FormationUtils.lineFormation(this.forward, front, this.anchor, width, frontSpacing, hold);
        if (!ranged.isEmpty()) FormationUtils.lineFormation(this.forward, ranged, rangedPos, width, SPACING, true);
        if (!rear.isEmpty()) FormationUtils.lineFormation(this.forward, rear, rearPos, width, SPACING, true);

        if (!riders.isEmpty()) {
            double flank = width * SPACING / 2.0D + FLANK_GAP;
            int half = (riders.size() + 1) / 2;
            int flankWidth = Math.max(2, (int) Math.ceil(Math.sqrt(half)));
            FormationUtils.lineFormation(this.forward, riders.subList(0, half), this.anchor.add(left.scale(flank)), flankWidth, 2.0D, hold);
            if (half < riders.size()) {
                FormationUtils.lineFormation(this.forward, riders.subList(half, riders.size()), this.anchor.subtract(left.scale(flank)), flankWidth, 2.0D, hold);
            }
        }

        boolean shieldPace = this.shieldLineUp();
        for (AbstractRecruitEntity recruit : this.troops()) {
            if (this.released.contains(recruit.getId())) continue;
            boolean slow = shieldPace && !ArmyRole.of(recruit).isMounted() && !hasShield(recruit);
            recruit.moveSpeed = slow ? SHIELD_PACE : 1.0F;
        }
        this.placeCommander();
    }

    /**
     * The whole army in one square on one spot, the commander and his guard in its middle (A10, A24). "Hold":
     * everybody strikes who comes within reach, nobody leaves his place for an enemy.
     */
    private void formSquare() {
        List<AbstractRecruitEntity> units = new ArrayList<>(this.troops());
        units.removeIf(recruit -> this.released.contains(recruit.getId()));
        if (this.squareCenter == null) this.squareCenter = EnemyPicture.center(units, this.leader.position());
        Vec3 look = this.forward;
        if (!units.isEmpty()) {
            int side = (int) Math.ceil(Math.sqrt(units.size()));
            Vec3 front = this.squareCenter.add(look.scale((side - 1) * SQUARE_SPACING / 2.0D));
            FormationUtils.squareFormation(look, units, front, SQUARE_SPACING, true);
            for (AbstractRecruitEntity recruit : units) recruit.moveSpeed = 1.0F;
        }
        BlockPos ground = FormationUtils.getPositionOrSurface(this.leader.level(),
                BlockPos.containing(this.squareCenter.x, this.squareCenter.y, this.squareCenter.z));
        this.leader.setHoldPos(Vec3.atBottomCenterOf(ground));
        if (this.leader.getFollowState() != 3) this.leader.setFollowState(3);
    }

    /**
     * In the charge the line is gone: its middle is where the melee is. The archers stay right behind it in a row,
     * the commander behind them.
     */
    private void followCharge() {
        List<AbstractRecruitEntity> melee = new ArrayList<>();
        List<AbstractRecruitEntity> ranged = new ArrayList<>();
        List<AbstractRecruitEntity> rear = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.troops()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (this.released.contains(recruit.getId())) melee.add(recruit);
            else if (role.shoots() && !role.isMounted()) ranged.add(recruit);
            else if (!role.shoots()) rear.add(recruit);
        }
        Vec3 enemyCenter = this.enemy.targetCenter();
        Vec3 meleeCenter = EnemyPicture.center(melee, this.anchor != null ? this.anchor : this.leader.position());
        if (enemyCenter != null) {
            Vec3 toward = new Vec3(enemyCenter.x - meleeCenter.x, 0.0D, enemyCenter.z - meleeCenter.z);
            if (toward.lengthSqr() > 1.0D) this.forward = toward.normalize();
        }
        this.anchor = meleeCenter;
        int width = this.lineWidth(ranged.size());
        Vec3 rangedPos = meleeCenter.subtract(this.forward.scale(RANGED_BEHIND));
        if (!ranged.isEmpty()) FormationUtils.lineFormation(this.forward, ranged, rangedPos, width, SPACING, true);
        if (!rear.isEmpty()) {
            FormationUtils.lineFormation(this.forward, rear, rangedPos.subtract(this.forward.scale(COMMANDER_BEHIND + 4.0D)), width, SPACING, true);
        }
        BlockPos ground = FormationUtils.getPositionOrSurface(this.leader.level(),
                BlockPos.containing(rangedPos.x - this.forward.x * COMMANDER_BEHIND, rangedPos.y, rangedPos.z - this.forward.z * COMMANDER_BEHIND));
        this.leader.setHoldPos(Vec3.atBottomCenterOf(ground));
        if (this.leader.getFollowState() != 3) this.leader.setFollowState(3);
    }

    ///////////////////////////////////SHIELDS/////////////////////////////////////////

    /**
     * The line has its shields up: advancing slowly always (F4), standing or approaching when the enemy shoots.
     * Never when it withdraws (F15): a raised shield is slow, the army flees.
     */
    private boolean shieldLineUp() {
        Phase phase = this.fsm.get();
        if (phase == Phase.ADVANCE) return true;
        boolean enemyShoots = this.enemy.targetShooters() > 0;
        return enemyShoots && (phase == Phase.HOLD || phase == Phase.APPROACH || phase == Phase.ASSESS);
    }

    /**
     * Shields up when the line advances or is shot at, down for whoever has an enemy in front of him and for all
     * while the army withdraws.
     * In the melee only who was hit by an arrow or bolt a moment ago and is not fighting yet. Runs every round, not
     * only every look: a volley must not wait 2 seconds.
     */
    private void updateShields(long gameTime) {
        boolean lineUp = this.shieldLineUp();
        boolean running = this.fsm.is(Phase.WITHDRAW);
        List<LivingEntity> enemies = this.enemy.target();
        List<AbstractRecruitEntity> troops = this.troops();
        Vec3 center = EnemyPicture.center(troops, this.leader.position());
        double halfWidth = this.lineWidth(troops.size()) * SPACING / 2.0D;

        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (this.detached.contains(recruit.getUUID())) continue;
            ArmyRole role = ArmyRole.of(recruit);
            if (role.shoots() || !(role.isMelee() || role.isMounted())) continue;

            // far from the others and not fighting: shield down and back at a run, see AbstractRecruitEntity#isStraggling
            if (!running && !this.guards.contains(recruit.getUUID()) && !this.released.contains(recruit.getId())
                    && straggles(recruit, center, halfWidth + (role.isMounted() ? FLANK_GAP + STRAGGLE_MARGIN : STRAGGLE_MARGIN))) {
                if (recruit.getShouldBlock()) recruit.setShouldBlock(false);
                recruit.moveSpeed = STRAGGLER_PACE;
                continue;
            }

            DamageSource last = recruit.getLastDamageSource();
            if (last != null && last.is(DamageTypeTags.IS_PROJECTILE)) this.shotAt.put(recruit.getId(), gameTime + SHOT_AT_TICKS);
            Long until = this.shotAt.get(recruit.getId());
            boolean shot = until != null && gameTime < until;

            boolean up = false;
            if (!running && !this.fsm.is(Phase.REFORM) && !enemyInFront(recruit, enemies)) up = shot || lineUp;
            if (recruit.getShouldBlock() != up) recruit.setShouldBlock(up);
            // the shield toward the enemy; in the melee toward his own enemy
            LivingEntity target = recruit.getTarget();
            if (up && (!this.engaged() || target == null || !target.isAlive())) {
                recruit.faceWithShield(this.forward, gameTime + SHIELD_FACING_TICKS);
            }
        }
    }

    /**
     * Further than this from the middle of the army: straggling (hysteresis, see {@link #STRAGGLE_BACK}). Who
     * fights his enemy does not straggle, he is where the fight is.
     */
    private static boolean straggles(AbstractRecruitEntity recruit, Vec3 center, double limit) {
        LivingEntity target = recruit.getTarget();
        if (target != null && target.isAlive()) {
            recruit.setStraggling(false);
            return false;
        }
        double dx = center.x - recruit.getX();
        double dz = center.z - recruit.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        boolean straggling = recruit.isStraggling() ? distance > limit - STRAGGLE_BACK : distance > limit;
        recruit.setStraggling(straggling);
        return straggling;
    }

    /** An enemy right in front of him: he must fight, not hide behind his shield. */
    private static boolean enemyInFront(AbstractRecruitEntity recruit, List<LivingEntity> enemies) {
        for (LivingEntity enemy : enemies) {
            double distance = recruit.distanceToSqr(enemy);
            if (distance <= ANY_NEAR_SQR) return true;
            if (distance <= MELEE_NEAR_SQR && !ArmyRole.of(enemy).shoots()) return true;
        }
        return false;
    }

    private static boolean hasShield(AbstractRecruitEntity recruit) {
        ItemStack offhand = recruit.getOffhandItem();
        return !offhand.isEmpty() && offhand.canPerformAction(ToolActions.SHIELD_BLOCK);
    }

    ///////////////////////////////////CANNON BALLS/////////////////////////////////////////

    /**
     * Cannon balls of Small Ships (F13): where a ball will come down is worked out from its flight. Whoever stands
     * there takes the shortest way out - a few steps back, away from the enemy, or a few steps to the side - and
     * stays there until the ball is down. Nobody else moves. Dependency free: the balls are known by the namespace of
     * their entity type.
     */
    private void dodgeCannonBalls(ServerLevel level, long gameTime) {
        List<AbstractRecruitEntity> units = this.brain.army.units();
        if (units.isEmpty() && this.dodgeUntil.isEmpty()) return;
        Vec3 center = EnemyPicture.center(units, this.leader.position());
        AABB area = new AABB(center, center).inflate(CANNON_WATCH);
        List<Entity> balls = level.getEntitiesOfClass(Entity.class, area, CommanderBattle::isCannonBall);

        List<LivingEntity> people = new ArrayList<>(units);
        people.add(this.leader);
        Set<Integer> seen = new HashSet<>();
        for (Entity ball : balls) {
            seen.add(ball.getId());
            Vec3 impact = this.impactOf(ball, center.y, gameTime);
            if (impact == null) continue;
            for (LivingEntity person : people) {
                if (this.dodgeUntil.getOrDefault(person.getId(), 0L) > gameTime) continue;
                double dx = person.getX() - impact.x;
                double dz = person.getZ() - impact.z;
                if (dx * dx + dz * dz > CANNON_RADIUS * CANNON_RADIUS) continue;
                Vec3 spot = this.wayOut(level, person, impact, ball.getDeltaMovement());
                if (spot == null) continue; // no way out in a few steps: he stays, the shield is all he has
                this.dodgeSpot.put(person.getId(), spot);
                this.dodgeUntil.put(person.getId(), gameTime + CANNON_DODGE_TICKS);
            }
        }
        this.ballSeen.keySet().retainAll(seen);

        if (this.dodgeUntil.isEmpty()) return;
        for (LivingEntity person : people) {
            Long until = this.dodgeUntil.get(person.getId());
            if (until == null || gameTime >= until) continue;
            Vec3 spot = this.dodgeSpot.get(person.getId());
            if (spot == null || !(person instanceof AbstractRecruitEntity recruit)) continue;
            recruit.setHoldPos(spot);
            if (recruit.getFollowState() != 3) recruit.setFollowState(3);
        }
        this.dodgeUntil.values().removeIf(until -> until <= gameTime);
        this.dodgeSpot.keySet().retainAll(this.dodgeUntil.keySet());
    }

    /**
     * Where the ball comes down at the height of the army: its flight followed tick by tick, its fall measured
     * between two rounds. Null: it does not come down near here, or it is still rising out of the watch area.
     */
    @Nullable
    private Vec3 impactOf(Entity ball, double groundY, long gameTime) {
        Vec3 motion = ball.getDeltaMovement();
        double gravity = CANNON_GRAVITY;
        double[] last = this.ballSeen.get(ball.getId());
        if (last != null && gameTime > last[0]) {
            double measured = (last[1] - motion.y) / (gameTime - last[0]);
            if (measured > 0.001D && measured < 0.2D) gravity = measured;
        }
        this.ballSeen.put(ball.getId(), new double[]{gameTime, motion.y});

        double x = ball.getX();
        double y = ball.getY();
        double z = ball.getZ();
        double vy = motion.y;
        for (int t = 0; t < CANNON_FLIGHT_TICKS; t++) {
            x += motion.x;
            y += vy;
            z += motion.z;
            vy -= gravity;
            if (vy < 0.0D && y <= groundY + 1.0D) return new Vec3(x, groundY, z);
        }
        return null;
    }

    /**
     * The shortest way out of the place where the ball comes down: a few steps back (away from the enemy), or to
     * one side of its flight. Only to ground he can stand on, not into water.
     */
    @Nullable
    private Vec3 wayOut(ServerLevel level, LivingEntity person, Vec3 impact, Vec3 ballMotion) {
        Vec3 flight = new Vec3(ballMotion.x, 0.0D, ballMotion.z);
        Vec3 side = flight.lengthSqr() < 0.01D ? new Vec3(-this.forward.z, 0.0D, this.forward.x)
                : new Vec3(-flight.z, 0.0D, flight.x).normalize();
        Vec3[] ways = {this.forward.scale(-1.0D), side, side.scale(-1.0D)};
        Vec3 best = null;
        double bestSteps = Double.MAX_VALUE;
        for (Vec3 way : ways) {
            for (double steps = 1.0D; steps <= CANNON_MAX_STEP && steps < bestSteps; steps += 1.0D) {
                Vec3 spot = person.position().add(way.scale(steps));
                double dx = spot.x - impact.x;
                double dz = spot.z - impact.z;
                if (dx * dx + dz * dz <= CANNON_RADIUS * CANNON_RADIUS) continue;
                BlockPos ground = FormationUtils.getPositionOrSurface(level, BlockPos.containing(spot.x, spot.y, spot.z));
                if (Math.abs(ground.getY() - person.getBlockY()) > 2 || !level.getFluidState(ground).isEmpty()) break;
                best = Vec3.atBottomCenterOf(ground);
                bestSteps = steps;
                break;
            }
        }
        return best;
    }

    private static boolean isCannonBall(Entity entity) {
        if (!entity.isAlive()) return false;
        ResourceLocation key = EntityType.getKey(entity.getType());
        if (key == null || !"smallships".equals(key.getNamespace())) return false;
        String path = key.getPath();
        return entity instanceof Projectile || path.contains("ball") || path.contains("shot");
    }

    ///////////////////////////////////LINE/////////////////////////////////////////

    /**
     * The melee: the line works its way toward the enemy, a few blocks per look, closed and holding its places - the
     * soldiers strike who comes within reach and run after nobody. At the enemy it stops; if he steps back it
     * follows, if he goes round it, it turns. Archers, the rear and the commander keep right behind it. Holding
     * its ground ({@link #holdGround}) it does not move, it only turns.
     */
    private void pushLine() {
        if (this.anchor == null) return;
        List<LivingEntity> enemies = this.enemy.target();
        Vec3 center = this.enemy.targetCenter();
        if (center != null) {
            Vec3 toward = new Vec3(center.x - this.anchor.x, 0.0D, center.z - this.anchor.z);
            if (toward.lengthSqr() > 1.0D) {
                toward = toward.normalize();
                double cos = toward.x * this.forward.x + toward.z * this.forward.z;
                if (cos < Math.cos(Math.toRadians(PUSH_TURN_DEGREES))) this.forward = toward;
            }
        }
        if (!this.holdGround) {
            // how far the nearest enemy stands in front of the line
            double ahead = Double.MAX_VALUE;
            for (LivingEntity enemy : enemies) {
                double along = (enemy.getX() - this.anchor.x) * this.forward.x + (enemy.getZ() - this.anchor.z) * this.forward.z;
                if (along > -2.0D) ahead = Math.min(ahead, along);
            }
            if (ahead != Double.MAX_VALUE && ahead > PUSH_CONTACT) {
                Vec3 next = this.anchor.add(this.forward.scale(Math.min(PUSH_STEP, ahead - PUSH_CONTACT)));
                if (this.mayStep(next)) this.anchor = next;
            }
        }
        this.formLine(true);
    }

    /** Behind his archers. In the square in its middle. */
    private void placeCommander() {
        if (this.anchor == null) return;
        double back = this.backOfLine() + COMMANDER_BEHIND;
        Vec3 spot = this.anchor.subtract(this.forward.scale(back));
        BlockPos ground = FormationUtils.getPositionOrSurface(this.leader.level(), BlockPos.containing(spot.x, spot.y, spot.z));
        // never into the water: the nearest dry ground behind the line instead
        ground = com.talhanation.recruits.entities.ai.commander.claim.ClaimScout.dryGround(this.leader.level(), ground, 8);
        this.leader.setHoldPos(Vec3.atBottomCenterOf(ground));
        if (this.leader.getFollowState() != 3) this.leader.setFollowState(3);
    }

    /** How far behind the front the archers end. */
    private double backOfLine() {
        int front = 0;
        int ranged = 0;
        for (AbstractRecruitEntity recruit : this.troops()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role.isMelee()) front++;
            else if (role == ArmyRole.RANGED) ranged++;
        }
        int width = this.lineWidth(Math.max(front, ranged));
        double rowDepth = SPACING * 1.75D;
        int frontRows = (front + width - 1) / width;
        int rangedRows = (ranged + width - 1) / width;
        return frontRows * rowDepth + (front > 0 ? RANGED_BEHIND : 0.0D) + rangedRows * rowDepth;
    }

    /** About two rows deep, but never narrower than 6 or wider than 30. */
    private int lineWidth(int units) {
        return Math.max(6, Math.min(30, (units + 1) / 2));
    }

    /** The soldiers in the front row(s), whose distance to the enemy counts. */
    private List<AbstractRecruitEntity> front() {
        List<AbstractRecruitEntity> front = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.troops()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role.isMelee() || role.isMounted()) front.add(recruit);
        }
        return front.isEmpty() ? this.troops() : front;
    }

    /** Who shoots: archers, crossbowmen, horse archers. */
    private List<AbstractRecruitEntity> shooters() {
        List<AbstractRecruitEntity> shooters = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.troops()) {
            if (ArmyRole.of(recruit).shoots()) shooters.add(recruit);
        }
        return shooters;
    }

    /** Who fights: everybody but engineers and companions. */
    private List<AbstractRecruitEntity> fighters() {
        List<AbstractRecruitEntity> fighters = new ArrayList<>();
        for (AbstractRecruitEntity recruit : this.troops()) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role != ArmyRole.SIEGE && role != ArmyRole.SUPPORT) fighters.add(recruit);
        }
        return fighters;
    }

    /** 0..1: how many soldiers stand at their place in the line. */
    private double inLineShare() {
        List<AbstractRecruitEntity> units = this.troops();
        if (units.isEmpty()) return 1.0D;
        int inLine = 0;
        for (AbstractRecruitEntity recruit : units) {
            Vec3 hold = recruit.getHoldPos();
            if (hold == null) continue;
            double dx = hold.x - recruit.getX();
            double dz = hold.z - recruit.getZ();
            if (dx * dx + dz * dz <= IN_LINE_SQR) inLine++;
        }
        return (double) inLine / units.size();
    }

    private static double horizontal(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static Vec3 level(Vec3 direction) {
        Vec3 flat = new Vec3(direction.x, 0.0D, direction.z);
        double length = flat.length();
        return length < 0.01D ? new Vec3(1.0D, 0.0D, 0.0D) : flat.scale(1.0D / length);
    }

    private Phase end(Result result) {
        this.result = result;
        return Phase.IDLE;
    }
}
