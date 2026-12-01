package com.talhanation.recruits.governor;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.FactionEvents;
import com.talhanation.recruits.api.governor.GateHooks;
import com.talhanation.recruits.api.governor.GovernorModules;
import com.talhanation.recruits.compat.smallships.SmallShipsBridge;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.GovernorEntity;
import com.talhanation.recruits.entities.IRangedRecruit;
import com.talhanation.recruits.entities.SiegeEngineerEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.battle.ArmyRole;
import com.talhanation.recruits.entities.ai.commander.battle.ForceEstimator;
import com.talhanation.recruits.entities.ai.commander.battle.TargetAssigner;
import com.talhanation.recruits.entities.ai.commander.claim.ClaimScout;
import com.talhanation.recruits.util.ClaimUtil;
import com.talhanation.recruits.util.FormationUtils;
import com.talhanation.recruits.world.RecruitsClaim;
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.*;

/**
 * What the Governor does when his claim is threatened: enemies come near (alarm) or the claim is under siege.
 * One per {@link GovernorController}, runtime only. Runs in the Governor's interval, between the distribution of the
 * garrison and the reserve standing at its reserve points: the reserve is his to command while there is danger,
 * the guards on their posts stay where the player put them.
 * <ul>
 *     <li>Alarm (G1): message to the owner, patrols and upkeep breaks end, the reserve goes to the gates.</li>
 *     <li>Nobody leaves the claim (G2, G22); only the riders ride out against a hardly guarded battery (G24).</li>
 *     <li>Enemies in the claim: the reserve attacks them while it can (G3, G11, G14), else it holds the gates and holes
 *     (G12, G19, G20); hidden attackers are searched out (G21), the top of a ladder is waited at (G18).</li>
 *     <li>A ship lands: the reserve stands a few blocks inland of the harbour post, shields first (G4).</li>
 *     <li>Siege: the bell rings (G6), the gates at the wall are closed (G7), no taxes and quests (G9), a commander of
 *     the owner is called when the defenders are fewer (G13), the shooters on posts duck between shots (G16).</li>
 *     <li>Bodyguards stay at the Governor; wounded he backs away from the enemy, always inside the claim (G32, G33).</li>
 *     <li>Soldiers handed over by a captain fight with the reserve (G36).</li>
 *     <li>Repulsed: a report with the fallen and the new holes in the wall (G39). Lost: the garrison fights on to
 *     the death ({@link #lastStand}, G40).</li>
 * </ul>
 */
public final class GovernorSiege {

    /** Enemies this many chunks around the claim raise the alarm. */
    private static final int ALERT_CHUNKS = 2;
    /** The alarm stays this long after the last enemy was near (ticks). */
    private static final int ALERT_HOLD_TICKS = 600;
    /** At most one alarm message in this time (ticks). */
    private static final int ALERT_MESSAGE_GAP = 2400;
    /** The claim is looked at again (gates, holes, high spots) after this long (ticks). */
    private static final int SURVEY_GAP = 6000;
    /** During a siege the bell rings this often, the villagers keep hiding (ticks). */
    private static final int BELL_INTERVAL = 300;
    /** Doors and fence gates this far around a gate are closed: a gateway up to 4 blocks wide (blocks). */
    private static final int GATE_RADIUS = 4;
    private static final int GATE_HEIGHT = 3;
    /** Gates are closed again this often during a siege, unless own men are about to pass (ticks). */
    private static final int GATE_RECLOSE = 600;
    /** This many soldiers of the reserve stay at the Governor. */
    private static final int BODYGUARDS = 3;
    /** Below this share of his health the Governor backs away from the enemy. */
    private static final float WOUNDED = 0.25F;
    /** Enemies this close make the wounded Governor back away (blocks, squared). */
    private static final double DANGER_SQR = 12.0D * 12.0D;
    private static final int LADDER_GUARDS = 2;
    private static final int LADDER_FORGET_TICKS = 30 * 20;
    private static final int HUNTERS_PER_HIDDEN = 2;
    /** Somebody who strayed out of the claim goes back this far inside (blocks). */
    private static final double INSIDE_MARGIN = 3.0D;
    /** Below this ratio of own against enemy strength in the claim the reserve holds the gates instead of attacking. */
    private static final double ATTACK_FROM = 0.8D;
    /** Below this ratio the claim is in danger: message to the owner, a commander is called. */
    private static final double DANGER_RATIO = 1.0D;
    /** Soldiers per gate or hole: at least, at most for a hole, at most for a gate. */
    private static final int OPENING_MIN = 2;
    private static final int OPENING_MAX = 4;
    private static final int GATE_MAX = 6;
    /** The group at a gate stands this far inside it (blocks). */
    private static final double GATE_INSIDE = 2.0D;
    /** Guards of the posts this close to an opening count as standing there (blocks, squared). */
    private static final double COVERED_SQR = 8.0D * 8.0D;
    /** Without enemies in the claim, at most this share of the reserve goes to the gates. */
    private static final double ALERT_OPENING_SHARE = 0.6D;
    /** A landing at a harbour post: the shields stand this far inland of the shore, the archers further (blocks). */
    private static final double SHORE_FRONT = 2.0D;
    private static final double SHORE_ARCHERS = 4.0D;
    private static final int SHIP_MELEE_MAX = 8;
    private static final int SHIP_RANGED_MAX = 4;
    /** A ship this close to a harbour post lands there (blocks, squared). */
    private static final double HARBOUR_REACH_SQR = 48.0D * 48.0D;
    /** A guard post with this many enemies this close gets help from the reserve (G15). */
    private static final double OVERRUN_SQR = 8.0D * 8.0D;
    private static final int OVERRUN_ENEMIES = 2;
    private static final int OVERRUN_HELPERS = 2;
    /** Riders ride out only with this many, against at most this many guards, this much stronger (as the commander). */
    private static final int SALLY_MIN_RIDERS = 3;
    private static final int SALLY_MAX_GUARDS = 2;
    private static final double SALLY_RATIO = 1.25D;
    private static final double BATTERY_GUARD_SQR = 16.0D * 16.0D;
    private static final double BATTERY_RANGE = 96.0D;
    /** Commanders of the owner up to this far away are called to help (blocks). */
    private static final double COMMANDER_RANGE = 384.0D;
    /** A further commander is called at most this often while the danger lasts (ticks) ... */
    private static final int COMMANDER_CALL_GAP = 1200;
    /** ... up to this many per siege. */
    private static final int MAX_COMMANDERS = 3;
    /** A spotter this close to an enemy can see him (blocks, squared). */
    private static final double SPOTTER_SQR = 32.0D * 32.0D;
    private static final int MAX_SPOTTERS = 4;
    /** At most this many holes in the wall are named in the report. */
    private static final int REPORT_HOLES = 5;

    public enum Alarm { CALM, ALERT, SIEGE }

    private final GovernorEntity governor;
    private Alarm alarm = Alarm.CALM;
    @Nullable
    private ClaimScout scout;
    @Nullable
    private UUID scoutClaim;
    private long surveyedAt = Long.MIN_VALUE / 2;
    private long lastEnemySeen = Long.MIN_VALUE / 2;
    private long lastAlertMessage = Long.MIN_VALUE / 2;
    private long lastBell = Long.MIN_VALUE / 2;
    private long lastGateClose = Long.MIN_VALUE / 2;
    private long lastCommanderCall = Long.MIN_VALUE / 2;
    private boolean dangerTold;
    private boolean holdTold;
    private boolean noCommanderTold;
    private boolean sallying;
    /** The wounded Governor backs away from the enemy: he does not stand at his post right now. */
    private boolean displaced;
    private final List<BlockPos> bells = new ArrayList<>();
    /** Doors and gates closed by the Governor in this siege: opened again once all is calm. */
    private final Set<BlockPos> closedGates = new HashSet<>();
    private final Set<UUID> calledCommanders = new HashSet<>();
    /** Who the Governor commands right now (reserve, bodyguards, the soldiers of a captain): released when calm. */
    private final Set<UUID> commanded = new HashSet<>();
    private final Set<UUID> bodyguards = new LinkedHashSet<>();
    private final Set<UUID> ducking = new HashSet<>();
    private final Map<BlockPos, Long> ladders = new HashMap<>();
    private final Map<UUID, BlockPos> ladderGuards = new HashMap<>();
    private final Map<UUID, LivingEntity> hunters = new HashMap<>();
    /** For the report: the garrison when the siege began, and the holes the wall had then. */
    private final Set<UUID> garrisonAtStart = new HashSet<>();
    private final List<Vec3> holesAtStart = new ArrayList<>();

    // filled by prepare(), used by command() in the same interval
    private final List<LivingEntity> near = new ArrayList<>();
    private final List<LivingEntity> inside = new ArrayList<>();

    public GovernorSiege(GovernorEntity governor) {
        this.governor = governor;
    }

    public Alarm getAlarm() {
        return this.alarm;
    }

    /** Enemies near or a siege: no patrols, no walks to the meeting, no loadout changes. */
    public boolean isAlarm() {
        return this.alarm != Alarm.CALM;
    }

    /** The wounded Governor stands somewhere else than at his post right now (G33). */
    public boolean isGovernorDisplaced() {
        return this.displaced;
    }

    /** The Governor leads this soldier right now: the reserve does not send him back to the reserve point. */
    public boolean isCommanded(UUID recruit) {
        return this.commanded.contains(recruit);
    }

    // ------------------------------------------------------------------ the alarm

    /**
     * First step of the interval, before the distribution: looks who is near and sets the alarm.
     * @return true when the alarm or the siege has just begun - the Governor drops his task
     */
    public boolean prepare(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison) {
        long now = level.getGameTime();
        ClaimScout scout = this.scout(level, claim, now);
        this.near.clear();
        this.inside.clear();
        AABB area = GovernorManager.getClaimBox(level, claim, ALERT_CHUNKS * 16 + 8);
        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, area, entity -> entity.isAlive() && isHostile(entity, claim))) {
            if (!scout.isNear(entity.position(), ALERT_CHUNKS)) continue;
            this.near.add(entity);
            if (scout.contains(entity.position())) this.inside.add(entity);
        }
        if (!this.near.isEmpty()) this.lastEnemySeen = now;

        Alarm before = this.alarm;
        if (claim.isUnderSiege) this.alarm = Alarm.SIEGE;
        else if (now - this.lastEnemySeen <= ALERT_HOLD_TICKS) this.alarm = Alarm.ALERT;
        else this.alarm = Alarm.CALM;

        if (before == this.alarm) return false;
        if (before == Alarm.CALM) this.onAlarm(level, claim, data);
        if (this.alarm == Alarm.SIEGE) this.onSiegeStart(level, claim, data, garrison, scout);
        if (before == Alarm.SIEGE) this.onSiegeEnd(level, claim, data, garrison);
        if (this.alarm == Alarm.CALM) this.onCalm(level, claim);
        return before == Alarm.CALM || this.alarm == Alarm.SIEGE;
    }

    /** G1: patrols end, upkeep breaks of guards who are not starving end, the owner hears it. */
    private void onAlarm(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data) {
        data.patrols.clear();
        long now = level.getGameTime();
        if (now - this.lastAlertMessage >= ALERT_MESSAGE_GAP && !this.near.isEmpty()) {
            this.lastAlertMessage = now;
            this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.alarm",
                    "%s: About %s enemies are coming close to %s. Everyone to the posts.",
                    this.governor.getName().getString(), this.near.size(), claim.getName()));
        }
    }

    private void onSiegeStart(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison, ClaimScout scout) {
        this.dangerTold = false;
        this.holdTold = false;
        this.noCommanderTold = false;
        this.calledCommanders.clear();
        this.garrisonAtStart.clear();
        for (AbstractRecruitEntity recruit : garrison) this.garrisonAtStart.add(recruit.getUUID());
        this.holesAtStart.clear();
        for (ClaimScout.Opening opening : scout.getOpenings()) if (!opening.gate()) this.holesAtStart.add(opening.spot());
        this.bells.clear();
        this.bells.addAll(GovernorManager.findBells(level, claim));
        this.lastBell = Long.MIN_VALUE / 2;
        this.lastGateClose = Long.MIN_VALUE / 2;
        GovernorModules.forEach("onSiegeChanged", module -> module.onSiegeChanged(
                GovernorManager.moduleContext(level, claim, data, module, this.governor), true));
    }

    /** G39: the siege is over and the claim is still ours - repulsed. */
    private void onSiegeEnd(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison) {
        GovernorModules.forEach("onSiegeChanged", module -> module.onSiegeChanged(
                GovernorManager.moduleContext(level, claim, data, module, this.governor), false));

        Set<UUID> alive = new HashSet<>();
        for (AbstractRecruitEntity recruit : garrison) alive.add(recruit.getUUID());
        int fallen = 0;
        for (UUID id : this.garrisonAtStart) if (!alive.contains(id)) fallen++;

        // the wall afterwards: holes that were not there before
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatableWithFallback("chat.recruits.governor.siege_report_fallen", "Fallen: %s", fallen));
        ClaimScout scout = this.scout;
        if (scout != null) {
            scout.survey(level);
            this.surveyedAt = level.getGameTime();
            int named = 0;
            for (ClaimScout.Opening opening : scout.getOpenings()) {
                if (opening.gate() || this.wasHole(opening.spot())) continue;
                if (named++ >= REPORT_HOLES) break;
                BlockPos at = BlockPos.containing(opening.spot());
                lines.add(Component.translatableWithFallback("chat.recruits.governor.siege_report_hole",
                        "Hole in the wall at %s, %s, %s", at.getX(), at.getY(), at.getZ()));
            }
        }
        Component header = Component.translatableWithFallback("chat.recruits.governor.siege_repulsed",
                "%s: The siege of %s is repulsed.", this.governor.getName().getString(), claim.getName());
        UUID owner = this.governor.getOwnerUUID();
        if (owner != null && level.getServer().getPlayerList().getPlayer(owner) != null) {
            GovernorManager.sendReport(level, owner, header, lines);
        } else {
            data.addPendingNotice(owner, header);
            for (Component line : lines) data.addPendingNotice(owner, line);
        }
        this.garrisonAtStart.clear();
        this.calledCommanders.clear();
    }

    private boolean wasHole(Vec3 spot) {
        for (Vec3 hole : this.holesAtStart) if (hole.distanceToSqr(spot) <= 16.0D) return true;
        return false;
    }

    /** All calm: the soldiers go back to the reserve, the gates he closed open again. */
    private void onCalm(ServerLevel level, RecruitsClaim claim) {
        this.releaseAll(level);
        for (BlockPos pos : this.closedGates) setGate(level, pos, true);
        this.closedGates.clear();
        this.ladders.clear();
        this.ladderGuards.clear();
        this.hunters.clear();
        this.sallying = false;
    }

    /** The Governor stops ruling or the claim is gone: everybody he led is free again. */
    public void stop(@Nullable ServerLevel level) {
        if (level != null) this.releaseAll(level);
        this.commanded.clear();
        this.bodyguards.clear();
        this.ducking.clear();
        this.closedGates.clear();
        this.alarm = Alarm.CALM;
        this.displaced = false;
        this.scout = null;
        this.scoutClaim = null;
    }

    // ------------------------------------------------------------------ leading the reserve

    /**
     * After the guard posts are filled: the reserve (and the soldiers of a captain) is his to command while there is
     * danger. @return who he leads now - those do not walk back to their reserve point
     */
    public Set<UUID> command(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison,
                             List<AbstractRecruitEntity> reserve) {
        if (this.alarm == Alarm.CALM || this.scout == null) {
            this.displaced = false;
            this.updateDucking(level, data, garrison, false);
            return Set.of();
        }
        ClaimScout scout = this.scout;
        long now = level.getGameTime();

        List<AbstractRecruitEntity> guests = this.guests(level, claim);
        List<AbstractRecruitEntity> pool = new ArrayList<>();
        for (AbstractRecruitEntity recruit : reserve) if (recruit.isAlive() && !(recruit instanceof GovernorEntity)) pool.add(recruit);
        pool.addAll(guests);
        pool.sort(Comparator.comparing(Entity::getUUID));
        Set<UUID> before = new HashSet<>(this.commanded);
        this.commanded.clear();
        for (AbstractRecruitEntity recruit : pool) this.commanded.add(recruit.getUUID());

        // engineers and the like in the reserve stay where they are, only fighters are led
        List<AbstractRecruitEntity> fighters = new ArrayList<>();
        for (AbstractRecruitEntity recruit : pool) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role == ArmyRole.SIEGE || role == ArmyRole.SUPPORT) this.commanded.remove(recruit.getUUID());
            else fighters.add(recruit);
        }

        this.guardGovernor(fighters);
        this.manLadders(level, data, fighters, now);
        this.huntHidden(fighters, garrison);
        this.meetLandings(level, claim, data, fighters);
        this.helpPosts(data, garrison, fighters);
        if (this.alarm == Alarm.SIEGE) {
            this.sally(level, claim, data, fighters);
            this.siegeDuties(level, claim, data, garrison, guests, now);
        } else {
            this.sallying = false;
        }

        // what is left of the reserve: at them, or at the gates
        List<LivingEntity> seenInside = new ArrayList<>();
        for (LivingEntity enemy : this.inside) {
            if (!this.hunters.containsValue(enemy)) seenInside.add(enemy);
        }
        if (!seenInside.isEmpty()) {
            List<LivingEntity> defenders = new ArrayList<>(garrison);
            defenders.addAll(guests);
            defenders.add(this.governor);
            if (ForceEstimator.ratio(defenders, seenInside) >= ATTACK_FROM) {
                this.attack(fighters, seenInside);
            } else {
                if (!this.holdTold) {
                    this.holdTold = true;
                    this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.hold_openings",
                            "%s: The enemy in %s is too strong for an open fight. We hold the gates and the holes - we need help.",
                            this.governor.getName().getString(), claim.getName()));
                }
                List<AbstractRecruitEntity> left = this.guardOpenings(scout, fighters, garrison, EnemyCenter.of(seenInside), 1.0D);
                this.attack(left, seenInside);
            }
        } else if (!this.near.isEmpty()) {
            List<AbstractRecruitEntity> left = this.guardOpenings(scout, fighters, garrison, EnemyCenter.of(this.near), ALERT_OPENING_SHARE);
            Vec3 reservePoint = this.reservePoint(data);
            for (AbstractRecruitEntity recruit : left) station(recruit, around(recruit, reservePoint), false);
        }

        this.shootOutside(pool, garrison, data);
        this.keepInside(scout, pool, garrison);
        this.guardSelf(level, data, scout);
        this.updateDucking(level, data, garrison, true);

        // who he led before and does not lead any more (died, went to a post) is let go
        before.removeAll(this.commanded);
        for (UUID id : before) {
            Entity entity = level.getEntity(id);
            if (entity instanceof AbstractRecruitEntity recruit) this.release(recruit);
        }
        return this.commanded;
    }

    /** G32: the strongest soldiers on foot of the reserve stand around the Governor and strike what comes near. */
    private void guardGovernor(List<AbstractRecruitEntity> fighters) {
        this.bodyguards.removeIf(id -> fighters.stream().noneMatch(recruit -> recruit.getUUID().equals(id)));
        if (this.bodyguards.size() < BODYGUARDS) {
            List<AbstractRecruitEntity> candidates = new ArrayList<>();
            for (AbstractRecruitEntity recruit : fighters) {
                if (ArmyRole.of(recruit).isMelee() && !ArmyRole.of(recruit).isMounted() && !this.bodyguards.contains(recruit.getUUID())) candidates.add(recruit);
            }
            candidates.sort(Comparator.comparingDouble((AbstractRecruitEntity recruit) -> recruit.getMaxHealth() + recruit.getXpLevel()).reversed());
            for (AbstractRecruitEntity recruit : candidates) {
                if (this.bodyguards.size() >= BODYGUARDS) break;
                this.bodyguards.add(recruit.getUUID());
            }
        }
        int index = 0;
        Iterator<AbstractRecruitEntity> iterator = fighters.iterator();
        while (iterator.hasNext()) {
            AbstractRecruitEntity recruit = iterator.next();
            if (!this.bodyguards.contains(recruit.getUUID())) continue;
            double angle = Math.PI * 2.0D * index++ / BODYGUARDS;
            station(recruit, this.governor.position().add(Math.cos(angle) * 2.0D, 0.0D, Math.sin(angle) * 2.0D), true);
            iterator.remove();
        }
    }

    /** G33: wounded and an enemy close - the Governor backs away from him, to the reserve point furthest from him. */
    private void guardSelf(ServerLevel level, ClaimGovernorData data, ClaimScout scout) {
        this.displaced = false;
        if (this.governor.getHealth() >= this.governor.getMaxHealth() * WOUNDED) return;
        LivingEntity closest = null;
        double best = DANGER_SQR;
        for (LivingEntity enemy : this.near) {
            double distance = enemy.distanceToSqr(this.governor);
            if (distance < best) {
                best = distance;
                closest = enemy;
            }
        }
        if (closest == null) return;
        List<Vec3> refuges = new ArrayList<>();
        for (GovernorPost post : data.getPosts(GovernorPost.Type.RESERVE)) refuges.add(post.getStandPos());
        refuges.add(Vec3.atBottomCenterOf(scout.getCore()));
        Vec3 refuge = null;
        double far = -1.0D;
        for (Vec3 spot : refuges) {
            if (!scout.contains(spot)) continue;
            double distance = spot.distanceToSqr(closest.position());
            if (distance > far) {
                far = distance;
                refuge = spot;
            }
        }
        if (refuge != null) {
            station(this.governor, refuge, false);
            this.displaced = true;
        }
    }

    /** G18: enemies climb a ladder - soldiers of the reserve wait for them on top of the wall. */
    private void manLadders(ServerLevel level, ClaimGovernorData data, List<AbstractRecruitEntity> fighters, long now) {
        ClaimScout scout = this.scout;
        if (scout == null) return;
        for (LivingEntity climber : this.near) {
            if (!climber.onClimbable() || !scout.isNear(climber.position(), 1)) continue;
            BlockPos top = this.wallTop(level, climber.blockPosition(), scout);
            if (top == null) continue;
            if (!this.ladders.containsKey(top)) {
                this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.ladder",
                                "%s: The enemy climbs the wall at %s, %s, %s. We wait for him on top.",
                                this.governor.getName().getString(), top.getX(), top.getY(), top.getZ()));
            }
            this.ladders.put(top, now);
        }
        this.ladders.values().removeIf(time -> now - time > LADDER_FORGET_TICKS);
        this.ladderGuards.values().removeIf(top -> !this.ladders.containsKey(top));
        Map<UUID, AbstractRecruitEntity> present = new HashMap<>();
        for (AbstractRecruitEntity recruit : fighters) present.put(recruit.getUUID(), recruit);
        this.ladderGuards.keySet().retainAll(present.keySet());

        for (BlockPos top : this.ladders.keySet()) {
            int have = 0;
            for (BlockPos guarded : this.ladderGuards.values()) if (guarded.equals(top)) have++;
            Vec3 spot = Vec3.atBottomCenterOf(top);
            while (have < LADDER_GUARDS) {
                AbstractRecruitEntity best = nearest(present.values(), spot,
                        recruit -> !this.ladderGuards.containsKey(recruit.getUUID()) && ArmyRole.of(recruit).isMelee());
                if (best == null) break;
                this.ladderGuards.put(best.getUUID(), top);
                have++;
            }
        }
        Iterator<AbstractRecruitEntity> iterator = fighters.iterator();
        while (iterator.hasNext()) {
            AbstractRecruitEntity recruit = iterator.next();
            BlockPos top = this.ladderGuards.get(recruit.getUUID());
            if (top == null) continue;
            station(recruit, Vec3.atBottomCenterOf(top), true);
            iterator.remove();
        }
    }

    /** Where one stands on the wall next to the top of the ladder at this place, nearest to the core; null if nowhere. */
    @Nullable
    private BlockPos wallTop(ServerLevel level, BlockPos at, ClaimScout scout) {
        BlockPos top = at;
        for (int i = 0; i < 32 && level.getBlockState(top.above()).is(BlockTags.CLIMBABLE); i++) top = top.above();
        if (!level.getBlockState(top).is(BlockTags.CLIMBABLE)) return null;
        Vec3 core = Vec3.atBottomCenterOf(scout.getCore());
        BlockPos best = null;
        double bestSqr = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos ground = top.offset(dx, dy, dz);
                    BlockPos feet = ground.above();
                    if (!level.getBlockState(ground).isFaceSturdy(level, ground, Direction.UP)) continue;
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

    /** G21: attackers in the claim nobody sees (a house, a cave, a tunnel) are searched out, two soldiers each. */
    private void huntHidden(List<AbstractRecruitEntity> fighters, List<AbstractRecruitEntity> garrison) {
        List<AbstractRecruitEntity> spotters = new ArrayList<>(garrison);
        spotters.addAll(fighters);
        List<LivingEntity> hidden = new ArrayList<>();
        for (LivingEntity attacker : this.inside) if (!this.isSeen(attacker, spotters)) hidden.add(attacker);

        Set<UUID> present = new HashSet<>();
        for (AbstractRecruitEntity recruit : fighters) present.add(recruit.getUUID());
        this.hunters.entrySet().removeIf(entry -> !present.contains(entry.getKey()) || !hidden.contains(entry.getValue()));

        for (LivingEntity target : hidden) {
            int have = 0;
            for (LivingEntity hunted : this.hunters.values()) if (hunted == target) have++;
            while (have < HUNTERS_PER_HIDDEN) {
                AbstractRecruitEntity best = nearest(fighters, target.position(),
                        recruit -> ArmyRole.of(recruit).isMelee() && !this.hunters.containsKey(recruit.getUUID()));
                if (best == null) break;
                this.hunters.put(best.getUUID(), target);
                have++;
            }
        }
        Iterator<AbstractRecruitEntity> iterator = fighters.iterator();
        while (iterator.hasNext()) {
            AbstractRecruitEntity recruit = iterator.next();
            LivingEntity target = this.hunters.get(recruit.getUUID());
            if (target == null) continue;
            recruit.setHoldPos(target.position());
            if (recruit.getFollowState() != 3) recruit.setFollowState(3);
            recruit.holdFormation = false;
            recruit.isInFormation = false;
            recruit.setTarget(target);
            iterator.remove();
        }
    }

    /**
     * G4: enemies come by ship. The soldiers do not go onto the harbour post (it lies on the water) but stand a few
     * blocks inland of it in the claim, shields first and the archers behind them. Without a harbour post near the
     * ship, at the shore nearest to it.
     */
    private void meetLandings(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> fighters) {
        ClaimScout scout = this.scout;
        if (scout == null || fighters.isEmpty()) return;
        Map<Entity, Vec3> ships = new LinkedHashMap<>();
        for (LivingEntity enemy : this.near) {
            Entity vehicle = enemy.getVehicle();
            if (vehicle == null || !(vehicle instanceof Boat || SmallShipsBridge.isShip(vehicle))) continue;
            ships.putIfAbsent(vehicle, vehicle.position());
        }
        if (ships.isEmpty()) return;

        Vec3 core = Vec3.atBottomCenterOf(scout.getCore());
        int budget = Math.max(OPENING_MIN, fighters.size() / 2);
        for (Vec3 ship : ships.values()) {
            if (budget <= 0) break;
            Vec3 anchor = ship;
            GovernorPost harbour = data.getNearest(GovernorPost.Type.HARBOUR, ship);
            if (harbour != null && harbour.getStandPos().distanceToSqr(ship) <= HARBOUR_REACH_SQR) anchor = harbour.getStandPos();
            Vec3 shore = this.shore(level, scout, anchor, core);
            if (shore == null) continue;
            Vec3 inland = new Vec3(core.x - shore.x, 0.0D, core.z - shore.z);
            inland = inland.lengthSqr() < 1.0E-4D ? new Vec3(1.0D, 0.0D, 0.0D) : inland.normalize();

            List<AbstractRecruitEntity> shields = new ArrayList<>();
            List<AbstractRecruitEntity> archers = new ArrayList<>();
            for (AbstractRecruitEntity recruit : sortedByDistance(fighters, shore)) {
                if (budget <= 0) break;
                ArmyRole role = ArmyRole.of(recruit);
                if (role.shoots() && archers.size() < SHIP_RANGED_MAX) archers.add(recruit);
                else if (role.isMelee() && !role.isMounted() && shields.size() < SHIP_MELEE_MAX) shields.add(recruit);
                else continue;
                budget--;
            }
            shields.sort(Comparator.comparingInt(recruit -> ArmyRole.of(recruit) == ArmyRole.SHIELD ? 0 : 1));
            line(shields, shore.add(inland.scale(SHORE_FRONT)), inland.scale(-1.0D), 1.5D, true);
            for (AbstractRecruitEntity recruit : shields) recruit.setShouldBlock(true);
            line(archers, shore.add(inland.scale(SHORE_ARCHERS)), inland.scale(-1.0D), 1.5D, true);
            fighters.removeAll(shields);
            fighters.removeAll(archers);
        }
    }

    /** From the anchor toward the core: the first dry ground inside the claim. */
    @Nullable
    private Vec3 shore(ServerLevel level, ClaimScout scout, Vec3 anchor, Vec3 core) {
        Vec3 way = new Vec3(core.x - anchor.x, 0.0D, core.z - anchor.z);
        double length = way.length();
        if (length < 1.0D) return core;
        Vec3 dir = way.scale(1.0D / length);
        for (double along = 0.0D; along < length; along += 1.0D) {
            Vec3 point = anchor.add(dir.scale(along));
            if (!scout.contains(point)) continue;
            int x = (int) Math.floor(point.x), z = (int) Math.floor(point.z);
            if (!level.hasChunk(x >> 4, z >> 4)) return null;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos ground = new BlockPos(x, y - 1, z);
            if (level.getFluidState(ground).isEmpty() && level.getFluidState(ground.above()).isEmpty()) return new Vec3(x + 0.5D, y, z + 0.5D);
        }
        return null;
    }

    /** G15: a guard post with several enemies at it gets two soldiers of the reserve. */
    private void helpPosts(ClaimGovernorData data, List<AbstractRecruitEntity> garrison, List<AbstractRecruitEntity> fighters) {
        if (this.inside.isEmpty() || fighters.isEmpty()) return;
        for (GovernorPost post : data.getPosts()) {
            if (!post.getType().isGuardPost() || post.getAssigned() == null) continue;
            Vec3 stand = post.getStandPos();
            List<LivingEntity> close = new ArrayList<>();
            for (LivingEntity enemy : this.inside) if (enemy.position().distanceToSqr(stand) <= OVERRUN_SQR) close.add(enemy);
            if (close.size() < OVERRUN_ENEMIES) continue;
            List<AbstractRecruitEntity> helpers = new ArrayList<>();
            for (AbstractRecruitEntity recruit : sortedByDistance(fighters, stand)) {
                if (helpers.size() >= OVERRUN_HELPERS) break;
                if (ArmyRole.of(recruit).isMelee()) helpers.add(recruit);
            }
            if (helpers.isEmpty()) continue;
            for (AbstractRecruitEntity helper : helpers) station(helper, around(helper, stand), false);
            TargetAssigner.assign(helpers, close, false);
            fighters.removeAll(helpers);
        }
    }

    /**
     * G24: an enemy battery shoots at the claim from outside - the riders of the reserve ride out against it, but only
     * when hardly anybody guards it and success is likely. The only time anybody leaves the claim.
     */
    private void sally(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> fighters) {
        ClaimScout scout = this.scout;
        List<AbstractRecruitEntity> riders = new ArrayList<>();
        for (AbstractRecruitEntity recruit : fighters) if (ArmyRole.of(recruit).isMounted()) riders.add(recruit);
        if (scout == null || riders.size() < SALLY_MIN_RIDERS) {
            this.sallying = false;
            return;
        }
        AABB area = GovernorManager.getClaimBox(level, claim, BATTERY_RANGE);
        List<LivingEntity> battery = new ArrayList<>(level.getEntitiesOfClass(SiegeEngineerEntity.class, area,
                engineer -> engineer.isAlive() && ClaimScout.isAttacker(engineer, claim) && !scout.contains(engineer.position())));
        if (battery.isEmpty()) {
            this.sallying = false;
            return;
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
            return;
        }
        if (!this.sallying) {
            this.sallying = true;
            this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.sally",
                    "%s: Our riders ride out against the enemy battery.", this.governor.getName().getString()));
        }
        for (AbstractRecruitEntity rider : riders) free(rider);
        TargetAssigner.assign(riders, battery, false);
        fighters.removeAll(riders);
    }

    /** The bell, the gates, the danger message and the call for a commander - only during a siege. */
    private void siegeDuties(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison,
                             List<AbstractRecruitEntity> guests, long now) {
        // G6: the bell keeps the villagers hiding
        if (now - this.lastBell >= BELL_INTERVAL) {
            this.lastBell = now;
            this.ringBells(level, claim);
        }
        // G7: the gates at the wall are closed, again now and then - unless own men are about to pass
        if (now - this.lastGateClose >= GATE_RECLOSE) {
            this.lastGateClose = now;
            this.closeGates(level, claim, data);
        }
        // G13: the defenders are fewer, or the claim has lost half its strength
        List<LivingEntity> attackers = ClaimUtil.getLivingEntitiesInClaim(level, claim,
                entity -> entity.isAlive() && ClaimScout.isAttacker(entity, claim));
        List<LivingEntity> defenders = ClaimUtil.getLivingEntitiesInClaim(level, claim,
                entity -> entity.isAlive() && ClaimScout.mayDefend(entity.getTeam(), claim));
        boolean danger = !attackers.isEmpty() && (ForceEstimator.ratio(defenders, attackers) < DANGER_RATIO
                || claim.getHealth() < claim.getMaxHealth() / 2);
        if (!danger) return;
        if (!this.dangerTold) {
            this.dangerTold = true;
            this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.danger",
                    "%s: %s is in danger of falling - %s attackers against %s defenders.",
                    this.governor.getName().getString(), claim.getName(), attackers.size(), defenders.size()));
        }
        this.callCommander(level, claim, data, now);
    }

    /** Q7: the nearest commander of the owner who is free comes to help, one more every minute while it lasts. */
    private void callCommander(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, long now) {
        if (now - this.lastCommanderCall < COMMANDER_CALL_GAP || this.calledCommanders.size() >= MAX_COMMANDERS) return;
        this.lastCommanderCall = now;
        UUID owner = this.governor.getOwnerUUID();
        if (owner == null) return;

        AABB area = GovernorManager.getClaimBox(level, claim, COMMANDER_RANGE);
        List<CommanderEntity> commanders = new ArrayList<>(level.getEntitiesOfClass(CommanderEntity.class, area,
                commander -> commander.isAlive() && owner.equals(commander.getOwnerUUID())
                        && !this.calledCommanders.contains(commander.getUUID()) && ClaimScout.mayDefend(commander.getTeam(), claim)));
        commanders.sort(Comparator.comparingDouble(commander -> commander.distanceToSqr(this.governor)));
        for (CommanderEntity commander : commanders) {
            CommanderBrain brain = commander.getCommanderBrain();
            if (brain == null || !brain.helpDefend(claim)) continue;
            this.calledCommanders.add(commander.getUUID());
            this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.commander_called",
                    "%s: I called %s to help defend %s.", this.governor.getName().getString(), commander.getName().getString(), claim.getName()));
            return;
        }
        if (this.calledCommanders.isEmpty() && !this.noCommanderTold) {
            this.noCommanderTold = true;
            this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.no_commander",
                    "%s: No commander of yours is free near %s to help.", this.governor.getName().getString(), claim.getName()));
        }
    }

    /** Free to fight the enemies in the claim, the nearest first. */
    private void attack(List<AbstractRecruitEntity> units, List<LivingEntity> enemies) {
        if (units.isEmpty()) return;
        for (AbstractRecruitEntity recruit : units) {
            recruit.setShouldBlock(false);
            if (!ArmyRole.of(recruit).shoots()) free(recruit);
        }
        TargetAssigner.assign(units, enemies, false);
    }

    /**
     * G1, G12, G19, G20: soldiers stand where one gets in - gates and holes in the wall - facing out, shields first;
     * the openings nearest to the enemy first, fewer where guards of the posts stand already.
     * @return the soldiers left
     */
    private List<AbstractRecruitEntity> guardOpenings(ClaimScout scout, List<AbstractRecruitEntity> fighters, List<AbstractRecruitEntity> garrison,
                                                      @Nullable Vec3 enemy, double share) {
        List<AbstractRecruitEntity> foot = new ArrayList<>();
        List<AbstractRecruitEntity> rest = new ArrayList<>();
        for (AbstractRecruitEntity recruit : fighters) {
            ArmyRole role = ArmyRole.of(recruit);
            if (role.isMelee() && !role.isMounted()) foot.add(recruit);
            else rest.add(recruit);
        }
        if (foot.isEmpty() || scout.getOpenings().isEmpty()) {
            rest.addAll(foot);
            return rest;
        }
        List<ClaimScout.Opening> openings = new ArrayList<>(scout.getOpenings());
        if (enemy != null) openings.sort(Comparator.comparingDouble(opening -> opening.spot().distanceToSqr(enemy)));
        else openings.sort(Comparator.comparing((ClaimScout.Opening opening) -> !opening.gate()));

        foot.sort(Comparator.comparingInt(recruit -> ArmyRole.of(recruit) == ArmyRole.SHIELD ? 0 : 1));
        int budget = (int) Math.floor(foot.size() * share);
        for (ClaimScout.Opening opening : openings) {
            int max = opening.gate() ? GATE_MAX : OPENING_MAX;
            int wanted = Math.max(OPENING_MIN, Math.min(max, opening.gate() ? opening.width() * 2 : (opening.width() + 1) / 2));
            for (AbstractRecruitEntity guard : garrison) {
                if (guard.position().distanceToSqr(opening.spot()) <= COVERED_SQR) wanted--;
            }
            if (wanted < OPENING_MIN) continue;
            int count = Math.min(wanted, Math.min(budget, foot.size()));
            if (count < OPENING_MIN) break;
            List<AbstractRecruitEntity> guards = new ArrayList<>(foot.subList(0, count));
            foot.subList(0, count).clear();
            budget -= count;
            Vec3 center = opening.gate() ? opening.spot().add(opening.inward().scale(GATE_INSIDE)) : opening.spot();
            line(guards, center, opening.inward().scale(-1.0D), 1.5D, true);
            for (AbstractRecruitEntity guard : guards) guard.setShouldBlock(ArmyRole.of(guard) == ArmyRole.SHIELD || guard.getOffhandItem().canPerformAction(net.minecraftforge.common.ToolActions.SHIELD_BLOCK));
        }
        rest.addAll(foot);
        return rest;
    }

    /** Shooters of the reserve and on the posts without a target take one outside the claim, as far as they reach. */
    private void shootOutside(List<AbstractRecruitEntity> pool, List<AbstractRecruitEntity> garrison, ClaimGovernorData data) {
        ClaimScout scout = this.scout;
        if (scout == null) return;
        List<LivingEntity> outside = new ArrayList<>();
        for (LivingEntity enemy : this.near) if (!scout.contains(enemy.position())) outside.add(enemy);
        if (outside.isEmpty()) return;
        List<AbstractRecruitEntity> idle = new ArrayList<>();
        Set<AbstractRecruitEntity> shooters = new LinkedHashSet<>(pool);
        shooters.addAll(garrison);
        for (AbstractRecruitEntity shooter : shooters) {
            if (!ArmyRole.of(shooter).shoots()) continue;
            LivingEntity target = shooter.getTarget();
            if (target == null || !target.isAlive()) idle.add(shooter);
        }
        if (!idle.isEmpty()) TargetAssigner.assign(idle, outside, false);
    }

    /**
     * G2, G22: nobody leaves the claim - whoever is outside of it drops his target and goes back a few blocks inside.
     * Not the riders against a battery, not who waits on the wall at a ladder.
     */
    private void keepInside(ClaimScout scout, List<AbstractRecruitEntity> pool, List<AbstractRecruitEntity> garrison) {
        Set<AbstractRecruitEntity> all = new LinkedHashSet<>(pool);
        all.addAll(garrison);
        for (AbstractRecruitEntity recruit : all) {
            if (scout.contains(recruit.position())) continue;
            if (this.sallying && ArmyRole.of(recruit).isMounted()) continue;
            if (this.ladderGuards.containsKey(recruit.getUUID())) continue;
            recruit.setTarget(null);
            // a guard goes back to his post by himself, the others to a point inside
            if (this.commanded.contains(recruit.getUUID())) station(recruit, this.insidePoint(scout, recruit.position()), false);
        }
    }

    private Vec3 insidePoint(ClaimScout scout, Vec3 from) {
        Vec3 core = Vec3.atBottomCenterOf(scout.getCore());
        Vec3 way = new Vec3(core.x - from.x, 0.0D, core.z - from.z);
        double length = way.length();
        if (length < 1.0D) return core;
        Vec3 dir = way.scale(1.0D / length);
        for (double along = 1.0D; along < length; along += 1.0D) {
            Vec3 point = from.add(dir.scale(along));
            if (scout.contains(point)) return point.add(dir.scale(Math.min(INSIDE_MARGIN, length - along)));
        }
        return core;
    }

    /** G16: the shooters on their posts duck behind the wall while they do not draw. */
    private void updateDucking(ServerLevel level, ClaimGovernorData data, List<AbstractRecruitEntity> garrison, boolean duck) {
        Set<UUID> now = new HashSet<>();
        if (duck) {
            Set<UUID> onRangedPosts = new HashSet<>();
            for (GovernorPost post : data.getPosts(GovernorPost.Type.RANGED)) {
                if (post.getAssigned() != null) onRangedPosts.add(post.getAssigned());
            }
            for (AbstractRecruitEntity recruit : garrison) {
                if (!onRangedPosts.contains(recruit.getUUID()) || recruit instanceof SiegeEngineerEntity) continue;
                recruit.duckOnPost = true;
                now.add(recruit.getUUID());
            }
        }
        for (UUID id : this.ducking) {
            if (now.contains(id)) continue;
            Entity entity = level.getEntity(id);
            if (entity instanceof AbstractRecruitEntity recruit) recruit.duckOnPost = false;
        }
        this.ducking.clear();
        this.ducking.addAll(now);
    }

    // ------------------------------------------------------------------ the soldiers of a captain

    /**
     * G36: soldiers a captain handed over to the Governor follow him (protect, follow state 5). While there is danger
     * they fight with the reserve; they are extra and do not count against the garrison limit.
     */
    private List<AbstractRecruitEntity> guests(ServerLevel level, RecruitsClaim claim) {
        UUID me = this.governor.getUUID();
        ClaimScout scout = this.scout;
        return level.getEntitiesOfClass(AbstractRecruitEntity.class, GovernorManager.getClaimBox(level, claim, 16),
                recruit -> recruit.isAlive() && recruit != this.governor && me.equals(recruit.getProtectUUID())
                        && recruit.getGarrisonClaim() == null && (scout == null || scout.isNear(recruit.position(), 1)));
    }

    // ------------------------------------------------------------------ gates and bell

    /** G7: every door and fence gate in the gateways at the wall is closed, gateways up to 4 blocks wide. */
    private void closeGates(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data) {
        ClaimScout scout = this.scout;
        if (scout == null) return;
        List<BlockPos> gateways = new ArrayList<>(scout.getGates());
        for (ClaimScout.Opening opening : scout.getOpenings()) {
            if (opening.gate()) gateways.add(BlockPos.containing(opening.spot().subtract(opening.inward().scale(GATE_INSIDE))));
        }
        int closed = 0;
        Set<BlockPos> done = new HashSet<>();
        for (BlockPos gateway : gateways) {
            // own men right at the gate: not now, they would be locked out (they can open it, but not mid-run)
            if (!level.getEntitiesOfClass(AbstractRecruitEntity.class, new AABB(gateway).inflate(2.0D),
                    recruit -> recruit.isAlive() && ClaimScout.mayDefend(recruit.getTeam(), claim) && recruit.getNavigation().isInProgress()).isEmpty()) {
                continue;
            }
            for (BlockPos pos : BlockPos.betweenClosed(gateway.offset(-GATE_RADIUS, -GATE_HEIGHT, -GATE_RADIUS),
                    gateway.offset(GATE_RADIUS, GATE_HEIGHT, GATE_RADIUS))) {
                if (!done.add(pos.immutable()) || !level.isLoaded(pos)) continue;
                if (!scout.isNear(Vec3.atCenterOf(pos), 1)) continue;
                BlockState state = level.getBlockState(pos);
                boolean open = (state.getBlock() instanceof DoorBlock && state.getValue(DoorBlock.OPEN))
                        || (state.getBlock() instanceof FenceGateBlock && state.getValue(FenceGateBlock.OPEN));
                if (!open) continue;
                // a door is two blocks: close it from the lower half only
                if (state.getBlock() instanceof DoorBlock && state.getValue(DoorBlock.HALF) == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER) continue;
                if (setGate(level, pos.immutable(), false)) {
                    this.closedGates.add(pos.immutable());
                    closed++;
                }
            }
            closed += GateHooks.close(level, claim, gateway, GATE_RADIUS);
        }
        if (closed > 0) {
            this.tell(level, data, Component.translatableWithFallback("chat.recruits.governor.gates_closed",
                    "%s: The gates of %s are closed.", this.governor.getName().getString(), claim.getName()));
        }
    }

    /** Opens or closes a door or fence gate like a player would. @return true if it changed */
    private static boolean setGate(ServerLevel level, BlockPos pos, boolean open) {
        if (!level.isLoaded(pos)) return false;
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof DoorBlock door) {
            if (state.getValue(DoorBlock.OPEN) == open) return false;
            door.setOpen(null, level, state, pos, open);
            return true;
        }
        if (state.getBlock() instanceof FenceGateBlock) {
            if (state.getValue(FenceGateBlock.OPEN) == open) return false;
            level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, open), 10);
            level.playSound(null, pos, open ? SoundEvents.FENCE_GATE_OPEN : SoundEvents.FENCE_GATE_CLOSE, SoundSource.BLOCKS, 1.0F, 1.0F);
            level.gameEvent(null, open ? GameEvent.BLOCK_OPEN : GameEvent.BLOCK_CLOSE, pos);
            return true;
        }
        return false;
    }

    /** G6: the Governor has the bells of the claim rung, the villagers hide in their houses. */
    private void ringBells(ServerLevel level, RecruitsClaim claim) {
        for (BlockPos pos : this.bells) {
            if (!level.isLoaded(pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof BellBlock bell) bell.attemptToRing(this.governor, level, pos, null);
        }
        ClaimEvents.sendVillagersHome(level, claim);
    }

    // ------------------------------------------------------------------ the end of the claim

    /**
     * G40 / Q3: the claim fell to the attackers. The garrison of the old owner does not give up: it fights the new
     * owners in the claim to the death - the archers from where they stand, all others free.
     */
    public static void lastStand(ServerLevel level, RecruitsClaim claim, @Nullable UUID oldOwner) {
        if (oldOwner == null || FactionEvents.recruitsDiplomacyManager == null) return;
        List<AbstractRecruitEntity> garrison = GovernorManager.findGarrison(level, claim, oldOwner);
        if (garrison.isEmpty() || garrison.get(0).getTeam() == null) return;
        String team = garrison.get(0).getTeam().getName();
        List<LivingEntity> enemies = ClaimUtil.getLivingEntitiesInClaim(level, claim, entity -> entity.isAlive() && entity.getTeam() != null
                && FactionEvents.recruitsDiplomacyManager.getRelation(team, entity.getTeam().getName()) == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY);
        for (AbstractRecruitEntity recruit : garrison) {
            recruit.duckOnPost = false;
            recruit.setShouldBlock(false);
            recruit.holdFormation = false;
            recruit.isInFormation = false;
            recruit.setAggroState(1);
            if (!ArmyRole.of(recruit).shoots()) free(recruit);
        }
        TargetAssigner.assign(garrison, enemies, false);
    }

    // ------------------------------------------------------------------ helpers

    private ClaimScout scout(ServerLevel level, RecruitsClaim claim, long now) {
        if (this.scout == null || !claim.getUUID().equals(this.scoutClaim)) {
            this.scout = new ClaimScout(claim);
            this.scoutClaim = claim.getUUID();
            this.surveyedAt = Long.MIN_VALUE / 2;
        }
        // during a fight the picture of the claim stays as it is; looked at again in calm times and when it starts
        if (!this.scout.isSurveyed() || (this.alarm == Alarm.CALM && now - this.surveyedAt >= SURVEY_GAP)) {
            this.scout.survey(level);
            this.surveyedAt = now;
        }
        return this.scout;
    }

    /** Enemies of the claim: members of a faction at war with its owner, and raiders (pillagers ...). */
    private static boolean isHostile(LivingEntity entity, RecruitsClaim claim) {
        if (entity instanceof Raider) return true;
        if (entity instanceof Player player && (player.isCreative() || player.isSpectator())) return false;
        return ClaimScout.isAttacker(entity, claim);
    }

    /** The Governor or one of his soldiers near the enemy can see him. */
    private boolean isSeen(LivingEntity enemy, List<AbstractRecruitEntity> own) {
        if (this.governor.hasLineOfSight(enemy)) return true;
        int asked = 0;
        for (AbstractRecruitEntity recruit : own) {
            if (recruit.distanceToSqr(enemy) > SPOTTER_SQR) continue;
            if (recruit.hasLineOfSight(enemy)) return true;
            if (++asked >= MAX_SPOTTERS) break;
        }
        return false;
    }

    private Vec3 reservePoint(ClaimGovernorData data) {
        GovernorPost reserve = data.getNearest(GovernorPost.Type.RESERVE, this.governor.position());
        return reserve != null ? reserve.getStandPos() : this.governor.position();
    }

    /** Message to the owner; while he is offline it waits for his next login (G38). */
    private void tell(ServerLevel level, @Nullable ClaimGovernorData data, Component message) {
        UUID owner = this.governor.getOwnerUUID();
        if (owner == null) return;
        if (level.getServer().getPlayerList().getPlayer(owner) != null) GovernorManager.notifyPlayer(level, owner, message);
        else if (data != null) data.addPendingNotice(owner, message);
    }

    private void releaseAll(ServerLevel level) {
        for (UUID id : this.commanded) {
            Entity entity = level.getEntity(id);
            if (entity instanceof AbstractRecruitEntity recruit) this.release(recruit);
        }
        for (UUID id : this.ducking) {
            Entity entity = level.getEntity(id);
            if (entity instanceof AbstractRecruitEntity recruit) recruit.duckOnPost = false;
        }
        this.commanded.clear();
        this.bodyguards.clear();
        this.ducking.clear();
    }

    /** Back to normal: no formation, shields down. The soldiers of a captain follow the Governor again. */
    private void release(AbstractRecruitEntity recruit) {
        recruit.holdFormation = false;
        recruit.isInFormation = false;
        recruit.setShouldBlock(false);
        recruit.moveSpeed = 1.0F;
        if (this.governor.getUUID().equals(recruit.getProtectUUID()) && recruit.getGarrisonClaim() == null) {
            recruit.setTarget(null);
            recruit.setFollowState(5);
        }
    }

    /** Free to fight wherever the enemy is (follow state 0); nobody leaves the claim, see keepInside. */
    private static void free(AbstractRecruitEntity recruit) {
        recruit.holdFormation = false;
        recruit.isInFormation = false;
        if (recruit.getFollowState() != 0) recruit.setFollowState(0);
        recruit.moveSpeed = 1.0F;
    }

    /** Holds a spot; only moves him if the spot changed by more than a block (no new path every interval). */
    private static void station(AbstractRecruitEntity recruit, Vec3 spot, boolean hold) {
        Vec3 current = recruit.getHoldPos();
        double dx = current == null ? Double.MAX_VALUE : current.x - spot.x;
        double dz = current == null ? Double.MAX_VALUE : current.z - spot.z;
        if (recruit.getFollowState() != 3 || current == null || dx * dx + dz * dz > 1.0D) {
            BlockPos ground = FormationUtils.getPositionOrSurface(recruit.level(), BlockPos.containing(spot.x, spot.y, spot.z));
            recruit.setHoldPos(Vec3.atBottomCenterOf(ground));
            recruit.setFollowState(3);
        }
        recruit.isInFormation = true;
        recruit.holdFormation = hold;
    }

    /** A line across the facing direction, the first ones in the middle; same order every time (by UUID). */
    private static void line(List<AbstractRecruitEntity> units, Vec3 center, Vec3 facing, double spacing, boolean hold) {
        if (units.isEmpty()) return;
        Vec3 flat = new Vec3(facing.x, 0.0D, facing.z);
        flat = flat.lengthSqr() < 1.0E-4D ? new Vec3(1.0D, 0.0D, 0.0D) : flat.normalize();
        Vec3 left = new Vec3(-flat.z, 0.0D, flat.x);
        List<AbstractRecruitEntity> ordered = new ArrayList<>(units);
        ordered.sort(Comparator.comparing(Entity::getUUID));
        int size = ordered.size();
        for (int i = 0; i < size; i++) {
            double offset = (i - (size - 1) / 2.0D) * spacing;
            station(ordered.get(i), center.add(left.scale(offset)), hold);
        }
    }

    /** A spot next to the point, fixed for this soldier, so a group does not stand on one block. */
    private static Vec3 around(AbstractRecruitEntity recruit, Vec3 center) {
        int hash = recruit.getUUID().hashCode();
        double angle = ((hash & 0xFFFF) / 65535D) * Math.PI * 2D;
        double radius = 1.5D + ((hash >>> 16) & 3) * 0.6D;
        return center.add(Math.cos(angle) * radius, 0.0D, Math.sin(angle) * radius);
    }

    @Nullable
    private static AbstractRecruitEntity nearest(Collection<AbstractRecruitEntity> units, Vec3 to, java.util.function.Predicate<AbstractRecruitEntity> filter) {
        AbstractRecruitEntity best = null;
        double bestSqr = Double.MAX_VALUE;
        for (AbstractRecruitEntity recruit : units) {
            if (!filter.test(recruit)) continue;
            double distance = recruit.position().distanceToSqr(to);
            if (distance < bestSqr) {
                bestSqr = distance;
                best = recruit;
            }
        }
        return best;
    }

    private static List<AbstractRecruitEntity> sortedByDistance(List<AbstractRecruitEntity> units, Vec3 to) {
        List<AbstractRecruitEntity> sorted = new ArrayList<>(units);
        sorted.sort(Comparator.comparingDouble(recruit -> recruit.position().distanceToSqr(to)));
        return sorted;
    }

    /** Has a siege engineer something to shoot (catapult pots, ballista bolts, cannonballs)? */
    public static boolean engineerHasAmmo(SiegeEngineerEntity engineer) {
        for (int i = 0; i < engineer.getInventory().getContainerSize(); i++) {
            ItemStack stack = engineer.getInventory().getItem(i);
            if (stack.isEmpty()) continue;
            String id = stack.getDescriptionId();
            if (id.contains("siegeweapons") && !id.contains("siege_weapon")) return true;
            if (id.contains("cannon_ball") || id.contains("cannonball")) return true;
        }
        return false;
    }

    /** A ranged soldier who can not shoot any more for want of arrows or bolts, or an engineer without shot. */
    public static boolean outOfAmmo(AbstractRecruitEntity recruit) {
        if (recruit instanceof SiegeEngineerEntity engineer) return !engineerHasAmmo(engineer);
        return recruit instanceof IRangedRecruit ranged && ArmyRole.of(recruit) != ArmyRole.SUPPORT && !ranged.canShootNow();
    }

    /** Where a group of enemies stands. */
    private static final class EnemyCenter {
        @Nullable
        static Vec3 of(List<LivingEntity> enemies) {
            if (enemies.isEmpty()) return null;
            double x = 0.0D, y = 0.0D, z = 0.0D;
            for (LivingEntity enemy : enemies) {
                x += enemy.getX();
                y += enemy.getY();
                z += enemy.getZ();
            }
            return new Vec3(x / enemies.size(), y / enemies.size(), z / enemies.size());
        }
    }
}
