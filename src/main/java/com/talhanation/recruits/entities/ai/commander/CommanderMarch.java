package com.talhanation.recruits.entities.ai.commander;

import com.talhanation.recruits.entities.AbstractLeaderEntity;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.SiegeEngineerEntity;
import com.talhanation.recruits.entities.ai.commander.fsm.IState;
import com.talhanation.recruits.entities.ai.commander.fsm.StateMachine;
import com.talhanation.recruits.util.FormationUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.List;

/**
 * How the commander and his army get from A to B together. The mission says where to
 * ({@link AbstractLeaderEntity#currentWaypoint}) and when ({@link #formUp}, {@link #start}, {@link #halt}); the
 * march keeps the army in a column behind the commander, waits for those who fall behind and reports the arrival
 * ({@link #hasArrived()}).
 * <pre>
 * HALT    -- formUp() --------------> FORM_UP   army in place         --> HALT (formed)
 * HALT    -- start() ---------------> MARCH     at the waypoint       --> HALT (arrived)
 * MARCH   -- army torn apart -------> REGROUP   closed up / gave up   --> MARCH
 * MARCH   -- no way for 15 seconds -> STUCK     a step to the side    --> MARCH
 * </pre>
 * Without an order of his own the commander still walks - after his owner, to a position, to the upkeep - and the
 * army goes with him in the same column ({@link #escort()}).
 */
public final class CommanderMarch {
    public enum Phase { HALT, FORM_UP, MARCH, REGROUP, STUCK }

    /** Soldiers per row of the marching column, at least. */
    private static final int COLUMN_WIDTH = 5;
    private static final double COLUMN_SPACING = 1.75D;
    /** The column starts this far behind the commander. */
    private static final double COLUMN_DISTANCE = 3.0D;
    /** The soldiers get new places only when the commander moved this far (blocks, squared) - not every second. */
    private static final double FORMATION_STEP_SQR = 3.0D * 3.0D;
    /** Below this share of soldiers in their place the commander stops and waits ... */
    private static final double COHESION_REGROUP = 0.70D;
    /** ... until this share is back. The gap between both keeps him from stopping every few steps. */
    private static final double COHESION_READY = 0.85D;
    /** After a stop he marches at least this long before he stops again. */
    private static final int MARCH_MIN_TICKS = 100;
    private static final int REGROUP_MAX_TICKS = 90 * 20;
    private static final int STUCK_AFTER_TICKS = 15 * 20;
    private static final int STUCK_SIDESTEP_TICKS = 3 * 20;
    private static final double STUCK_SIDESTEP = 8.0D;
    /**
     * Up to this far from his place in the column a soldier counts as marching in it (blocks, squared): he walks a
     * little slower than the commander ({@link #IN_COLUMN_PACE}), so he does not run ahead and wait at every new
     * place but walks evenly behind him.
     */
    private static final double PACE_IN_COLUMN_SQR = 6.0D * 6.0D;
    /** Further away than this he fell behind and walks faster (blocks, squared); in between, as fast as the commander. */
    private static final double PACE_BEHIND_SQR = 12.0D * 12.0D;
    private static final float IN_COLUMN_PACE = 0.85F;
    /** How much faster a soldier who fell behind walks. */
    private static final float CATCH_UP = 0.3F;
    /** Following his owner or walking to a position the commander walks at about this pace. */
    private static final float ESCORT_PACE = 1.0F;
    /**
     * With siege weapons or ground cannons in the army nobody marches faster than this: the engines drive at their
     * own speed, the column and the commander keep to it. Whoever fell behind still catches up ({@link #CATCH_UP}).
     */
    private static final float ENGINE_PACE = 0.45F;
    /**
     * The commander is too far ahead when fewer than this share of his soldiers is within reach of him: the length
     * of the column plus {@link #BEHIND_MARGIN} blocks. He waits ...
     */
    private static final double BEHIND_SHARE_WAIT = 0.6D;
    /** ... until this share has closed up again. */
    private static final double BEHIND_SHARE_GO = 0.85D;
    private static final double BEHIND_MARGIN = 10.0D;
    /** Following his owner he waits this long at most, then goes on for a while before he waits again. */
    private static final int ESCORT_WAIT_MAX_TICKS = 30 * 20;
    private static final int ESCORT_WAIT_PAUSE_TICKS = 20 * 20;

    private final CommanderBrain brain;
    private final CommanderEntity leader;
    private final StateMachine<CommanderMarch, Phase> fsm;

    private boolean formed;
    private boolean arrived;
    private int formUpLimit;
    private boolean formUpReport;
    private int moveTicks;
    @Nullable
    private Vec3 lastFormation;
    /** What the progress below was measured against. */
    @Nullable
    private BlockPos target;
    private double bestDistance = Double.MAX_VALUE;
    private int noProgressTicks;
    private int stuckRounds;
    private boolean stuckReported;
    /** Escort: where the commander stood when his direction was taken last, and that direction. */
    @Nullable
    private Vec3 escortFrom;
    @Nullable
    private Vec3 escortDirection;
    private int escortWaitTicks;
    private int escortPauseTicks;

    CommanderMarch(CommanderBrain brain, CommanderEntity leader) {
        this.brain = brain;
        this.leader = leader;
        this.fsm = new StateMachine<>(Phase.class, this, Phase.HALT);
        this.fsm.add(Phase.HALT, march -> null);
        this.fsm.add(Phase.FORM_UP, new FormUp());
        this.fsm.add(Phase.MARCH, new March());
        this.fsm.add(Phase.REGROUP, new Regroup());
        this.fsm.add(Phase.STUCK, new Stuck());
    }

    ///////////////////////////////////ORDERS OF THE MISSION/////////////////////////////////////////

    /**
     * The army falls in behind the commander, he waits for it.
     * @param limitTicks how long he waits for soldiers who are not here (yet); who is here has to be in place anyway
     * @param report     tell the owner if he marches off without some of them
     */
    public void formUp(int limitTicks, boolean report) {
        this.formed = false;
        this.arrived = false;
        this.formUpLimit = limitTicks;
        this.formUpReport = report;
        this.fsm.set(Phase.HALT); // also when he is forming up already: start over
        this.fsm.force(Phase.FORM_UP);
    }

    /** Off to the current waypoint of the commander. */
    public void start() {
        this.arrived = false;
        this.fsm.force(Phase.MARCH);
    }

    /** @param stand true: the commander holds the spot he is on. false: somebody else moves him (the fight, the upkeep, his owner) */
    public void halt(boolean stand) {
        this.fsm.force(Phase.HALT);
        this.leader.getNavigation().stop();
        if (stand) this.stand();
    }

    public void tick() {
        this.fsm.tick(CommanderBrain.INTERVAL);
    }

    /**
     * The commander has no order of his own, somebody else moves him (his owner, a position, the upkeep, wander):
     * the army follows him in its column, facing where he goes. Every round while the march is halted; a new
     * formation only when he moved a few blocks, see {@link #formation}.
     */
    public void escort() {
        if (!this.fsm.is(Phase.HALT)) return;
        Vec3 pos = this.leader.position();
        boolean first = this.escortFrom == null;
        if (first) this.escortFrom = pos;
        double dx = pos.x - this.escortFrom.x;
        double dz = pos.z - this.escortFrom.z;
        double moved = Math.sqrt(dx * dx + dz * dz);
        if (moved >= 1.5D) {
            this.escortDirection = new Vec3(dx / moved, 0.0D, dz / moved);
            this.escortFrom = pos;
        }
        Vec3 forward = this.escortDirection != null ? this.escortDirection : Vec3.directionFromRotation(0.0F, this.leader.getYRot());
        this.formation(first, forward, this.hasEngines() ? Math.min(ESCORT_PACE, ENGINE_PACE) : ESCORT_PACE);
        this.escortWait();
    }

    /**
     * Too far ahead of his army, the commander stands until it closed up (see {@link CommanderEntity#travel}): his
     * owner or his order moves him, so he cannot be stopped any other way. Not for ever - a soldier who cannot come
     * must not hold him: after half a minute he goes on and waits again only a while later.
     */
    private void escortWait() {
        if (this.escortPauseTicks > 0) this.escortPauseTicks -= CommanderBrain.INTERVAL;
        boolean waiting = this.leader.waitForArmy;
        if (waiting) {
            this.escortWaitTicks += CommanderBrain.INTERVAL;
            if (!this.armyBehind(BEHIND_SHARE_GO)) {
                waiting = false;
            } else if (this.escortWaitTicks >= ESCORT_WAIT_MAX_TICKS) {
                waiting = false;
                this.escortPauseTicks = ESCORT_WAIT_PAUSE_TICKS;
            }
        } else if (this.escortPauseTicks <= 0 && this.armyBehind(BEHIND_SHARE_WAIT)) {
            waiting = true;
            this.escortWaitTicks = 0;
        }
        this.leader.waitForArmy = waiting;
    }

    /** He no longer walks with his army (a mission, a fight, an order): he does not wait for it either. */
    public void stopEscortWait() {
        this.leader.waitForArmy = false;
        this.escortWaitTicks = 0;
        this.escortPauseTicks = 0;
    }

    /**
     * Fewer than this share of the soldiers who are here is near the commander: within the length of the column
     * behind him and a margin. The column is not counted as torn apart as long as everybody is somewhere in it.
     */
    private boolean armyBehind(double share) {
        List<AbstractRecruitEntity> units = this.brain.army.units();
        if (units.isEmpty()) return false;
        int width = Math.max(COLUMN_WIDTH, (int) Math.ceil(Math.sqrt(units.size())));
        int rows = (units.size() + width - 1) / width;
        double reach = COLUMN_DISTANCE + rows * COLUMN_SPACING + BEHIND_MARGIN;
        double reachSqr = reach * reach;
        int near = 0;
        for (AbstractRecruitEntity recruit : units) {
            boolean close = recruit.distanceToSqr(this.leader) <= reachSqr;
            // the engines are few but cannot be left behind: one of them far back is enough to wait
            if (!close && isEngine(recruit)) return true;
            if (close) near++;
        }
        return near < units.size() * share;
    }

    /** A siege engineer on his siege weapon or ground cannon. */
    private static boolean isEngine(AbstractRecruitEntity recruit) {
        return recruit instanceof SiegeEngineerEntity engineer && engineer.drivesEngine();
    }

    private boolean hasEngines() {
        for (AbstractRecruitEntity recruit : this.brain.army.units()) {
            if (isEngine(recruit)) return true;
        }
        return false;
    }

    /** The next {@link #escort()} forms the army at once, e.g. after a mission or a fight. */
    public void resetEscort() {
        this.escortFrom = null;
        this.escortDirection = null;
        this.lastFormation = null;
    }

    public boolean isFormed() {
        return this.formed;
    }

    public boolean hasArrived() {
        return this.arrived;
    }

    public boolean isHalted() {
        return this.fsm.is(Phase.HALT);
    }

    /** The commander himself is walking. */
    public boolean isWalking() {
        return this.fsm.is(Phase.MARCH) || this.fsm.is(Phase.STUCK);
    }

    public Phase getPhase() {
        return this.fsm.get();
    }

    ///////////////////////////////////STATES/////////////////////////////////////////

    private final class FormUp implements IState<CommanderMarch, Phase> {
        @Override
        public void onEnter(CommanderMarch march) {
            leader.getNavigation().stop();
            stand();
            formation(true);
        }

        @Override
        public Phase tick(CommanderMarch march) {
            int ticks = fsm.ticksInState();
            ArmyTracker army = brain.army;

            // latecomers get a place too
            if (ticks % 100 == 0) formation(true);

            boolean complete = army.presentShare() >= COHESION_READY;
            boolean inPlace = army.cohesion() >= COHESION_READY;
            // wait for who is not here until the limit, and for who is here but not in place a good while longer
            if (!complete && ticks < formUpLimit) return null;
            if (!inPlace && ticks < Math.max(formUpLimit, REGROUP_MAX_TICKS)) return null;

            if (!inPlace) army.giveUpStragglers();
            if (!complete && formUpReport) {
                brain.tell(false, "chat.recruits.text.commander_form_up_timeout",
                        "%s: Marching with %s of %s soldiers, the others did not show up.",
                        leader.getName().getString(), army.presentCount(), army.size());
            }
            formed = true;
            return Phase.HALT;
        }
    }

    private final class March implements IState<CommanderMarch, Phase> {
        @Override
        public void onEnter(CommanderMarch march) {
            if (leader.getFollowState() != 0) leader.setFollowState(0); // the hold position goal must not pull him back
            moveTicks = 20; // set off with the first round
        }

        @Override
        public Phase tick(CommanderMarch march) {
            if (leader.currentWaypoint == null) return Phase.HALT;
            leader.refreshCurrentWaypointY();
            BlockPos waypoint = leader.currentWaypoint;
            if (!waypoint.equals(target)) {
                target = waypoint;
                bestDistance = Double.MAX_VALUE;
                noProgressTicks = 0;
                stuckRounds = 0;
                stuckReported = false;
            }

            double distanceSqr = leader.distanceToSqr(waypoint.getX(), waypoint.getY(), waypoint.getZ());
            if (distanceSqr <= leader.getDistanceToReachWaypoint()) {
                leader.getNavigation().stop();
                arrived = true;
                return Phase.HALT;
            }

            if (fsm.ticksInState() >= MARCH_MIN_TICKS && brain.army.cohesion() < COHESION_REGROUP) return Phase.REGROUP;
            // he walked away from his column: stop and let it close up
            if (fsm.ticksInState() >= 40 && armyBehind(BEHIND_SHARE_WAIT)) return Phase.REGROUP;

            // stuck is not coming closer, not standing still: at a wall he may walk up and down for ever
            double distance = Math.sqrt(distanceSqr);
            if (distance < bestDistance - 1.0D) {
                bestDistance = distance;
                noProgressTicks = 0;
            } else {
                noProgressTicks += CommanderBrain.INTERVAL;
                if (noProgressTicks >= STUCK_AFTER_TICKS) return Phase.STUCK;
            }

            moveTicks += CommanderBrain.INTERVAL;
            if (moveTicks >= 20) {
                moveTicks = 0;
                leader.getNavigation().moveTo(waypoint.getX(), waypoint.getY(), waypoint.getZ(), speed());
            }
            formation(false);
            return null;
        }
    }

    private final class Regroup implements IState<CommanderMarch, Phase> {
        @Override
        public void onEnter(CommanderMarch march) {
            leader.getNavigation().stop();
            stand();
            formation(true);
        }

        @Override
        public Phase tick(CommanderMarch march) {
            if (brain.army.cohesion() >= COHESION_READY && !armyBehind(BEHIND_SHARE_GO)) return Phase.MARCH;
            if (fsm.ticksInState() < REGROUP_MAX_TICKS) return null;

            // waited long enough: on without them, they count again when they caught up
            int left = brain.army.giveUpStragglers();
            if (left > 0) {
                brain.tell(false, "chat.recruits.text.commander_stragglers",
                        "%s: %s stragglers cannot keep up, we march on.", leader.getName().getString(), left);
            }
            return Phase.MARCH;
        }
    }

    private final class Stuck implements IState<CommanderMarch, Phase> {
        @Override
        public void onEnter(CommanderMarch march) {
            stuckRounds++;
            // a step to the side, left and right in turn: around the corner the way is often free
            Vec3 forward = direction();
            Vec3 side = new Vec3(-forward.z, 0.0D, forward.x).scale(stuckRounds % 2 == 0 ? -STUCK_SIDESTEP : STUCK_SIDESTEP);
            Vec3 spot = leader.position().add(side).add(forward.scale(2.0D));
            BlockPos ground = FormationUtils.getPositionOrSurface(leader.level(), BlockPos.containing(spot.x, spot.y, spot.z));
            if (leader.getFollowState() != 0) leader.setFollowState(0);
            leader.getNavigation().moveTo(ground.getX(), ground.getY(), ground.getZ(), speed());

            if (stuckRounds >= 3 && !stuckReported) {
                stuckReported = true;
                BlockPos pos = leader.blockPosition();
                brain.tell(false, "chat.recruits.text.commander_stuck",
                        "%s: I cannot find a way at %s, %s, %s.", leader.getName().getString(), pos.getX(), pos.getY(), pos.getZ());
            }
        }

        @Override
        public Phase tick(CommanderMarch march) {
            if (fsm.ticksInState() < STUCK_SIDESTEP_TICKS) return null;
            bestDistance = Double.MAX_VALUE;
            noProgressTicks = 0;
            return Phase.MARCH;
        }
    }

    ///////////////////////////////////HELPERS/////////////////////////////////////////

    /** The commander stays on the spot he is on. */
    private void stand() {
        this.leader.setHoldPos(this.leader.position());
        if (this.leader.getFollowState() != 3) this.leader.setFollowState(3);
    }

    /**
     * The pace of the march. Normal is the normal walk of a soldier (1), not the slow stroll of a patrol leader:
     * the column keeps up anyway, who fell behind walks faster ({@link #CATCH_UP}).
     */
    private float speed() {
        float speed = switch (AbstractLeaderEntity.PatrolSpeed.fromIndex(this.leader.getPatrolSpeed())) {
            case SLOW -> 0.6F;
            case NORMAL -> 1.0F;
            case FAST -> 1.2F;
        };
        return this.hasEngines() ? Math.min(speed, ENGINE_PACE) : speed;
    }

    /** Level direction to the waypoint; without one, where the commander looks. */
    private Vec3 direction() {
        BlockPos waypoint = this.leader.currentWaypoint;
        if (waypoint != null) {
            double dx = waypoint.getX() + 0.5D - this.leader.getX();
            double dz = waypoint.getZ() + 0.5D - this.leader.getZ();
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length > 0.5D) return new Vec3(dx / length, 0.0D, dz / length);
        }
        return Vec3.directionFromRotation(0.0F, this.leader.getYRot());
    }

    /**
     * The column behind the commander, facing where he goes.
     * @param force false: only if he moved a few blocks since the last time, so the soldiers are not sent on a new
     *              path every second
     */
    private void formation(boolean force) {
        this.formation(force, this.direction(), this.speed());
    }

    private void formation(boolean force, Vec3 forward, float pace) {
        List<AbstractRecruitEntity> units = this.brain.army.units();
        if (units.isEmpty()) return;

        Vec3 pos = this.leader.position();
        if (force || this.lastFormation == null || pos.distanceToSqr(this.lastFormation) >= FORMATION_STEP_SQR) {
            // a big army marches wider instead of ever longer: 300 soldiers five abreast would be a column of 180 blocks
            int width = Math.max(COLUMN_WIDTH, (int) Math.ceil(Math.sqrt(units.size())));
            // told to keep on patrolling: "hold" - the column strikes who comes within reach and runs at nobody
            FormationUtils.lineFormation(forward, units, pos.subtract(forward.scale(COLUMN_DISTANCE)), width, COLUMN_SPACING, this.brain.marchHolds());
            this.lastFormation = pos;
        }
        pace(units, pace);
    }

    /** In the column a bit slower than the commander, a little behind as fast as he, far behind faster. */
    private static void pace(List<AbstractRecruitEntity> units, float pace) {
        for (AbstractRecruitEntity recruit : units) {
            Vec3 hold = recruit.getHoldPos();
            double distance = hold == null ? 0.0D : recruit.distanceToSqr(hold);
            if (distance <= PACE_IN_COLUMN_SQR) recruit.moveSpeed = pace * IN_COLUMN_PACE;
            else if (distance <= PACE_BEHIND_SQR) recruit.moveSpeed = pace;
            else recruit.moveSpeed = pace + CATCH_UP;
        }
    }
}
