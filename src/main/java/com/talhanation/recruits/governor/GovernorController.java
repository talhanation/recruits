package com.talhanation.recruits.governor;

import com.talhanation.recruits.FactionEvents;
import com.talhanation.recruits.GovernorEvent;
import com.talhanation.recruits.VillageEvents;
import com.talhanation.recruits.api.governor.GovernorAccess;
import com.talhanation.recruits.api.governor.GovernorContext;
import com.talhanation.recruits.api.governor.GovernorModules;
import com.talhanation.recruits.api.governor.GovernorReport;
import com.talhanation.recruits.api.governor.HireRequest;
import com.talhanation.recruits.api.governor.IGovernorModule;
import com.talhanation.recruits.compat.siegeweapons.SiegeWeapon;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.GovernorEntity;
import com.talhanation.recruits.entities.ICompanion;
import com.talhanation.recruits.entities.IHasTargetPriority;
import com.talhanation.recruits.entities.SiegeEngineerEntity;
import com.talhanation.recruits.entities.VillagerNobleEntity;
import com.talhanation.recruits.world.NobleQuest;
import com.talhanation.recruits.world.NobleQuestProgress;
import com.talhanation.recruits.world.NobleQuestRegistry;
import com.talhanation.recruits.world.NobleReputation;
import com.talhanation.recruits.world.RecruitsClaim;
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import com.talhanation.recruits.world.RecruitsHireTrade;
import com.talhanation.recruits.world.RecruitsVillage;
import com.talhanation.recruits.world.RecruitsVillageManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Server-side brain of the Governor. Runs every {@code GovernorTickInterval} ticks
 * (phase from the entity id, so many governors do not run in the same tick):
 * rule check, chest check, garrison distribution, patrols, siege-engineer priority,
 * upkeep/loadout, and plans one task at a time (withdraw, hire, collect taxes, village quests, deposit).
 *
 * The Governor himself stands at the treasury chest. He leaves it only at the villagers' meeting time
 * (taxes at the bell, quests at a noble) and to hire new recruits.
 */
public class GovernorController {

    private static final int TASK_TIMEOUT = 1200;
    private static final int LOADOUT_COOLDOWN = 600;
    private static final int PATROL_TIMEOUT = 2400;
    /** Longest upkeep break of a guard (2 minutes), afterwards he is back on duty even if not healed. */
    private static final int BREAK_TIMEOUT = 2400;
    /** A break ends once the guard is fed to this and healed (or can not heal any more). */
    private static final float BREAK_DONE_HUNGER = 70F;
    /** A guard that came back from a break still hungry (empty upkeep chest) waits this long for the next one. */
    private static final int BREAK_RETRY_DELAY = 6000;
    /** Vanilla villager meeting (MEET 9000-11000) plus the time the nobles hand out the day's quests (until 12000). */
    private static final long MEETING_START = 9000L;
    private static final long MEETING_END = 12000L;

    private static final int XP_PER_DAY = 10;
    private static final int XP_TAX = 5;
    private static final int XP_HIRE = 5;
    private static final int XP_QUEST = 15;

    private enum TaskType {WITHDRAW, HIRE, COLLECT_TAX, DEPOSIT, QUEST}

    private static class Task {
        final TaskType type;
        @Nullable
        final BlockPos pos;
        @Nullable
        final UUID entity;
        @Nullable
        final GovernorUnitType unitType;
        final int cost;
        final boolean fromNoble;
        @Nullable
        Task next;
        int age;
        /** HIRE for a module: the request (entity type and callback). Null = garrison hire by unitType. */
        @Nullable
        HireRequest request;
        /** QUEST: the village, the offer to accept (null = turn in {@link #quest}). */
        @Nullable
        UUID village;
        @Nullable
        UUID offer;
        /** QUEST: the owner's mission to turn in. */
        @Nullable
        UUID quest;

        Task(TaskType type, @Nullable BlockPos pos, @Nullable UUID entity, @Nullable GovernorUnitType unitType, int cost, boolean fromNoble) {
            this.type = type;
            this.pos = pos;
            this.entity = entity;
            this.unitType = unitType;
            this.cost = cost;
            this.fromNoble = fromNoble;
        }
    }

    private final GovernorEntity governor;
    /** Alarm and siege: leads the reserve while the claim is threatened, see GovernorSiege. */
    private final GovernorSiege siege;
    private final Map<UUID, Long> lastLoadoutCall = new HashMap<>();
    private final List<AbstractRecruitEntity> lastFree = new ArrayList<>();
    /** Guards on an upkeep break: recruit -> game time the break started. Their post is taken over by the reserve. */
    private final Map<UUID, Long> breaks = new HashMap<>();
    /** Guards that came back hungry (no food in the upkeep chest): no new break before this game time. */
    private final Map<UUID, Long> breakCooldown = new HashMap<>();
    @Nullable
    private Task task;
    /** Open hire requests of the modules, by key. Runtime only: modules ask again at their next daily check. */
    private final Map<String, HireRequest> moduleHires = new LinkedHashMap<>();
    private int intervalCounter;
    private boolean wasRuling;
    private boolean travelling;
    @Nullable
    private BlockPos postTreasury;
    @Nullable
    private Vec3 postStand;
    /** Where a module sent the Governor instead of his post (a build site), null at his post. Runtime only. */
    @Nullable
    private Vec3 visitTarget;

    public GovernorController(GovernorEntity governor) {
        this.governor = governor;
        this.siege = new GovernorSiege(governor);
    }

    /** Alarm or siege in his claim right now. */
    public boolean isAlarm() {
        return siege.isAlarm();
    }

    // ------------------------------------------------------------------ tick

    public void tick() {
        if (!(governor.getCommandSenderWorld() instanceof ServerLevel level)) return;

        if (task != null && ++task.age > TASK_TIMEOUT) {
            abortTask();
        }

        int interval = RecruitsServerConfig.GovernorTickInterval.get();
        if (Math.floorMod(governor.tickCount + governor.getId(), interval) != 0) return;
        intervalCounter++;

        runInterval(level, interval);
    }

    private void runInterval(ServerLevel level, int interval) {
        GovernorManager manager = GovernorManager.get();
        if (manager == null) return;

        UUID claimId = governor.getGovernedClaim();
        if (claimId == null) {
            governor.setRuling(false);
            return;
        }
        if (level.dimension() != Level.OVERWORLD) return;

        RecruitsClaim claim = GovernorManager.getClaim(claimId);
        ClaimGovernorData data = claim == null ? manager.getData(claimId) : manager.getOrCreate(claimId);
        GovernorManager.RuleStatus status = GovernorManager.checkRule(data, claim, governor.getUUID(), governor.getOwnerUUID());

        if (status != GovernorManager.RuleStatus.RULING) {
            stopRuling(level, data, claim, status);
            return;
        }

        if (data.getGovernorId() == null) {
            data.setGovernor(governor.getUUID(), governor.getOwnerUUID(), governor.getName().getString());
        }
        data.setGovernorLevel(governor.getXpLevel());
        governor.setRuling(true);
        wasRuling = true;
        if (governor.getListen()) governor.setListen(false);

        if (task != null && task.entity != null && level.getEntity(task.entity) == null) abortTask();

        // appointed from somewhere else: walk to the claim first, then start governing
        if (travelToClaim(level, claim)) return;

        long day = level.getDayTime() / 24000L;
        if (governor.getLastXpDay() != day) {
            governor.setLastXpDay(day);
            governor.addGovernorXp(XP_PER_DAY);
        }

        boolean slowTick = intervalCounter % Math.max(1, 200 / interval) == 0;
        if (slowTick || intervalCounter == 1) checkContainers(level, data);
        checkSiege(level, claim, data);

        UUID owner = governor.getOwnerUUID();
        List<AbstractRecruitEntity> garrison = GovernorManager.findGarrison(level, claim, owner);
        Map<UUID, AbstractRecruitEntity> byId = new HashMap<>();
        for (AbstractRecruitEntity recruit : garrison) byId.put(recruit.getUUID(), recruit);

        cleanupAssignments(level, data, byId);
        // posts on the walls, behind the gates, patrol points on the streets - not while the alarm is on
        if (!siege.isAlarm() && (slowTick || intervalCounter == 1)) GovernorAutoPosts.update(level, claim, data, garrison);
        if (siege.prepare(level, claim, data, garrison)) onAlarmStarted(byId);
        updateBreaks(level, claim, data, byId);
        updatePatrols(data, byId, interval);
        distribute(level, claim, data, garrison, byId);

        int patrolInterval = RecruitsServerConfig.GovernorPatrolInterval.get();
        if (!siege.isAlarm() && intervalCounter % Math.max(1, patrolInterval / interval) == 0) startPatrol(level, data);

        setSiegeEngineerPriority(level, claim, garrison);
        if (slowTick || intervalCounter == 1) manageUpkeepAndLoadout(level, claim, data, garrison);
        keepGovernorAtPost(level, data);

        if (!GovernorModules.isEmpty()) runModules(level, claim, data, slowTick || intervalCounter == 1);

        if (task == null) planTask(level, claim, data, garrison);
    }

    private void stopRuling(ServerLevel level, @Nullable ClaimGovernorData data, @Nullable RecruitsClaim claim, GovernorManager.RuleStatus status) {
        boolean registered = data != null && governor.getUUID().equals(data.getGovernorId());
        if (registered) {
            data.clearGovernor();
        }
        // siege and claim removal are reported by GovernorEvents, so only report what this governor noticed itself
        if (registered) {
            String claimName = claim != null ? claim.getName() : "?";
            GovernorManager.notifyPlayer(level, governor.getOwnerUUID(), Component.translatable("chat.recruits.governor.stopped_ruling",
                    governor.getName().getString(), claimName,
                    Component.translatable("gui.recruits.governor.status." + status.getKey())));
        }
        abortTask();
        siege.stop(level);
        wasRuling = false;
        travelling = false;
        postTreasury = null;
        postStand = null;
        governor.setRuling(false);
        governor.setGovernedClaim(null);
        governor.setHomePos(null);
        governor.setListen(true);
    }

    // ------------------------------------------------------------------ chests and notices

    private void checkContainers(ServerLevel level, ClaimGovernorData data) {
        BlockPos treasury = data.getTreasuryPos();
        if (treasury == null) {
            data.treasuryMissing = true;
            data.lastKnownTreasury = -1;
        } else if (level.isLoaded(treasury)) {
            Container container = GovernorGarrison.getContainer(level, treasury);
            if (container == null) {
                data.treasuryMissing = true;
                data.lastKnownTreasury = -1;
                if (!data.treasuryMissingNotified) {
                    data.treasuryMissingNotified = true;
                    notifyOwner(level, Component.translatable("chat.recruits.governor.treasury_missing",
                            governor.getName().getString(), treasury.getX(), treasury.getY(), treasury.getZ()));
                }
            } else {
                data.treasuryMissing = false;
                data.treasuryMissingNotified = false;
                data.lastKnownTreasury = GovernorGarrison.countCurrency(container);
            }
        }

        BlockPos missingUpkeep = null;
        boolean anyUpkeep = false;
        for (GovernorPost upkeep : data.getPosts(GovernorPost.Type.UPKEEP)) {
            anyUpkeep = true;
            if (!GovernorGarrison.isPostPresent(level, upkeep)) {
                missingUpkeep = upkeep.getPos();
                break;
            }
        }
        data.upkeepMissing = !anyUpkeep || missingUpkeep != null;
        if (missingUpkeep != null) {
            if (!data.upkeepMissingNotified) {
                data.upkeepMissingNotified = true;
                notifyOwner(level, Component.translatable("chat.recruits.governor.upkeep_missing",
                        governor.getName().getString(), missingUpkeep.getX(), missingUpkeep.getY(), missingUpkeep.getZ()));
            }
        } else {
            data.upkeepMissingNotified = false;
        }
    }

    private void checkSiege(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data) {
        if (claim.isUnderSiege) {
            if (!data.siegeNotified) {
                data.siegeNotified = true;
                Component message = Component.translatable("chat.recruits.governor.under_siege", governor.getName().getString(), claim.getName());
                UUID owner = governor.getOwnerUUID();
                // offline: he hears it at his next login (G38)
                if (owner != null && level.getServer().getPlayerList().getPlayer(owner) == null) data.addPendingNotice(owner, message);
                else notifyOwner(level, message);
            }
        } else {
            data.siegeNotified = false;
        }
    }

    private void notifyOwner(ServerLevel level, Component message) {
        GovernorManager.notifyPlayer(level, governor.getOwnerUUID(), message);
    }

    // ------------------------------------------------------------------ distribution

    private void cleanupAssignments(ServerLevel level, ClaimGovernorData data, Map<UUID, AbstractRecruitEntity> byId) {
        Set<UUID> seen = new HashSet<>();
        for (GovernorPost post : data.getPosts()) {
            UUID assigned = post.getAssigned();
            if (assigned == null) continue;
            if (!post.getType().isGuardPost()) {
                post.setAssigned(null);
                continue;
            }
            AbstractRecruitEntity recruit = byId.get(assigned);
            boolean missing = recruit == null && level.isLoaded(post.getPos());
            boolean wrongType = recruit != null && !fits(recruit, post.getType());
            if (missing || wrongType || !seen.add(assigned)) {
                post.setAssigned(null);
            }
        }

        Iterator<ClaimGovernorData.Patrol> iterator = data.patrols.iterator();
        while (iterator.hasNext()) {
            ClaimGovernorData.Patrol patrol = iterator.next();
            patrol.members.removeIf(id -> !byId.containsKey(id) || seen.contains(id));
            patrol.removeMissingPoints(data);
            if (patrol.members.isEmpty() || patrol.getCurrentPoint() == null) iterator.remove();
        }
    }

    private static boolean fits(AbstractRecruitEntity recruit, GovernorPost.Type postType) {
        GovernorUnitType type = GovernorUnitType.of(recruit);
        return type != null && type.fitsPost(postType);
    }

    /** Patrols walk from point to point; at each point they stay a moment, after the last one they return. */
    private void updatePatrols(ClaimGovernorData data, Map<UUID, AbstractRecruitEntity> byId, int interval) {
        int dwell = RecruitsServerConfig.GovernorPatrolDwellTicks.get();
        Iterator<ClaimGovernorData.Patrol> iterator = data.patrols.iterator();
        while (iterator.hasNext()) {
            ClaimGovernorData.Patrol patrol = iterator.next();
            BlockPos current = patrol.getCurrentPoint();
            if (current == null) {
                iterator.remove();
                continue;
            }
            Vec3 point = Vec3.atBottomCenterOf(current);

            boolean next = false;
            if (!patrol.arrived) {
                patrol.legTicks += interval;
                for (UUID id : patrol.members) {
                    AbstractRecruitEntity member = byId.get(id);
                    if (member != null && member.position().distanceToSqr(point) < 16D) {
                        patrol.arrived = true;
                        patrol.dwellLeft = dwell;
                        break;
                    }
                }
                // nobody gets there: skip this point
                if (!patrol.arrived && patrol.legTicks > PATROL_TIMEOUT) next = true;
            } else {
                patrol.dwellLeft -= interval;
                if (patrol.dwellLeft <= 0) next = true;
            }

            if (next && !patrol.advance()) {
                // route done: back to the reserve
                iterator.remove();
            }
        }
    }

    // ------------------------------------------------------------------ upkeep breaks of the guards

    /**
     * Guards can not leave their post on their own, so the Governor sends them on an upkeep break: a hungry guard
     * without food (or a wounded one that can not heal because he is too hungry) leaves his post, walks to the
     * nearest upkeep chest, eats and waits there until he is fed and healed. Meanwhile the nearest free recruit of
     * the reserve takes over the post. At most a third of the guards are on break at the same time, during a
     * siege only starving ones.
     */
    private void updateBreaks(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, Map<UUID, AbstractRecruitEntity> byId) {
        long now = level.getGameTime();

        // 1. breaks that are over
        Iterator<Map.Entry<UUID, Long>> iterator = breaks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Long> entry = iterator.next();
            AbstractRecruitEntity recruit = byId.get(entry.getKey());
            if (recruit == null) {
                iterator.remove();
                continue;
            }
            boolean timeout = now - entry.getValue() > BREAK_TIMEOUT;
            boolean fed = !recruit.needsToGetFood() && !recruit.upkeepInProgress && recruit.getHunger() >= BREAK_DONE_HUNGER;
            // healing needs hunger >= 70, so a fed recruit heals; one that is still hungry stops waiting at the timeout
            boolean healed = recruit.getHealth() >= recruit.getMaxHealth() * 0.9F;
            if (timeout || (fed && healed)) {
                recruit.forcedUpkeep = false;
                // still hungry, or the chest had no arrows for him: not again right away
                if (!fed || GovernorSiege.outOfAmmo(recruit)) breakCooldown.put(entry.getKey(), now + BREAK_RETRY_DELAY);
                iterator.remove();
            }
        }
        breakCooldown.values().removeIf(until -> until <= now);

        // 2. send hungry or wounded guards on a break
        List<GovernorPost> upkeeps = data.getPosts(GovernorPost.Type.UPKEEP);
        if (upkeeps.isEmpty()) return;
        int guardPosts = 0;
        for (GovernorPost post : data.getPosts()) if (post.getType().isGuardPost()) guardPosts++;
        int maxBreaks = Math.max(1, guardPosts / 3);

        for (GovernorPost post : data.getPosts()) {
            if (breaks.size() >= maxBreaks) break;
            UUID id = post.getAssigned();
            if (id == null || breaks.containsKey(id) || breakCooldown.containsKey(id)) continue;
            AbstractRecruitEntity recruit = byId.get(id);
            if (recruit == null || !needsBreak(recruit)) continue;
            boolean starving = recruit.getHunger() < 10F;
            // alarm or siege: only who starves, or who has nothing left to shoot (G17, G26)
            if (siege.isAlarm() && !starving && !GovernorSiege.outOfAmmo(recruit)) continue;

            GovernorPost upkeep = data.getNearest(GovernorPost.Type.UPKEEP, post.getStandPos());
            if (upkeep == null) continue;

            post.setAssigned(null);
            breaks.put(id, now);
            GovernorGarrison.setUpkeep(recruit, upkeep);
            recruit.setUpkeepTimer(0);
            recruit.forcedUpkeep = true;
            // after eating he waits at the chest, not on his old post
            holdNear(recruit, Vec3.atBottomCenterOf(upkeep.getPos()));
        }
    }

    /** Out of arrows or shot; or hungry, or wounded and too hungry to heal - and nothing to eat in his pockets. */
    private static boolean needsBreak(AbstractRecruitEntity recruit) {
        if (GovernorSiege.outOfAmmo(recruit)) return true;
        if (recruit.getTarget() != null || recruit.hasFoodInInv()) return false;
        boolean hungry = recruit.getHunger() < 50F;
        boolean cannotHeal = recruit.getHealth() < recruit.getMaxHealth() && recruit.getHunger() < 70F;
        return hungry || cannotHeal;
    }

    private void distribute(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison, Map<UUID, AbstractRecruitEntity> byId) {
        Set<UUID> busy = new HashSet<>();
        for (GovernorPost post : data.getPosts()) if (post.getAssigned() != null) busy.add(post.getAssigned());
        for (ClaimGovernorData.Patrol patrol : data.patrols) busy.addAll(patrol.members);
        busy.addAll(breaks.keySet());

        List<AbstractRecruitEntity> free = new ArrayList<>();
        for (AbstractRecruitEntity recruit : garrison) if (!busy.contains(recruit.getUUID())) free.add(recruit);

        // 1. fill free guard posts with the nearest fitting free recruit; already assigned recruits are never re-sorted
        for (GovernorPost post : data.getPosts()) {
            if (!post.isFree()) continue;
            Vec3 stand = post.getStandPos();
            AbstractRecruitEntity best = null;
            double bestDist = Double.MAX_VALUE;
            for (AbstractRecruitEntity recruit : free) {
                if (!fits(recruit, post.getType())) continue;
                double dist = recruit.position().distanceToSqr(stand);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = recruit;
                }
            }
            if (best != null) {
                post.setAssigned(best.getUUID());
                free.remove(best);
            }
        }

        // 2. keep guards exactly on their posts
        for (GovernorPost post : data.getPosts()) {
            if (post.getAssigned() == null) continue;
            AbstractRecruitEntity recruit = byId.get(post.getAssigned());
            if (recruit != null) holdAt(recruit, post.getStandPos(), 0.1D);
        }

        // 3. patrols: the members walk to the current point of their route, side by side
        for (ClaimGovernorData.Patrol patrol : data.patrols) {
            BlockPos current = patrol.getCurrentPoint();
            if (current == null) continue;
            Vec3 point = Vec3.atBottomCenterOf(current);
            for (int i = 0; i < patrol.members.size(); i++) {
                AbstractRecruitEntity recruit = byId.get(patrol.members.get(i));
                if (recruit != null) holdAt(recruit, point.add(patrolOffset(i, patrol.members.size())), 0.5D);
            }
        }

        // 4. alarm or siege: the Governor leads the reserve (GovernorSiege); who he does not lead stays at the reserve
        Set<UUID> led = siege.command(level, claim, data, garrison, free);

        // 5. everyone else gathers at the nearest reserve, or around the Governor's post if there is none
        List<GovernorPost> reserves = data.getPosts(GovernorPost.Type.RESERVE);
        Vec3 governorPost = getGovernorPost(level, data);
        for (AbstractRecruitEntity recruit : free) {
            if (led.contains(recruit.getUUID())) continue;
            Vec3 center;
            if (reserves.isEmpty()) {
                center = governorPost;
            } else {
                GovernorPost nearest = data.getNearest(GovernorPost.Type.RESERVE, recruit.position());
                center = nearest != null ? nearest.getStandPos() : governorPost;
            }
            holdNear(recruit, center);
        }

        lastFree.clear();
        lastFree.addAll(free);
    }

    private static void holdAt(AbstractRecruitEntity recruit, Vec3 pos, double tolerance) {
        Vec3 hold = recruit.getHoldPos();
        if (recruit.getFollowState() != 3 || hold == null || hold.distanceToSqr(pos) > tolerance * tolerance) {
            recruit.setHoldPos(pos);
            recruit.setFollowState(3);
        }
    }

    /** Spreads reserve recruits around the reserve point so they do not all fight for one block. */
    private static void holdNear(AbstractRecruitEntity recruit, Vec3 center) {
        Vec3 hold = recruit.getHoldPos();
        if (recruit.getFollowState() == 3 && hold != null && hold.distanceToSqr(center) <= 16D) return;

        int hash = recruit.getUUID().hashCode();
        double angle = ((hash & 0xFFFF) / 65535D) * Math.PI * 2D;
        double radius = 1.5D + ((hash >>> 16) & 3) * 0.6D;
        Vec3 pos = center.add(Math.cos(angle) * radius, 0, Math.sin(angle) * radius);
        recruit.setHoldPos(pos);
        recruit.setFollowState(3);
    }

    /** Members of a patrol stand next to each other at a point, not on one block. */
    private static Vec3 patrolOffset(int index, int size) {
        if (size <= 1) return Vec3.ZERO;
        double angle = Math.PI * 2D * index / size;
        return new Vec3(Math.cos(angle) * 1.2D, 0, Math.sin(angle) * 1.2D);
    }

    /**
     * Now and then a few recruits of the reserve walk through all patrol points of the claim, in any order:
     * always the nearest point not visited yet. Afterwards they return to the reserve.
     */
    private void startPatrol(ServerLevel level, ClaimGovernorData data) {
        List<GovernorPost> points = data.getPosts(GovernorPost.Type.PATROL);
        int maxPatrols = RecruitsServerConfig.GovernorMaxPatrols.get();
        if (points.isEmpty() || data.patrols.size() >= maxPatrols) return;

        List<AbstractRecruitEntity> reserve = new ArrayList<>(lastFree);
        // only garrison recruits patrol, never the Governor
        reserve.removeIf(r -> !r.isAlive() || r.getTarget() != null || r instanceof GovernorEntity);
        if (reserve.size() < 2) return;

        Random random = new Random(level.getGameTime() ^ governor.getId());
        int amount = Math.max(1, Math.min(2 + random.nextInt(2), reserve.size() / 2));
        Collections.shuffle(reserve, random);
        List<AbstractRecruitEntity> members = new ArrayList<>(reserve.subList(0, amount));

        // route: nearest unvisited point next, starting where the group stands
        List<GovernorPost> left = new ArrayList<>(points);
        List<UUID> route = new ArrayList<>();
        List<BlockPos> routePos = new ArrayList<>();
        Vec3 from = members.get(0).position();
        while (!left.isEmpty()) {
            GovernorPost nearest = null;
            double best = Double.MAX_VALUE;
            for (GovernorPost post : left) {
                double dist = post.getStandPos().distanceToSqr(from);
                if (dist < best) {
                    best = dist;
                    nearest = post;
                }
            }
            left.remove(nearest);
            route.add(nearest.getId());
            routePos.add(nearest.getPos());
            from = nearest.getStandPos();
        }

        ClaimGovernorData.Patrol patrol = new ClaimGovernorData.Patrol(route, routePos);
        Vec3 target = Vec3.atBottomCenterOf(routePos.get(0));
        for (int i = 0; i < members.size(); i++) {
            AbstractRecruitEntity recruit = members.get(i);
            patrol.members.add(recruit.getUUID());
            holdAt(recruit, target.add(patrolOffset(i, members.size())), 0.5D);
            lastFree.remove(recruit);
        }
        data.patrols.add(patrol);
    }

    // ------------------------------------------------------------------ the Governor's own post

    /** Without a task the Governor stands right at the treasury chest, or where a module sent him. */
    private void keepGovernorAtPost(ServerLevel level, ClaimGovernorData data) {
        // wounded in a fight he backs away from the enemy (GovernorSiege)
        if (task != null || siege.isGovernorDisplaced()) return;
        holdAt(governor, visitTarget != null ? visitTarget : getGovernorPost(level, data), 0.1D);
    }

    /** A module sends the Governor to a place (he holds his position there), null sends him back to his post. */
    public void setVisitTarget(@Nullable Vec3 target) {
        this.visitTarget = target;
        if (task == null && target != null) holdAt(governor, target, 0.1D);
    }

    @Nullable
    public Vec3 getVisitTarget() {
        return visitTarget;
    }

    /** Where the Governor stands: in front of the treasury chest, without treasury at his home position. */
    private Vec3 getGovernorPost(ServerLevel level, ClaimGovernorData data) {
        BlockPos treasury = data.getTreasuryPos();
        if (treasury != null) {
            boolean recompute = postStand == null || !treasury.equals(postTreasury) || intervalCounter % 30 == 0;
            if (recompute && level.isLoaded(treasury)) {
                postStand = findStandPos(level, treasury);
                postTreasury = treasury;
            }
            if (postStand != null && treasury.equals(postTreasury)) return postStand;
        }
        if (governor.getHomePos() == null) governor.setHomePos(governor.blockPosition());
        return Vec3.atBottomCenterOf(governor.getHomePos());
    }

    /**
     * A free block next to the container to stand on: the side the chest opens to first, then the other sides,
     * each also one block lower or higher. Falls back to the top of the container.
     */
    public static Vec3 findStandPos(Level level, BlockPos container) {
        List<Direction> order = new ArrayList<>();
        BlockState state = level.getBlockState(container);
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) order.add(state.getValue(BlockStateProperties.HORIZONTAL_FACING));
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            if (!order.contains(direction)) order.add(direction);
        }
        int[] heights = {0, -1, 1};
        for (Direction direction : order) {
            BlockPos side = container.relative(direction);
            for (int dy : heights) {
                BlockPos stand = side.offset(0, dy, 0);
                if (canStandAt(level, stand)) return Vec3.atBottomCenterOf(stand);
            }
        }
        return Vec3.atBottomCenterOf(container.above());
    }

    private static boolean canStandAt(Level level, BlockPos pos) {
        BlockPos below = pos.below();
        return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
                && level.getFluidState(pos).isEmpty()
                && !level.getBlockState(below).getCollisionShape(level, below).isEmpty();
    }

    // ------------------------------------------------------------------ siege engineers

    private void setSiegeEngineerPriority(ServerLevel level, RecruitsClaim claim, List<AbstractRecruitEntity> garrison) {
        List<SiegeEngineerEntity> engineers = new ArrayList<>();
        for (AbstractRecruitEntity recruit : garrison) if (recruit instanceof SiegeEngineerEntity engineer) engineers.add(engineer);
        if (engineers.isEmpty() || FactionEvents.recruitsDiplomacyManager == null) return;

        String factionId = claim.getOwnerFactionStringID();
        AABB box = GovernorManager.getClaimBox(level, claim, 16);
        List<LivingEntity> enemies = level.getEntitiesOfClass(LivingEntity.class, box, living -> living.isAlive()
                && living.getTeam() != null
                && FactionEvents.recruitsDiplomacyManager.getRelation(factionId, living.getTeam().getName()) == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY);

        boolean siegeWeapon = false;
        int infantry = 0;
        int cavalry = 0;
        for (LivingEntity enemy : enemies) {
            Entity vehicle = enemy.getVehicle();
            if (vehicle != null && SiegeWeapon.isSiegeWeapon(vehicle)) siegeWeapon = true;
            else if (vehicle instanceof AbstractHorse) cavalry++;
            else infantry++;
        }

        IHasTargetPriority.TargetPriority priority = null;
        if (siegeWeapon) priority = IHasTargetPriority.TargetPriority.SIEGE_WEAPONS;
        else if (cavalry > infantry) priority = IHasTargetPriority.TargetPriority.CAVALRY;
        else if (infantry > 0) priority = IHasTargetPriority.TargetPriority.INFANTRY;
        if (priority == null) return;

        for (SiegeEngineerEntity engineer : engineers) {
            if (engineer.getTargetPriority() != priority.getIndex()) engineer.setTargetPriority(priority);
        }
    }

    // ------------------------------------------------------------------ upkeep and loadout

    private void manageUpkeepAndLoadout(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison) {
        // the Governor eats and takes his pay at his post: the treasury is his upkeep
        BlockPos governorUpkeep = data.getTreasuryPos();
        if (governorUpkeep != null) {
            if (!governorUpkeep.equals(governor.getUpkeepPos()) || governor.getUpkeepUUID() != null) {
                governor.setUpkeepPos(governorUpkeep);
                governor.clearUpkeepEntity();
            }
        }
        else {
            GovernorPost nearest = data.getNearest(GovernorPost.Type.UPKEEP, governor.position());
            if (nearest != null) GovernorGarrison.setUpkeep(governor, nearest);
        }

        List<GovernorPost> upkeeps = data.getPosts(GovernorPost.Type.UPKEEP);
        if (upkeeps.isEmpty()) return;

        // units of the modules (workers): food and pay at the nearest upkeep, no loadout
        for (AbstractRecruitEntity unit : GovernorManager.findModuleUnits(level, claim, governor.getOwnerUUID())) {
            GovernorPost nearest = data.getNearest(GovernorPost.Type.UPKEEP, unit.position());
            if (nearest != null) GovernorGarrison.setUpkeep(unit, nearest);
        }

        long now = level.getGameTime();
        Map<UUID, Container> containers = new HashMap<>();

        for (AbstractRecruitEntity recruit : garrison) {
            Vec3 anchor = recruit.getHoldPos() != null ? recruit.getHoldPos() : recruit.position();
            GovernorPost nearest = data.getNearest(GovernorPost.Type.UPKEEP, anchor);
            if (nearest == null) continue;

            GovernorGarrison.setUpkeep(recruit, nearest);

            if (siege.isAlarm()) continue;
            if (recruit.getTarget() != null || recruit.forcedUpkeep) continue;
            Long last = lastLoadoutCall.get(recruit.getUUID());
            if (last != null && now - last < LOADOUT_COOLDOWN) continue;

            Container container = containers.computeIfAbsent(nearest.getId(), id -> GovernorGarrison.getPostContainer(level, nearest));
            if (container != null && GovernorGarrison.wantsLoadoutChange(recruit, data, container)) {
                recruit.forcedUpkeep = true;
                lastLoadoutCall.put(recruit.getUUID(), now);
            }
        }
        lastLoadoutCall.keySet().removeIf(id -> now - lastLoadoutCall.get(id) > LOADOUT_COOLDOWN * 4L);
    }

    // ------------------------------------------------------------------ tasks

    @Nullable
    public Vec3 getTaskTarget() {
        Task current = task;
        if (current == null) return null;
        if (current.entity != null && governor.getCommandSenderWorld() instanceof ServerLevel level) {
            Entity entity = level.getEntity(current.entity);
            return entity == null ? null : entity.position();
        }
        if (current.pos == null) return null;
        // chest tasks: walk to the stand position at the chest, not into it
        if ((current.type == TaskType.WITHDRAW || current.type == TaskType.DEPOSIT) && postStand != null && current.pos.equals(postTreasury)) {
            return postStand;
        }
        return Vec3.atCenterOf(current.pos);
    }

    public void onTaskTargetReached() {
        if (task == null || !(governor.getCommandSenderWorld() instanceof ServerLevel level)) return;
        GovernorManager manager = GovernorManager.get();
        RecruitsClaim claim = GovernorManager.getClaim(governor.getGovernedClaim());
        if (manager == null || claim == null || !governor.isRuling()) {
            abortTask();
            return;
        }
        ClaimGovernorData data = manager.getOrCreate(claim.getUUID());
        Task current = task;
        long day = level.getDayTime() / 24000L;

        switch (current.type) {
            case WITHDRAW -> {
                Container container = GovernorGarrison.getContainer(level, data.getTreasuryPos());
                if (container == null) {
                    abortTask();
                    return;
                }
                int removed = GovernorGarrison.removeCurrency(container, current.cost);
                if (removed < current.cost) {
                    GovernorGarrison.addCurrency(container, removed);
                    data.lastKnownTreasury = GovernorGarrison.countCurrency(container);
                    abortTask();
                    return;
                }
                data.lastKnownTreasury = GovernorGarrison.countCurrency(container);
                governor.setPurse(governor.getPurse() + current.cost);
                data.addSpent(day, current.cost);
                task = current.next;
            }
            case HIRE -> {
                boolean hired = current.request != null ? hireForModule(level, claim, data, current) : hire(level, claim, data, current);
                if (!hired) data.addSpent(day, -current.cost);
                task = null;
            }
            case COLLECT_TAX -> {
                collectTaxes(level, claim, data, day);
                task = null;
            }
            case QUEST -> {
                handleQuest(level, claim, current);
                task = null;
            }
            case DEPOSIT -> {
                Container container = GovernorGarrison.getContainer(level, data.getTreasuryPos());
                if (container != null) {
                    int left = GovernorGarrison.addCurrency(container, governor.getPurse());
                    governor.setPurse(left);
                    // items of a delivery that did not happen go back into the treasury
                    Iterator<ItemStack> iterator = governor.getCarried().iterator();
                    while (iterator.hasNext()) {
                        ItemStack stack = iterator.next();
                        ItemStack rest = GovernorGarrison.insert(container, stack);
                        if (rest.isEmpty()) iterator.remove();
                        else stack.setCount(rest.getCount());
                    }
                    container.setChanged();
                    data.lastKnownTreasury = GovernorGarrison.countCurrency(container);
                }
                task = null;
            }
        }
    }

    private void abortTask() {
        task = null;
    }

    /**
     * G1, G9: the alarm or the siege has just begun. He drops what he was doing (taxes, quests, a walk to a noble) and
     * goes back to his post - only carrying money to the treasury he finishes. Guards on an upkeep break go back on
     * duty unless they starve or have nothing to shoot.
     */
    private void onAlarmStarted(Map<UUID, AbstractRecruitEntity> byId) {
        if (task != null && task.type != TaskType.DEPOSIT) abortTask();
        Iterator<Map.Entry<UUID, Long>> iterator = breaks.entrySet().iterator();
        while (iterator.hasNext()) {
            AbstractRecruitEntity recruit = byId.get(iterator.next().getKey());
            if (recruit == null || recruit.getHunger() < 10F || GovernorSiege.outOfAmmo(recruit)) continue;
            recruit.forcedUpkeep = false;
            iterator.remove();
        }
    }

    /** Called when the Governor is appointed or removed from office. */
    public void reset() {
        task = null;
        siege.stop(null);
        moduleHires.clear();
        breaks.clear();
        breakCooldown.clear();
        wasRuling = false;
        postTreasury = null;
        postStand = null;
        lastFree.clear();
    }

    /** He has something to do: walking to the bell, a noble or the treasury. */
    public boolean hasTask() {
        return task != null;
    }

    public boolean isTravelling() {
        return travelling;
    }

    /**
     * Returns true while the Governor is outside his claim: he walks there in steps of up to 48 blocks
     * (his chunk has to be loaded, like for every recruit). Inside the claim his home is set once.
     */
    private boolean travelToClaim(ServerLevel level, RecruitsClaim claim) {
        if (GovernorManager.isInClaim(claim, governor.blockPosition())) {
            travelling = false;
            if (governor.getHomePos() == null || !GovernorManager.isInClaim(claim, governor.getHomePos())) {
                governor.setHomePos(governor.blockPosition());
            }
            return false;
        }

        travelling = true;
        abortTask();

        ChunkPos nearest = null;
        double best = Double.MAX_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            double dx = chunk.getMiddleBlockX() - governor.getX();
            double dz = chunk.getMiddleBlockZ() - governor.getZ();
            double dist = dx * dx + dz * dz;
            if (dist < best) {
                best = dist;
                nearest = chunk;
            }
        }
        if (nearest == null) return true;

        Vec3 from = governor.position();
        Vec3 to = new Vec3(nearest.getMiddleBlockX() + 0.5D, from.y, nearest.getMiddleBlockZ() + 0.5D);
        Vec3 step = to;
        if (from.distanceTo(to) > 48D) {
            step = from.add(to.subtract(from).normalize().scale(48D));
        }
        BlockPos stepPos = BlockPos.containing(step);
        double y = from.y;
        if (level.isLoaded(stepPos)) {
            y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, stepPos.getX(), stepPos.getZ());
        }
        holdAt(governor, new Vec3(step.x, y, step.z), 4D);
        return true;
    }

    private void planTask(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison) {
        BlockPos treasury = data.getTreasuryPos();
        boolean treasuryOk = treasury != null && !data.treasuryMissing;
        long dayTime = level.getDayTime();
        long day = dayTime / 24000L;
        long time = dayTime % 24000L;

        // the only time he leaves his post (apart from hiring): the villagers' meeting - not while the claim is threatened
        if (treasuryOk && !siege.isAlarm() && isMeeting(time, claim)) {
            if (planQuestTurnIn(level, claim, data)) return;
            if (planTaxes(level, claim, data, day, time)) return;
            if (planQuestAccept(level, claim, data, day)) return;
        }

        // carry money and items back first (taxes, refunds, rewards)
        if (governor.getPurse() > 0 || governor.hasCarried()) {
            if (treasuryOk) task = new Task(TaskType.DEPOSIT, treasury, null, null, 0, false);
            return;
        }

        // units the modules asked for (workers for new buildings) come before the garrison, the budget is shared
        if (treasuryOk && !siege.isAlarm() && planModuleHire(level, claim, data, day)) return;

        if (treasuryOk) planRecruiting(level, claim, data, garrison, day);
        else data.setRecruitStatus("no_treasury", "");
    }

    // ------------------------------------------------------------------ taxes

    /** Taxes once a day at the meeting time, collected at the bell of the nearest village of the claim. */
    private boolean planTaxes(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, long day, long time) {
        if (data.getTaxLevel() <= 0 || data.getLastTaxDay() == day) return false;
        // late at the meeting there is no time for the walk any more, the daily term has its own time
        if (time > 11000 && !GovernorDayLoader.isDayTerm(claim.getUUID())) return false;
        List<RecruitsVillage> villages = GovernorManager.getVillages(claim);
        if (villages.isEmpty()) return false;

        BlockPos bell = null;
        double best = Double.MAX_VALUE;
        for (RecruitsVillage village : villages) {
            double dist = village.getCenter().distSqr(governor.blockPosition());
            if (dist < best) {
                best = dist;
                bell = village.getCenter();
            }
        }
        data.setLastTaxDay(day);
        data.setTaxToday(0);
        task = new Task(TaskType.COLLECT_TAX, bell, null, null, 0, false);
        return true;
    }

    private void collectTaxes(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, long day) {
        int taxLevel = data.getTaxLevel();
        int inhabitants = GovernorManager.getInhabitants(level, claim);
        int amount = (inhabitants / 10) * taxLevel * RecruitsServerConfig.GovernorTaxPer10Inhabitants.get();
        data.setLastTaxDay(day);
        data.setTaxToday(amount);
        governor.setPurse(governor.getPurse() + amount);
        governor.addGovernorXp(XP_TAX);

        int penalty = switch (taxLevel) {
            case 1 -> RecruitsServerConfig.GovernorTaxReputationPenaltyLow.get();
            case 2 -> RecruitsServerConfig.GovernorTaxReputationPenaltyMedium.get();
            case 3 -> RecruitsServerConfig.GovernorTaxReputationPenaltyHigh.get();
            default -> 0;
        };
        UUID owner = governor.getOwnerUUID();
        if (owner == null) return;

        // the villagers do not like taxes: the owner loses reputation in every village of the claim
        RecruitsVillageManager villageManager = VillageEvents.villageManager;
        if (penalty > 0 && villageManager != null) {
            RecruitsVillageManager.Actor actor = new RecruitsVillageManager.Actor(owner, RecruitsVillageManager.getFactionOf(level.getServer(), owner));
            for (RecruitsVillage village : GovernorManager.getVillages(claim)) {
                villageManager.addReputation(village, actor, -penalty);
            }
        }
        MinecraftForge.EVENT_BUS.post(new GovernorEvent.TaxCollected(governor, claim, level, owner, taxLevel, amount, inhabitants, penalty));
    }

    // ------------------------------------------------------------------ village quests

    /** A finished mission of the owner from a noble of the claim: go to that noble and turn it in. */
    private boolean planQuestTurnIn(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data) {
        RecruitsVillageManager villageManager = VillageEvents.villageManager;
        UUID owner = governor.getOwnerUUID();
        if (data.getQuestMode() <= 0 || villageManager == null || owner == null) return false;

        for (NobleQuestProgress progress : villageManager.getActiveQuests(owner)) {
            if (!progress.completed || progress.isExpired(level.getGameTime())) continue;
            if (!RecruitsVillageManager.canGovernorDo(progress.quest.type)) continue;
            RecruitsVillage village = findClaimVillage(claim, progress.villageId);
            if (village == null) continue;
            VillagerNobleEntity noble = progress.nobleId != null
                    ? findLoadedNoble(level, villageManager, village, progress.nobleId)
                    : findNearestNoble(level, villageManager, village);
            if (noble == null) continue;

            Task turnIn = new Task(TaskType.QUEST, null, noble.getUUID(), null, 0, false);
            turnIn.village = village.getId();
            turnIn.quest = progress.quest.id;
            task = turnIn;
            return true;
        }
        return false;
    }

    /**
     * Once a day, when the owner's reputation in a village of the claim is below the chosen threshold and he has
     * no mission of the claim running: take a mission of a noble there for him, whatever he can do himself:
     * a delivery or a tribute if the treasury holds the items or the coins (he brings them right away), the defense
     * of a raid, a war or monster hunt for the garrison, the night watch if enough of the garrison stands in the
     * village. Bounties, messengers and animals are left to the player.
     */
    private boolean planQuestAccept(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, long day) {
        RecruitsVillageManager villageManager = VillageEvents.villageManager;
        UUID owner = governor.getOwnerUUID();
        if (data.getQuestMode() <= 0 || villageManager == null || owner == null || !RecruitsVillageManager.isQuestsEnabled()) return false;
        if (data.getLastQuestDay() == day) return false;

        List<RecruitsVillage> villages = GovernorManager.getVillages(claim);
        // one mission of the claim at a time
        for (NobleQuestProgress active : villageManager.getActiveQuests(owner)) {
            if (active.isExpired(level.getGameTime())) continue;
            for (RecruitsVillage village : villages) if (village.getId().equals(active.villageId)) return false;
        }

        String faction = RecruitsVillageManager.getFactionOf(level.getServer(), owner);
        Container treasury = GovernorGarrison.getContainer(level, data.getTreasuryPos());
        List<AbstractRecruitEntity> garrison = GovernorManager.findGarrison(level, claim, owner);
        // what he may give away: nothing the claim keeps for its projects, its garrison, its budget
        QuestBudget spare = new QuestBudget(level, claim, data, treasury, garrison, owner, day);

        for (RecruitsVillage village : villages) {
            int reputation = villageManager.getEffectiveReputation(village, owner, faction);
            if (!data.wantsQuest(reputation)) continue;
            if (RecruitsVillageManager.isReputationEnabled() && NobleReputation.getTier(reputation) == NobleReputation.Tier.HOSTILE) continue;

            for (VillagerNobleEntity noble : villageManager.getLoadedNobles(level, village)) {
                NobleQuest chosen = null;
                int best = 0;
                for (NobleQuest offer : villageManager.getOffers(level, village, noble.getUUID())) {
                    if (offer.takenBy.contains(owner) || !RecruitsVillageManager.canGovernorDo(offer.type)) continue;
                    int rank = rankForGovernor(level, village, offer, spare, garrison);
                    if (rank > best) {
                        best = rank;
                        chosen = offer;
                    }
                }
                if (chosen == null) continue;

                if (chosen.type == NobleQuest.Type.DELIVERY) takeItems(treasury, chosen, spare.allowance);
                if (chosen.type == NobleQuest.Type.TRIBUTE) {
                    takeCoins(treasury, chosen.count);
                    // a tribute is spending: it counts against the daily budget
                    data.addSpent(day, chosen.count);
                }

                data.setLastQuestDay(day);
                Task accept = new Task(TaskType.QUEST, null, noble.getUUID(), null, 0, false);
                accept.village = village.getId();
                accept.offer = chosen.id;
                task = accept;
                return true;
            }
        }
        return false;
    }

    /**
     * How much the Governor wants a mission, 0 if he cannot do it now: what he can finish at once first, then the
     * raid, the war, the watch, the hunts.
     */
    private static int rankForGovernor(ServerLevel level, RecruitsVillage village, NobleQuest offer,
                                       QuestBudget spare, List<AbstractRecruitEntity> garrison) {
        return switch (offer.type) {
            case DELIVERY -> spare.items(offer) >= offer.count ? 6 : 0;
            case TRIBUTE -> spare.coins >= offer.count ? 5 : 0;
            case RAID_DEFENSE -> garrison.isEmpty() ? 0 : 4;
            case WAR_HUNT -> garrison.isEmpty() ? 0 : 3;
            case GUARD -> {
                int there = 0;
                for (AbstractRecruitEntity recruit : garrison) {
                    if (village.isInRange(level.dimension(), recruit.blockPosition())) there++;
                }
                yield there >= NobleQuestRegistry.guardRecruits(offer) ? 2 : 0;
            }
            case MONSTER_HUNT, RAIDER_HUNT -> garrison.isEmpty() ? 0 : 1;
            default -> 0;
        };
    }

    /**
     * What the Governor may give away for missions of the nobles, worked out once per decision:
     * <ul>
     *     <li>items: what lies in the treasury, minus what the claim keeps for its projects (the modules: builds,
     *     workers, crafter, specialities), minus the loadout of the garrison, minus food for its upkeep;</li>
     *     <li>coins: nothing while the garrison is not full (hiring comes first) and only within the rest of the
     *     daily budget; a day's budget always stays in the treasury.</li>
     * </ul>
     */
    private static final class QuestBudget {
        /** Food per recruit of the garrison that stays for the upkeep. */
        private static final int FOOD_PER_RECRUIT = 8;

        final Map<Item, Integer> allowance = new HashMap<>();
        final int coins;

        QuestBudget(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, @Nullable Container treasury,
                    List<AbstractRecruitEntity> garrison, UUID owner, long day) {
            if (treasury == null) {
                this.coins = 0;
                return;
            }
            Map<Item, Integer> stock = new HashMap<>();
            for (int i = 0; i < treasury.getContainerSize(); i++) {
                ItemStack stack = treasury.getItem(i);
                if (!stack.isEmpty()) stock.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }

            // the projects of the claim (the modules know them)
            Map<ResourceLocation, Integer> reserved = new HashMap<>();
            ServerLevel overworld = level.getServer().overworld();
            for (IGovernorModule module : GovernorModules.getAll()) {
                GovernorContext ctx = GovernorAccess.forClaim(overworld, claim.getUUID(), module.id());
                if (ctx == null) break;
                try {
                    module.collectReservedItems(ctx, reserved);
                } catch (Exception ignored) {
                    // a module that fails keeps nothing back
                }
            }
            Map<Item, Integer> keep = new HashMap<>();
            reserved.forEach((id, amount) -> {
                Item item = ForgeRegistries.ITEMS.getValue(id);
                if (item != null && item != Items.AIR) keep.merge(item, amount, Integer::sum);
            });
            // the loadout of the garrison is never given away
            for (GovernorUnitType type : GovernorUnitType.values()) {
                for (int slot = 0; slot < ClaimGovernorData.LOADOUT_SLOTS; slot++) {
                    Item item = GovernorGarrison.getItem(data.getLoadout(type, slot));
                    if (item != null && item != Items.AIR) keep.put(item, Integer.MAX_VALUE);
                }
            }
            int foodReserve = garrison.size() * FOOD_PER_RECRUIT;

            Item currency = GovernorGarrison.getCurrency();
            stock.forEach((item, count) -> {
                if (item == currency) return;
                int kept = keep.getOrDefault(item, 0);
                if (item.isEdible()) kept = (int) Math.min(Integer.MAX_VALUE, (long) kept + foodReserve);
                int free = count - kept;
                if (free > 0) allowance.put(item, free);
            });

            // coins: hiring first, then within the budget, a day's budget stays
            int inTreasury = stock.getOrDefault(currency, 0);
            boolean hiring = GovernorManager.countGarrison(level, claim, owner) < data.getTotalQuota();
            int free = Math.min(data.getRemainingBudget(day), inTreasury - data.getBudgetPerDay());
            this.coins = hiring ? 0 : Math.max(0, free);
        }

        /** How many of the delivery's items he may give away. */
        int items(NobleQuest quest) {
            int count = 0;
            for (Map.Entry<Item, Integer> entry : allowance.entrySet()) {
                if (quest.matchesDeliveryItem(new ItemStack(entry.getKey()))) count += entry.getValue();
            }
            return count;
        }
    }

    /** Takes the coins of a tribute out of the treasury (they go to the village). */
    private static void takeCoins(@Nullable Container container, int amount) {
        if (container == null) return;
        Item currency = GovernorGarrison.getCurrency();
        for (int i = 0; i < container.getContainerSize() && amount > 0; i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.is(currency)) continue;
            int take = Math.min(amount, stack.getCount());
            stack.shrink(take);
            if (stack.isEmpty()) container.setItem(i, ItemStack.EMPTY);
            amount -= take;
        }
        container.setChanged();
    }

    private void handleQuest(ServerLevel level, RecruitsClaim claim, Task current) {
        RecruitsVillageManager villageManager = VillageEvents.villageManager;
        UUID owner = governor.getOwnerUUID();
        if (villageManager == null || owner == null || current.village == null) return;
        RecruitsVillage village = findClaimVillage(claim, current.village);
        if (village == null) return;
        String faction = RecruitsVillageManager.getFactionOf(level.getServer(), owner);
        String name = governor.getName().getString();

        UUID questId = current.quest;
        boolean delivered = false;
        if (current.offer != null) {
            NobleQuestProgress progress = villageManager.acceptQuestFor(level, owner, faction, village, current.entity, current.offer);
            if (progress == null) return;
            notifyOwner(level, Component.translatable("chat.recruits.governor.quest_accepted", name, progress.quest.getDescription()));
            if (progress.quest.type != NobleQuest.Type.DELIVERY && progress.quest.type != NobleQuest.Type.TRIBUTE) return;
            // he brought the items or the coins: hand them over right away
            if (progress.quest.type == NobleQuest.Type.DELIVERY) governor.getCarried().clear();
            questId = progress.quest.id;
            delivered = true;
        }
        if (questId == null) return;

        Component description = null;
        for (NobleQuestProgress progress : villageManager.getActiveQuests(owner)) {
            if (progress.quest.id.equals(questId)) description = progress.quest.getDescription();
        }
        if (description == null) return;
        int reward = villageManager.turnInQuestFor(level, owner, faction, village, questId, delivered);
        if (reward < 0) return;
        governor.setPurse(governor.getPurse() + reward);
        governor.addGovernorXp(XP_QUEST);
        notifyOwner(level, Component.translatable("chat.recruits.governor.quest_turned_in", name, description, claim.getName()));
    }

    @Nullable
    private static RecruitsVillage findClaimVillage(RecruitsClaim claim, @Nullable UUID villageId) {
        if (villageId == null) return null;
        for (RecruitsVillage village : GovernorManager.getVillages(claim)) {
            if (village.getId().equals(villageId)) return village;
        }
        return null;
    }

    @Nullable
    private static VillagerNobleEntity findLoadedNoble(ServerLevel level, RecruitsVillageManager villageManager, RecruitsVillage village, UUID nobleId) {
        for (VillagerNobleEntity noble : villageManager.getLoadedNobles(level, village)) {
            if (noble.getUUID().equals(nobleId)) return noble;
        }
        return null;
    }

    @Nullable
    private VillagerNobleEntity findNearestNoble(ServerLevel level, RecruitsVillageManager villageManager, RecruitsVillage village) {
        VillagerNobleEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (VillagerNobleEntity noble : villageManager.getLoadedNobles(level, village)) {
            double dist = noble.distanceToSqr(governor);
            if (dist < bestDist) {
                bestDist = dist;
                best = noble;
            }
        }
        return best;
    }

    private static int countItems(Container container, NobleQuest quest) {
        int count = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (quest.matchesDeliveryItem(stack)) count += stack.getCount();
        }
        return count;
    }

    /** Moves the items of a delivery quest from the treasury into the Governor's hands, only what he may give away. */
    private void takeItems(Container container, NobleQuest quest, Map<Item, Integer> allowance) {
        int left = quest.count;
        for (int i = 0; i < container.getContainerSize() && left > 0; i++) {
            ItemStack stack = container.getItem(i);
            if (!quest.matchesDeliveryItem(stack)) continue;
            int may = allowance.getOrDefault(stack.getItem(), 0);
            int take = Math.min(Math.min(left, stack.getCount()), may);
            if (take <= 0) continue;
            allowance.put(stack.getItem(), may - take);
            ItemStack taken = stack.copy();
            taken.setCount(take);
            governor.getCarried().add(taken);
            stack.shrink(take);
            if (stack.isEmpty()) container.setItem(i, ItemStack.EMPTY);
            left -= take;
        }
        container.setChanged();
    }

    // ------------------------------------------------------------------ modules of addons

    /** Slow tick: onInterval. Once a day at the meeting: daily check and report. */
    /** Ticks between two plannings of the modules. */
    private static final long MODULE_UPDATE_TICKS = 1200L;

    private void runModules(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, boolean slowTick) {
        if (slowTick) {
            GovernorModules.forEach("onInterval", module -> module.onInterval(context(level, claim, data, module)));
        }
        // planning once per minute (and when the owner opens the screen, see MessageGovernorRequestData)
        GovernorManager.updateModules(level, claim, data, MODULE_UPDATE_TICKS);

        long dayTime = level.getDayTime();
        long day = dayTime / 24000L;
        long time = dayTime % 24000L;
        if (!isMeeting(time, claim) || data.getLastModuleDay() == day) return;
        data.setLastModuleDay(day);

        // requests nobody could serve for too long are dropped, the modules ask again now if they still need them
        moduleHires.values().removeIf(request -> request.getExpiresDay() < day);

        GovernorModules.forEach("onDailyCheck", module -> module.onDailyCheck(context(level, claim, data, module)));

        GovernorReport report = new GovernorReport();
        GovernorModules.forEach("appendReport", module -> module.appendReport(context(level, claim, data, module), report));
        if (!report.isEmpty()) deliverReport(level, claim, data, report);
    }

    /** The villagers' meeting, or the daily term of an unloaded claim (GovernorDayLoader) at any time of day. */
    private static boolean isMeeting(long time, RecruitsClaim claim) {
        return (time >= MEETING_START && time < MEETING_END) || GovernorDayLoader.isDayTerm(claim.getUUID());
    }

    private GovernorContext context(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, IGovernorModule module) {
        return new GovernorContext(level, claim, data, module.id(), governor, this);
    }

    /** One message to the owner; if he is offline it waits for his next login. */
    private void deliverReport(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, GovernorReport report) {
        Component header = Component.translatable("chat.recruits.governor.report", governor.getName().getString(), claim.getName());
        UUID owner = governor.getOwnerUUID();
        if (owner != null && level.getServer().getPlayerList().getPlayer(owner) != null) {
            GovernorManager.sendReport(level, owner, header, report.getLines());
            data.setPendingReport(new ArrayList<>());
        }
        else {
            List<String> lines = new ArrayList<>();
            lines.add(Component.Serializer.toJson(header));
            for (Component line : report.getLines()) lines.add(Component.Serializer.toJson(line));
            data.setPendingReport(lines);
        }
    }

    public void queueHire(HireRequest request, long day) {
        request.setExpiresDay(day + request.getValidDays());
        HireRequest old = moduleHires.put(request.getKey(), request);
        if (old != null) request.setStatus(old.getStatus());
    }

    public void cancelHire(String key) {
        moduleHires.remove(key);
    }

    @Nullable
    public HireRequest getHireRequest(String key) {
        return moduleHires.get(key);
    }

    /**
     * The open module request with the highest priority that can be served now: a free unit of that type
     * in the claim, or a noble who offers it. Same rules as the garrison: budget, coins, limits, reputation.
     */
    private boolean planModuleHire(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, long day) {
        if (moduleHires.isEmpty()) return false;
        UUID owner = governor.getOwnerUUID();
        if (owner == null) return false;

        List<HireRequest> requests = new ArrayList<>(moduleHires.values());
        requests.sort(Comparator.comparingInt(HireRequest::getPriority).reversed());

        // garrison requests count against the garrison limit, the others against the player limit
        boolean playerFull = !GovernorHiring.canOwnerTakeUnit(owner, claim.getOwnerFactionStringID());
        boolean garrisonFull = GovernorManager.countGarrison(level, claim, owner) >= GovernorManager.getGarrisonCap(claim);
        requests.removeIf(request -> {
            boolean full = request.isGarrison() ? garrisonFull : playerFull;
            if (full) request.setStatus(request.isGarrison() ? "cap_reached" : "limit");
            return full;
        });
        if (requests.isEmpty()) return false;
        int budget = data.getRemainingBudget(day);
        int coins = data.lastKnownTreasury;
        if (budget <= 0 || coins <= 0) {
            String status = budget <= 0 ? (data.getBudgetPerDay() <= 0 ? "no_budget" : "budget_spent") : "no_coins";
            for (HireRequest request : requests) request.setStatus(status);
            return false;
        }
        int limit = Math.min(budget, coins);

        GovernorHiring.Sources sources = GovernorHiring.findSources(level, claim);
        sources.freeUnits().sort(Comparator.comparingDouble(r -> r.distanceToSqr(governor)));

        for (HireRequest request : requests) {
            ResourceLocation id = request.getEntityId();
            String status = "no_source";

            for (AbstractRecruitEntity candidate : sources.freeUnits()) {
                if (!id.equals(GovernorHiring.getEntityId(candidate))) continue;
                if (candidate.getCost() <= limit) {
                    startModuleHire(data, candidate.getUUID(), request, candidate.getCost(), false);
                    return true;
                }
                status = "too_expensive";
            }

            for (VillagerNobleEntity noble : sources.nobles()) {
                RecruitsHireTrade trade = GovernorHiring.findTrade(noble, id);
                if (trade == null) continue;
                int price = GovernorHiring.getPrice(level, owner, noble, trade);
                if (price < 0) {
                    if (status.equals("no_source")) status = "locked";
                    continue;
                }
                if (price > limit) {
                    status = "too_expensive";
                    continue;
                }
                if (GovernorHiring.lacksVillager(level, noble, owner)) {
                    status = "no_villagers";
                    continue;
                }
                startModuleHire(data, noble.getUUID(), request, price, true);
                return true;
            }
            request.setStatus(status);
        }
        return false;
    }

    private void startModuleHire(ClaimGovernorData data, UUID source, HireRequest request, int cost, boolean fromNoble) {
        request.setStatus("hiring");
        Task withdraw = new Task(TaskType.WITHDRAW, data.getTreasuryPos(), null, null, cost, fromNoble);
        Task hire = new Task(TaskType.HIRE, null, source, null, cost, fromNoble);
        hire.request = request;
        withdraw.next = hire;
        task = withdraw;
    }

    /** Hires the unit a module asked for as a normal unit of the owner (not into the garrison), then calls the module. */
    private boolean hireForModule(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, Task current) {
        HireRequest request = current.request;
        UUID owner = governor.getOwnerUUID();
        if (request == null || owner == null || current.entity == null) return false;
        String factionId = claim.getOwnerFactionStringID();
        if (request.isGarrison()) {
            if (GovernorManager.countGarrison(level, claim, owner) >= GovernorManager.getGarrisonCap(claim)) {
                request.setStatus("cap_reached");
                return false;
            }
        }
        else if (!GovernorHiring.canOwnerTakeUnit(owner, factionId)) {
            request.setStatus("limit");
            return false;
        }

        ResourceLocation id = request.getEntityId();
        Entity source = level.getEntity(current.entity);
        AbstractRecruitEntity unit;
        @Nullable VillagerNobleEntity fromNoble = null;
        @Nullable RecruitsHireTrade nobleTrade = null;
        int paid = current.cost;

        if (!current.fromNoble) {
            if (!(source instanceof AbstractRecruitEntity free) || !free.isAlive() || free.isOwned()
                    || !id.equals(GovernorHiring.getEntityId(free))) return false;
            unit = free;
        }
        else {
            if (!(source instanceof VillagerNobleEntity noble) || !noble.isAlive()) return false;
            RecruitsHireTrade trade = GovernorHiring.findTrade(noble, id);
            if (trade == null) return false;
            int price = GovernorHiring.getPrice(level, owner, noble, trade);
            if (price < 0 || price > governor.getPurse()) return false;
            Optional<EntityType<?>> type = EntityType.byString(id.toString());
            if (type.isEmpty()) return false;
            unit = GovernorHiring.createFromNoble(level, noble, type.get(), owner);
            if (unit == null) return false;
            paid = price;
            fromNoble = noble;
            nobleTrade = trade;
        }

        if (request.isGarrison()) GovernorGarrison.hireIntoGarrison(level, unit, owner, governor.getOwnerName(), factionId, claim.getUUID());
        else GovernorHiring.hireForOwner(level, unit, owner, governor.getOwnerName(), factionId);
        if (fromNoble != null) {
            level.addFreshEntity(unit);
            fromNoble.doTrade(nobleTrade.resourceLocation, GovernorHiring.getReputation(level, owner, fromNoble));
        }

        governor.setPurse(governor.getPurse() - paid);
        if (paid < current.cost) data.addSpent(level.getDayTime() / 24000L, paid - current.cost);
        governor.addGovernorXp(XP_HIRE);
        moduleHires.remove(request.getKey());
        request.setStatus("hired");
        try {
            request.getOnHired().accept(unit);
        } catch (Exception e) {
            org.apache.logging.log4j.LogManager.getLogger().error("Governor hire callback {} failed", request.getKey(), e);
        }
        return true;
    }

    // ------------------------------------------------------------------ recruiting

    private void planRecruiting(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison, long day) {
        int[] counts = new int[GovernorUnitType.COUNT];
        for (AbstractRecruitEntity recruit : garrison) {
            GovernorUnitType type = GovernorUnitType.of(recruit);
            if (type != null) counts[type.getIndex()]++;
        }
        List<GovernorUnitType> needed = new ArrayList<>();
        for (GovernorUnitType type : GovernorUnitType.values()) {
            if (data.getQuota(type) > counts[type.getIndex()]) needed.add(type);
        }
        if (needed.isEmpty()) {
            data.setRecruitStatus(data.getTotalQuota() > 0 ? "quota_met" : "no_quota", "");
            return;
        }
        needed.sort(Comparator.comparingInt((GovernorUnitType type) -> data.getQuota(type) - counts[type.getIndex()]).reversed());

        int cap = GovernorManager.getGarrisonCap(claim);
        // module units (workers) count too
        if (GovernorManager.countGarrison(level, claim, governor.getOwnerUUID()) >= cap) {
            data.setRecruitStatus("cap_reached", cap);
            return;
        }
        String factionId = claim.getOwnerFactionStringID();
        if (!GovernorGarrison.canFactionAddNPC(factionId)) {
            data.setRecruitStatus("faction_limit", "");
            return;
        }
        int budget = data.getRemainingBudget(day);
        if (budget <= 0) {
            data.setRecruitStatus(data.getBudgetPerDay() <= 0 ? "no_budget" : "budget_spent", "");
            return;
        }
        int coins = data.lastKnownTreasury;
        if (coins <= 0) {
            data.setRecruitStatus("no_coins", "");
            return;
        }
        int limit = Math.min(budget, coins);
        UUID owner = governor.getOwnerUUID();

        // free recruits in the claim and the nobles of its villages
        GovernorHiring.Sources sources = GovernorHiring.findSources(level, claim);
        List<AbstractRecruitEntity> freeRecruits = sources.freeUnits();
        Set<VillagerNobleEntity> nobles = sources.nobles();
        // alarm or siege (Q2): only nobles in the claim, he does not go out over the wall
        if (siege.isAlarm()) nobles.removeIf(noble -> !GovernorManager.isInClaim(claim, noble.blockPosition()));
        freeRecruits.sort(Comparator.comparingDouble(r -> r.distanceToSqr(governor)));

        boolean nobleWithTrade = false;
        boolean tooExpensive = false;
        boolean locked = false;
        boolean noVillagers = false;
        int cheapest = Integer.MAX_VALUE;

        for (GovernorUnitType type : needed) {
            // 1. a free recruit in the claim
            for (AbstractRecruitEntity candidate : freeRecruits) {
                if (GovernorUnitType.of(candidate) != type) continue;
                if (candidate.getCost() <= limit) {
                    startHire(data, candidate.getUUID(), type, candidate.getCost(), false);
                    data.setRecruitStatus("hiring", type.getIndex());
                    return;
                }
                tooExpensive = true;
                cheapest = Math.min(cheapest, candidate.getCost());
            }

            // 2. a noble of a village in the claim
            for (VillagerNobleEntity noble : nobles) {
                RecruitsHireTrade trade = findTrade(noble, type);
                if (trade == null) continue;
                nobleWithTrade = true;
                int price = getPrice(level, owner, noble, trade);
                if (price < 0) {
                    locked = true;
                    continue;
                }
                if (price > limit) {
                    tooExpensive = true;
                    cheapest = Math.min(cheapest, price);
                    continue;
                }
                if (RecruitsServerConfig.NobleVillagerNeedsVillagers.get() && GovernorHiring.pickVillager(level, noble, owner) == null) {
                    noVillagers = true;
                    continue;
                }
                startHire(data, noble.getUUID(), type, price, true);
                data.setRecruitStatus("hiring", type.getIndex());
                return;
            }
        }

        if (noVillagers) data.setRecruitStatus("no_villagers", RecruitsVillageManager.MIN_JOBLESS_FOR_HIRE);
        else if (tooExpensive) data.setRecruitStatus("too_expensive", cheapest == Integer.MAX_VALUE ? "?" : cheapest);
        else if (locked) data.setRecruitStatus("locked", "");
        else if (nobles.isEmpty() && freeRecruits.isEmpty()) data.setRecruitStatus("no_noble", "");
        else if (!nobleWithTrade) data.setRecruitStatus("no_trade", "");
        else data.setRecruitStatus("no_source", "");
    }

    private void startHire(ClaimGovernorData data, UUID source, GovernorUnitType type, int cost, boolean fromNoble) {
        Task withdraw = new Task(TaskType.WITHDRAW, data.getTreasuryPos(), null, type, cost, fromNoble);
        withdraw.next = new Task(TaskType.HIRE, null, source, type, cost, fromNoble);
        task = withdraw;
    }

    /** Price for the owner: the noble's reputation price, −1 if the owner may not buy it (embargo, reputation). */
    private int getPrice(ServerLevel level, @Nullable UUID owner, VillagerNobleEntity noble, RecruitsHireTrade trade) {
        return GovernorHiring.getPrice(level, owner, noble, trade);
    }

    @Nullable
    private static RecruitsHireTrade findTrade(VillagerNobleEntity noble, GovernorUnitType type) {
        return GovernorHiring.findTrade(noble, type.getEntityId());
    }

    private boolean hire(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, Task current) {
        UUID owner = governor.getOwnerUUID();
        if (owner == null || current.unitType == null || current.entity == null) return false;
        String factionId = claim.getOwnerFactionStringID();
        if (!GovernorGarrison.canFactionAddNPC(factionId)) return false;
        if (GovernorManager.countGarrison(level, claim, owner) >= GovernorManager.getGarrisonCap(claim)) return false;

        String ownerName = governor.getOwnerName();
        Entity source = level.getEntity(current.entity);
        AbstractRecruitEntity recruit;
        int paid = current.cost;

        if (!current.fromNoble) {
            if (!(source instanceof AbstractRecruitEntity free) || !free.isAlive() || free.isOwned()
                    || GovernorUnitType.of(free) != current.unitType) return false;
            recruit = free;
            GovernorGarrison.hireIntoGarrison(level, recruit, owner, ownerName, factionId, claim.getUUID());
        } else {
            if (!(source instanceof VillagerNobleEntity noble) || !noble.isAlive()) return false;
            RecruitsHireTrade trade = findTrade(noble, current.unitType);
            if (trade == null) return false;
            int price = getPrice(level, owner, noble, trade);
            if (price < 0 || price > governor.getPurse()) return false;
            paid = price;

            // from one of the noble's villagers (look, name, items) or next to the noble, see GovernorHiring
            recruit = GovernorHiring.createFromNoble(level, noble, current.unitType.getEntityType(), owner);
            if (recruit == null) return false;

            GovernorGarrison.hireIntoGarrison(level, recruit, owner, ownerName, factionId, claim.getUUID());
            level.addFreshEntity(recruit);

            if (recruit instanceof ICompanion) {
                for (int i = 0; i < 4; i++) {
                    recruit.addXp(RecruitsServerConfig.RecruitsMaxXpForLevelUp.get());
                    recruit.checkLevel();
                }
            }
            noble.doTrade(trade.resourceLocation, GovernorHiring.getReputation(level, owner, noble));
        }

        governor.setPurse(governor.getPurse() - paid);
        // paid less than withdrawn (cheaper by now): the rest goes back with the next deposit, the budget only counts what was paid
        if (paid < current.cost) data.addSpent(level.getDayTime() / 24000L, paid - current.cost);
        governor.addGovernorXp(XP_HIRE);
        recruit.setHoldPos(governor.position());
        recruit.setFollowState(3);
        data.setRecruitStatus("hired", current.unitType.getIndex());
        return true;
    }
}
