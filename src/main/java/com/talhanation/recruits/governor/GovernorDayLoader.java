package com.talhanation.recruits.governor;

import com.talhanation.recruits.Main;
import com.talhanation.recruits.api.governor.GovernorModules;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.GovernorEntity;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.common.world.ForgeChunkManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Daily term of office of a Governor whose claim is not loaded: once a day the whole claim is loaded for a short
 * time, as if the owner stood there. Taxes, the count of inhabitants, the noble election, the daily check of the
 * modules (Workers production) and hiring run for real in this time. During the term the claim counts as the
 * villagers' meeting ({@link #isDayTerm}), whatever the time of day.
 * <ul>
 *     <li>Never two claims at the same time: one claim after the other, spread over the whole day.</li>
 *     <li>A claim is released as soon as its Governor and the modules are done, after {@link #MAX_LOADED_TICKS}
 *     at the latest.</li>
 *     <li>Claims with more than {@code GovernorDayMaxChunks} chunks are not loaded.</li>
 *     <li>A claim whose Governor is loaded anyway (a player is near) is tried again later; who waited longest comes
 *     first, also on the next day.</li>
 * </ul>
 * Tickets belong to the claim UUID; left over tickets (crash) are removed when the server starts.
 */
public final class GovernorDayLoader {

    /** Ticks a claim stays loaded at least: the entities are there, the modules book what was simulated. */
    private static final long MIN_LOADED_TICKS = 100L;
    /** Ticks a claim stays loaded at most. */
    private static final long MAX_LOADED_TICKS = 600L;
    /** A claim whose Governor was loaded anyway is tried again after this many ticks. */
    private static final long RETRY_TICKS = 1200L;
    private static final long DAY_TICKS = 24000L;
    private static final Logger LOGGER = LogManager.getLogger();

    /** Ticks after loading before the term starts at the earliest: the entities of the claim come a bit later. */
    private static final long READY_TICKS = 40L;

    private static final class Loaded {
        final UUID claimId;
        final List<ChunkPos> chunks;
        final long since;
        /** All entities of the claim are there: the Governor and the modules may count now. */
        boolean ready;

        Loaded(UUID claimId, List<ChunkPos> chunks, long since) {
            this.claimId = claimId;
            this.chunks = chunks;
            this.since = since;
        }
    }

    /** The claim of the term now, null = none. */
    @Nullable
    private static Loaded current;
    private static final Map<UUID, Long> LAST_LOADED = new HashMap<>();
    private static final Deque<UUID> QUEUE = new ArrayDeque<>();
    /** Claims to try again later today: claim -> game time. */
    private static final Map<UUID, Long> RETRY = new HashMap<>();
    private static long plannedDay = -1;
    /** Time of day of the next term, and the time between two terms. */
    private static long nextStart;
    private static long spacing = DAY_TICKS;

    private GovernorDayLoader() {
    }

    /** Log for tests, only with GovernorDayLog in the config. */
    private static void log(String message, Object... args) {
        if (RecruitsServerConfig.GovernorDayLog.get()) LOGGER.info("[Governor-Day] " + message, args);
    }

    /**
     * True while the claim is loaded for its daily term and all its entities are there: it counts as the
     * villagers' meeting.
     */
    public static boolean isDayTerm(@Nullable UUID claimId) {
        return current != null && current.ready && claimId != null && current.claimId.equals(claimId);
    }

    /** True if the position lies in the claim of the daily term now (the noble election of its villages). */
    public static boolean isDayTermAt(BlockPos pos) {
        return current != null && current.ready && current.chunks.contains(new ChunkPos(pos));
    }

    public static void tick(MinecraftServer server) {
        ServerLevel level = server.overworld();
        GovernorManager manager = GovernorManager.get();
        if (level == null || manager == null) return;
        if (!RecruitsServerConfig.GovernorDayLoading.get()) {
            if (current != null) releaseAll(level);
            return;
        }

        long dayTime = level.getDayTime();
        long day = dayTime / DAY_TICKS;
        long time = dayTime % DAY_TICKS;
        if (plannedDay != day) plan(manager, day);

        if (current != null) {
            if (!current.ready) {
                current.ready = isReady(level, current);
                if (current.ready) log("claim {} ready after {} ticks, all entities are there", current.claimId, level.getGameTime() - current.since);
            }
            if (level.getGameTime() % 20 == 0) releaseIfFinished(level, manager, day);
            return;
        }
        if (time < nextStart) return;

        // the next claim; one that can not be loaded now is skipped, the next one tries in the same tick
        long now = level.getGameTime();
        for (Map.Entry<UUID, Long> retry : new ArrayList<>(RETRY.entrySet())) {
            if (now >= retry.getValue()) {
                RETRY.remove(retry.getKey());
                QUEUE.addLast(retry.getKey());
            }
        }
        while (!QUEUE.isEmpty()) {
            if (load(level, manager, QUEUE.poll(), day)) {
                nextStart = time + spacing;
                return;
            }
        }
    }

    /** The claims of today, the one loaded longest ago first, spread over the day. */
    private static void plan(GovernorManager manager, long day) {
        plannedDay = day;
        QUEUE.clear();
        RETRY.clear();
        List<UUID> claims = new ArrayList<>();
        for (ClaimGovernorData data : manager.getAll()) {
            if (data.hasGovernor()) claims.add(data.getClaimId());
        }
        claims.sort(Comparator.comparingLong(id -> LAST_LOADED.getOrDefault(id, -1L)));
        QUEUE.addAll(claims);
        spacing = claims.isEmpty() ? DAY_TICKS : Math.max(1L, DAY_TICKS / claims.size());
        nextStart = 0L;
        log("day {}: {} claims with a Governor, one every {} ticks", day, claims.size(), spacing);
    }

    /** @return true if the claim is loaded now */
    private static boolean load(ServerLevel level, GovernorManager manager, UUID claimId, long day) {
        ClaimGovernorData data = manager.getData(claimId);
        RecruitsClaim claim = GovernorManager.getClaim(claimId);
        if (data == null || claim == null || !data.hasGovernor()) return false;
        // done already today (a player was there at the meeting)
        if (data.getLastModuleDay() == day) {
            log("claim {} ({}) skipped: done today already", claim.getName(), claimId);
            return false;
        }
        // the Governor ticks anyway (a player is near): try again later, maybe the player has left then.
        // Loaded but not ticking (chunk loading of the companions) does not count.
        Entity loaded = data.getGovernorId() != null ? level.getEntity(data.getGovernorId()) : null;
        if (loaded != null && level.isPositionEntityTicking(loaded.blockPosition())) {
            RETRY.put(claimId, level.getGameTime() + RETRY_TICKS);
            log("claim {} ({}) skipped: the Governor ticks anyway, again in {} ticks", claim.getName(), claimId, RETRY_TICKS);
            return false;
        }

        List<ChunkPos> chunks = new ArrayList<>(claim.getClaimedChunks());
        if (chunks.isEmpty()) return false;
        if (chunks.size() > RecruitsServerConfig.GovernorDayMaxChunks.get()) {
            log("claim {} ({}) skipped: {} chunks, more than GovernorDayMaxChunks", claim.getName(), claimId, chunks.size());
            GovernorManager.notifyPlayer(level, data.getGovernorOwner(), Component.translatable("chat.recruits.governor.day_load_limit",
                    data.getGovernorName(), claim.getName()));
            return false;
        }
        for (ChunkPos chunk : chunks) {
            ForgeChunkManager.forceChunk(level, Main.MOD_ID, claimId, chunk.x, chunk.z, true, true);
        }
        current = new Loaded(claimId, chunks, level.getGameTime());
        LAST_LOADED.put(claimId, day);
        log("claim {} ({}) loaded: {} chunks, time of day {}", claim.getName(), claimId, chunks.size(), level.getDayTime() % DAY_TICKS);
        return true;
    }

    private static boolean isReady(ServerLevel level, Loaded loaded) {
        if (level.getGameTime() - loaded.since < READY_TICKS) return false;
        for (ChunkPos chunk : loaded.chunks) if (!level.areEntitiesLoaded(chunk.toLong())) return false;
        return true;
    }

    /**
     * The term is over when the Governor did his daily work (daily check, taxes, no task left) and no module has
     * something left to do, or at the latest after {@link #MAX_LOADED_TICKS}.
     */
    private static void releaseIfFinished(ServerLevel level, GovernorManager manager, long day) {
        Loaded loaded = current;
        if (loaded == null) return;
        long age = level.getGameTime() - loaded.since;
        ClaimGovernorData data = manager.getData(loaded.claimId);
        RecruitsClaim claim = GovernorManager.getClaim(loaded.claimId);
        boolean gone = data == null || claim == null || !data.hasGovernor();
        if (!gone && age < MAX_LOADED_TICKS && (age < MIN_LOADED_TICKS || !isDone(level, claim, data, day))) return;
        if (gone) log("claim {} released after {} ticks: no Governor any more", loaded.claimId, age);
        else if (age >= MAX_LOADED_TICKS) log("claim {} released after {} ticks: time is up, still open: {}", loaded.claimId, age, whatIsOpen(level, claim, data, day));
        else log("claim {} released after {} ticks: done", loaded.claimId, age);
        release(level);
    }

    /** For the log: what keeps the term from being done. */
    private static String whatIsOpen(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, long day) {
        List<String> open = new ArrayList<>();
        if (current != null && !current.ready) open.add("entities not all loaded");
        if (!GovernorModules.isEmpty() && data.getLastModuleDay() != day) open.add("daily check of the modules");
        if (!(data.getTaxLevel() <= 0 || data.getLastTaxDay() == day || GovernorManager.getVillages(claim).isEmpty())) open.add("taxes");
        Entity entity = data.getGovernorId() != null ? level.getEntity(data.getGovernorId()) : null;
        if (entity instanceof GovernorEntity governor) {
            if (governor.controller.hasTask()) open.add("Governor task");
            if (governor.getPurse() > 0) open.add("purse " + governor.getPurse());
        }
        else open.add("Governor not loaded");
        GovernorEntity governor = entity instanceof GovernorEntity found ? found : null;
        GovernorModules.forEach("isBusy", module -> {
            if (module.isBusy(GovernorManager.moduleContext(level, claim, data, module, governor))) open.add("module " + module.id());
        });
        return open.isEmpty() ? "-" : String.join(", ", open);
    }

    private static boolean isDone(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, long day) {
        if (!GovernorModules.isEmpty() && data.getLastModuleDay() != day) return false;
        boolean taxes = data.getTaxLevel() <= 0 || data.getLastTaxDay() == day || GovernorManager.getVillages(claim).isEmpty();
        if (!taxes) return false;
        Entity entity = data.getGovernorId() != null ? level.getEntity(data.getGovernorId()) : null;
        GovernorEntity governor = entity instanceof GovernorEntity found ? found : null;
        // walking somewhere (taxes, hiring) or still carrying money to the treasury
        if (governor != null && (governor.controller.hasTask() || governor.getPurse() > 0)) return false;
        final boolean[] busy = {false};
        GovernorModules.forEach("isBusy", module -> {
            if (module.isBusy(GovernorManager.moduleContext(level, claim, data, module, governor))) busy[0] = true;
        });
        return !busy[0];
    }

    private static void release(ServerLevel level) {
        Loaded loaded = current;
        current = null;
        if (loaded == null) return;
        for (ChunkPos chunk : loaded.chunks) {
            ForgeChunkManager.forceChunk(level, Main.MOD_ID, loaded.claimId, chunk.x, chunk.z, false, true);
        }
    }

    public static void releaseAll(ServerLevel level) {
        release(level);
    }

    /** Server start: tickets of claims that were still loaded when the server stopped (crash) are removed. */
    public static void clearStaleTickets(ServerLevel level, GovernorManager manager) {
        current = null;
        QUEUE.clear();
        RETRY.clear();
        plannedDay = -1;
        for (ClaimGovernorData data : manager.getAll()) {
            RecruitsClaim claim = GovernorManager.getClaim(data.getClaimId());
            if (claim == null) continue;
            for (ChunkPos chunk : claim.getClaimedChunks()) {
                ForgeChunkManager.forceChunk(level, Main.MOD_ID, data.getClaimId(), chunk.x, chunk.z, false, true);
            }
        }
    }
}
