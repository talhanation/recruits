package com.talhanation.recruits.world;

import com.mojang.authlib.GameProfile;
import com.talhanation.recruits.FactionEvents;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.governor.GovernorDayLoader;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.VillagerNobleEntity;
import com.talhanation.recruits.governor.GovernorManager;
import com.talhanation.recruits.governor.ClaimGovernorData;
import com.talhanation.recruits.governor.GovernorGarrison;
import com.talhanation.recruits.api.governor.GovernorAccess;
import com.talhanation.recruits.api.governor.GovernorContext;
import com.talhanation.recruits.api.governor.GovernorModules;
import com.talhanation.recruits.api.governor.IGovernorModule;
import com.talhanation.recruits.events.DiplomacyEvent;
import com.talhanation.recruits.init.ModEntityTypes;
import com.talhanation.recruits.network.MessageToClientNobleInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.GameProfileCache;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.Container;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Team;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Dörfer, Noble-Wahl, Ruf und Tagesaufträge (siehe claude/noble-villager-konzept.md).
 */
public class RecruitsVillageManager {

    public static final long DAY_TICKS = 24000L;
    /** Mitte der Vanilla-Versammlung (MEET 9000–11000). Fenster bis zur Dämmerung. */
    public static final long MEETING_TIME = 10000L;
    public static final long MEETING_END = 12000L;
    public static final int TICK_INTERVAL = 100;
    public static final int VILLAGER_CHECK_INTERVAL = 200;
    public static final long NOBLE_DEATH_COOLDOWN_DAYS = 2;
    public static final long DISSOLVE_EMPTY_TICKS = 5 * DAY_TICKS;

    public static final int REP_HIT = -3;
    public static final int REP_KILL_VILLAGER = -15;
    public static final int REP_KILL_NOBLE = -40;
    /** Hiring from a noble needs more than 2 jobless villagers of the village, so the village never runs empty. */
    /** Without reputation (see {@link NobleReputation#getMinJobless} for a player). */
    public static final int MIN_JOBLESS_FOR_HIRE = NobleReputation.DEFAULT_MIN_JOBLESS;
    /** Election: points per unit the Governor wants, by the trader level that offers it (level 1, 2, 3+). */
    private static final int[] WISH_POINTS = {0, 3, 2, 1};
    /** Election: weight of one point, a trader type nobody wished for has weight 1. */
    private static final int WISH_WEIGHT = 3;
    private static final String HIT_THROTTLE_KEY = "RecruitsNobleRepHit";
    private static final int HIT_THROTTLE_TICKS = 20;

    private final Map<UUID, RecruitsVillage> villages = new LinkedHashMap<>();
    /** Aktive Missionen je Spieler (mehrere, höchstens {@link NobleQuestRegistry#MAX_ACTIVE}). */
    private final Map<UUID, List<NobleQuestProgress>> activeQuests = new HashMap<>();
    /** Kriegserklärungen: "fraktionA|fraktionB" → Tag (in beide Richtungen eingetragen). */
    private final Map<String, Long> warDays = new HashMap<>();
    private final RandomSource random = RandomSource.create();

    /* ===================== Laden / Speichern ===================== */

    public void load(ServerLevel overworld) {
        RecruitsVillageSaveData data = RecruitsVillageSaveData.get(overworld);
        villages.clear();
        activeQuests.clear();
        warDays.clear();
        for (RecruitsVillage village : data.getVillages()) {
            villages.put(village.getId(), village);
        }
        data.getActiveQuests().forEach((player, list) -> activeQuests.put(player, new ArrayList<>(list)));
        warDays.putAll(data.getWarDays());
    }

    public void save(ServerLevel overworld) {
        RecruitsVillageSaveData data = RecruitsVillageSaveData.get(overworld);
        data.setVillages(new ArrayList<>(villages.values()));
        Map<UUID, List<NobleQuestProgress>> quests = new HashMap<>();
        activeQuests.forEach((player, list) -> quests.put(player, new ArrayList<>(list)));
        data.setActiveQuests(quests);
        data.setWarDays(new HashMap<>(warDays));
        data.setDirty();
    }

    /* ===================== Config ===================== */

    public static boolean isReputationEnabled() {
        return RecruitsServerConfig.NobleReputationEnabled.get();
    }

    public static boolean isQuestsEnabled() {
        return RecruitsServerConfig.NobleQuestsEnabled.get();
    }

    public static long getDay(Level level) {
        return level.getDayTime() / DAY_TICKS;
    }

    /* ===================== Suche ===================== */

    public Collection<RecruitsVillage> getVillages() {
        return Collections.unmodifiableCollection(villages.values());
    }

    @Nullable
    public RecruitsVillage getVillage(@Nullable UUID id) {
        return id == null ? null : villages.get(id);
    }

    /** Das nächste Dorf, dessen Mitte höchstens 48 Blöcke von {@code pos} entfernt ist. */
    @Nullable
    public RecruitsVillage findVillage(ResourceKey<Level> dimension, BlockPos pos) {
        RecruitsVillage best = null;
        double bestDist = Double.MAX_VALUE;
        for (RecruitsVillage village : villages.values()) {
            if (!village.isInRange(dimension, pos)) continue;
            // a village that is a claim wins inside its claim over one whose radius only reaches in
            double dist = village.getClaim() != null ? -1D : village.distanceSqr(pos);
            if (dist < bestDist) {
                bestDist = dist;
                best = village;
            }
        }
        return best;
    }

    /**
     * Ein Villager gehört zu dem Dorf, in dessen Radius sein Bett steht. Steht es außerhalb jedes Radius, gehört er
     * zu dem Dorf seiner Glocke: in großen Dörfern stehen viele Häuser weiter als 48 Blöcke von der Glocke.
     */
    @Nullable
    public RecruitsVillage getVillageOfVillager(Villager villager) {
        Optional<GlobalPos> home = villager.getBrain().getMemory(MemoryModuleType.HOME);
        if (home.isEmpty()) return null;
        GlobalPos pos = home.get();
        if (!pos.dimension().equals(villager.level().dimension())) return null;
        RecruitsVillage village = findVillage(pos.dimension(), pos.pos());
        return village != null ? village : getVillageOfBell(villager);
    }

    /** Das Dorf, zu dem die Glocke (Treffpunkt) des Villagers gehört, oder null. */
    @Nullable
    private RecruitsVillage getVillageOfBell(Villager villager) {
        Optional<GlobalPos> meeting = villager.getBrain().getMemory(MemoryModuleType.MEETING_POINT);
        if (meeting.isEmpty() || !meeting.get().dimension().equals(villager.level().dimension())) return null;
        return findVillage(meeting.get().dimension(), meeting.get().pos());
    }

    @Nullable
    public RecruitsVillage getVillageOfNoble(VillagerNobleEntity noble) {
        return getVillage(noble.getVillageId());
    }

    /* ===================== Claims (Governor) ===================== */

    /** Villages whose centre (the bell) lies in the claim. Claims only exist in the overworld. */
    public List<RecruitsVillage> getVillagesInClaim(@Nullable RecruitsClaim claim) {
        List<RecruitsVillage> list = new ArrayList<>();
        if (claim == null) return list;
        for (RecruitsVillage village : villages.values()) {
            if (!village.getDimension().equals(Level.OVERWORLD)) continue;
            if (claim.containsChunk(new ChunkPos(village.getCenter()))) list.add(village);
        }
        return list;
    }

    /** Inhabitants of all villages in the claim, counted exactly like the nobles count them. */
    public int getInhabitants(@Nullable RecruitsClaim claim, long day) {
        int count = 0;
        for (RecruitsVillage village : getVillagesInClaim(claim)) count += village.getInhabitants(day);
        return count;
    }

    /** Loaded nobles of the village. */
    public List<VillagerNobleEntity> getLoadedNobles(ServerLevel level, RecruitsVillage village) {
        List<VillagerNobleEntity> list = new ArrayList<>();
        if (!village.getDimension().equals(level.dimension())) return list;
        for (UUID uuid : village.nobles.keySet()) {
            if (level.getEntity(uuid) instanceof VillagerNobleEntity noble && noble.isAlive()) list.add(noble);
        }
        return list;
    }

    /**
     * Jobless adult villagers that belong to the village (their bed is in it) and are loaded right now.
     * These are the villagers a noble can turn into recruits.
     */
    public List<Villager> findJoblessResidents(ServerLevel level, RecruitsVillage village) {
        if (!village.getDimension().equals(level.dimension())) return new ArrayList<>();
        return level.getEntitiesOfClass(Villager.class,
                village.getArea().inflate(16),
                villager -> villager.isAlive() && !villager.isBaby() && !villager.isPassenger()
                        && villager.getVillagerData().getProfession().equals(VillagerProfession.NONE)
                        && getVillageOfVillager(villager) == village);
    }

    /** Jobless villagers a noble can hire from: the residents of his village, without village the ones around him. */
    public List<Villager> findHireableVillagers(ServerLevel level, VillagerNobleEntity noble) {
        RecruitsVillage village = getVillageOfNoble(noble);
        if (village != null) return findJoblessResidents(level, village);
        return level.getEntitiesOfClass(Villager.class, noble.getBoundingBox().inflate(32D),
                villager -> villager.isAlive() && !villager.isBaby() && !villager.isPassenger()
                        && villager.getVillagerData().getProfession().equals(VillagerProfession.NONE));
    }

    /** The villager that becomes the recruit: the nearest hireable one, if the village has enough of them. */
    @Nullable
    public Villager pickVillagerForHire(ServerLevel level, VillagerNobleEntity noble) {
        return pickVillagerForHire(level, noble, null);
    }

    /**
     * Like {@link #pickVillagerForHire(ServerLevel, VillagerNobleEntity)}, for this player: the better his reputation
     * in the village, the fewer jobless villagers it needs (see {@link NobleReputation#getMinJobless}).
     */
    @Nullable
    public Villager pickVillagerForHire(ServerLevel level, VillagerNobleEntity noble, @Nullable UUID player) {
        List<Villager> list = findHireableVillagers(level, noble);
        if (list.size() < getMinJobless(level.getServer(), player, noble)) return null;
        list.sort(Comparator.comparingDouble(villager -> villager.distanceToSqr(noble)));
        return list.get(0);
    }

    /* ===================== Einwohner ===================== */

    /** Alle 200 Ticks pro Villager (Konzept 1, „Erfassen“). */
    public void updateVillager(ServerLevel level, Villager villager) {
        Optional<GlobalPos> home = villager.getBrain().getMemory(MemoryModuleType.HOME);
        if (home.isEmpty()) return; // 1. kein Bett → kein Dorf

        GlobalPos bed = home.get();
        if (!bed.dimension().equals(level.dimension())) return;

        long day = getDay(level);
        RecruitsVillage village = findVillage(level.dimension(), bed.pos());

        if (village == null) {
            Optional<GlobalPos> meeting = villager.getBrain().getMemory(MemoryModuleType.MEETING_POINT);
            if (meeting.isEmpty() || !meeting.get().dimension().equals(level.dimension())) return;

            BlockPos bell = meeting.get().pos();
            // 3. Bett außerhalb jedes Radius, aber seine Glocke gehört zu einem Dorf → Einwohner dieses Dorfs
            // (vorher fielen diese Villager ganz heraus, große Dörfer erreichten die Einwohnerzahl nie)
            village = findVillage(level.dimension(), bell);
            if (village == null) {
                // 4. Glocke, die zu keinem Dorf gehört → neues Dorf mit dieser Glocke als Mitte
                village = new RecruitsVillage(UUID.randomUUID(), level.dimension(), bell);
                village.lastResidentSeenTime = level.getGameTime();
                villages.put(village.getId(), village);
            }
        }

        // 2. Bett im Radius → Einwohner
        village.residents.put(villager.getUUID(), day);
        village.lastResidentSeenTime = level.getGameTime();
    }

    /**
     * A new village around a bell, e.g. the one a Governor had built for settlers. Null if the bell lies in a
     * village already. The villagers whose bed is in its radius become its inhabitants as usual.
     */
    @Nullable
    public RecruitsVillage foundVillage(ServerLevel level, BlockPos bell) {
        if (findVillage(level.dimension(), bell) != null) return null;
        RecruitsVillage village = new RecruitsVillage(UUID.randomUUID(), level.dimension(), bell);
        village.lastResidentSeenTime = level.getGameTime();
        villages.put(village.getId(), village);
        return village;
    }

    /* ===================== Nobles ===================== */

    /**
     * Stellt sicher, dass der Noble in seinem Dorf eingetragen ist. Bestehende Nobles ohne Dorf
     * tragen sich in das Dorf ein, in dessen Radius sie stehen.
     */
    @Nullable
    public RecruitsVillage ensureNoble(ServerLevel level, VillagerNobleEntity noble) {
        RecruitsVillage village = getVillage(noble.getVillageId());

        if (village != null && !village.nobles.containsKey(noble.getUUID())) {
            int slot = noble.getVillageSlot() >= 0 && isSlotFree(village, noble.getVillageSlot())
                    ? noble.getVillageSlot() : village.getNextFreeSlot();
            village.addNoble(noble.getUUID(), slot, noble.getTraderType());
            noble.setVillage(village.getId(), slot);
        }

        if (village == null) {
            village = findVillage(level.dimension(), noble.blockPosition());
            if (village == null) {
                if (noble.getVillageId() != null) noble.setVillage(null, -1);
                return null;
            }
            RecruitsVillage.NobleEntry existing = village.nobles.get(noble.getUUID());
            int slot = existing != null ? existing.slot : village.getNextFreeSlot();
            village.addNoble(noble.getUUID(), slot, noble.getTraderType());
            noble.setVillage(village.getId(), slot);
        }

        RecruitsVillage.NobleEntry entry = village.nobles.get(noble.getUUID());
        if (entry != null) entry.traderType = noble.getTraderType();
        village.lastResidentSeenTime = level.getGameTime();
        return village;
    }

    private boolean isSlotFree(RecruitsVillage village, int slot) {
        for (RecruitsVillage.NobleEntry entry : village.nobles.values()) {
            if (entry.slot == slot) return false;
        }
        return true;
    }

    /** Noble endgültig entfernt (getötet oder discard): austragen, Bett freigeben, ggf. Cooldown. */
    public void onNobleRemoved(ServerLevel level, VillagerNobleEntity noble, boolean killed) {
        RecruitsVillage village = getVillage(noble.getVillageId());
        if (village != null) {
            village.nobles.remove(noble.getUUID());
            if (killed) village.lastNobleDeathDay = getDay(level);
        }
        releaseBed(level, noble.getHomeBed());
    }

    public static void releaseBed(ServerLevel level, @Nullable BlockPos bed) {
        if (bed == null) return;
        PoiManager poiManager = level.getPoiManager();
        if (!poiManager.existsAtPosition(PoiTypes.HOME, bed)) return;
        try {
            poiManager.release(bed);
        } catch (IllegalStateException e) {
            Main.LOGGER.debug("Could not release noble bed at {}", bed);
        }
    }

    /* ===================== Tick / Versammlung ===================== */

    /**
     * Several bells in one claim made several villages: now the claim is the village, the younger ones go into the
     * oldest (inhabitants, nobles, reputation). Nobles of a merged village find the new one when they next look.
     */
    private void mergeVillagesInClaims(ServerLevel level) {
        Map<UUID, RecruitsVillage> byClaim = new HashMap<>();
        Iterator<RecruitsVillage> iterator = villages.values().iterator();
        while (iterator.hasNext()) {
            RecruitsVillage village = iterator.next();
            if (!village.getDimension().equals(level.dimension())) continue;
            RecruitsClaim claim = village.getClaim();
            if (claim == null) continue;
            RecruitsVillage first = byClaim.putIfAbsent(claim.getUUID(), village);
            if (first == null) continue;
            village.residents.forEach((uuid, seen) -> first.residents.merge(uuid, seen, Math::max));
            for (Map.Entry<UUID, RecruitsVillage.NobleEntry> entry : village.nobles.entrySet()) {
                if (first.nobles.containsKey(entry.getKey())) continue;
                first.addNoble(entry.getKey(), first.getNextFreeSlot(), entry.getValue().traderType);
            }
            village.playerReputation.forEach((uuid, rep) -> first.playerReputation.merge(uuid, rep, Math::min));
            village.factionReputation.forEach((faction, rep) -> first.factionReputation.merge(faction, rep, Math::min));
            first.lastNobleDeathDay = Math.max(first.lastNobleDeathDay, village.lastNobleDeathDay);
            first.lastResidentSeenTime = Math.max(first.lastResidentSeenTime, village.lastResidentSeenTime);
            iterator.remove();
        }
    }

    /** Alle 100 Ticks pro Dimension. */
    public void tick(ServerLevel level) {
        this.mergeVillagesInClaims(level);
        long gameTime = level.getGameTime();
        long day = getDay(level);
        long time = level.getDayTime() % DAY_TICKS;

        Iterator<RecruitsVillage> iterator = villages.values().iterator();
        while (iterator.hasNext()) {
            RecruitsVillage village = iterator.next();
            if (!village.getDimension().equals(level.dimension())) continue;
            if (!level.isPositionEntityTicking(village.getCenter())) continue;

            // Auflösen: 5 Tage (geladene Zeit) kein Einwohner gesehen
            if (gameTime - village.lastResidentSeenTime > VILLAGER_CHECK_INTERVAL * 2L) {
                village.emptyLoadedTicks += TICK_INTERVAL;
                if (village.emptyLoadedTicks >= DISSOLVE_EMPTY_TICKS) {
                    iterator.remove();
                    continue;
                }
            } else {
                village.emptyLoadedTicks = 0;
            }

             // the meeting, or the daily term of the Governor of an unloaded claim (any time of day)
             boolean meeting = (time >= MEETING_TIME && time < MEETING_END) || GovernorDayLoader.isDayTermAt(village.getCenter());
             if (meeting && village.lastElectionDay != day) {
                village.lastElectionDay = day;
                holdMeeting(level, village, day);
            }

            // a raid on the village: its nobles ask for help
            if (isQuestsEnabled()) updateRaidOffers(level, village, day);
        }

        // missions that run on their own: guarding the night, the raid
        if (isQuestsEnabled()) updateRunningQuests(level, time);

        if (level.dimension().equals(Level.OVERWORLD)) {
            expireQuests(level.getServer(), gameTime);
        }
    }

    /** Einmal pro Tag: Einwohner aufräumen, Aufträge beschließen, ggf. Noble wählen. */
    private void holdMeeting(ServerLevel level, RecruitsVillage village, long day) {
        village.removeStaleResidents(day);

        // every noble his missions for the day (the urgent ones of the days before stay)
        if (isQuestsEnabled() && !village.nobles.isEmpty()) {
            Needs needs = computeNeeds(level, village);
            for (Map.Entry<UUID, RecruitsVillage.NobleEntry> entry : village.nobles.entrySet()) {
                refreshOffers(level, village, entry.getKey(), entry.getValue(), day, needs);
            }
        }

        if (!RecruitsServerConfig.NobleVillagerSpawn.get()) return;

        int inhabitants = village.getInhabitants(day);
        int desired = RecruitsVillage.getDesiredNobles(inhabitants,
                RecruitsServerConfig.NobleMinInhabitants.get(),
                RecruitsServerConfig.NobleInhabitantsPerAdditional.get(),
                RecruitsServerConfig.NobleMaxPerVillage.get());

        if (village.nobles.size() >= desired) return;
        if (day - village.lastNobleDeathDay < NOBLE_DEATH_COOLDOWN_DAYS) return;

        List<Villager> candidates = level.getEntitiesOfClass(Villager.class,
                village.getArea(),
                villager -> isCandidate(village, villager));
        if (candidates.isEmpty()) return;

        // the population decides, not the jobs: an unemployed villager first, then a nitwit, else whoever
        // has traded least (a novice without experience loses the least)
        int best = Integer.MAX_VALUE;
        List<Villager> first = new ArrayList<>();
        for (Villager candidate : candidates) {
            int rank = electionRank(candidate);
            if (rank < best) {
                best = rank;
                first.clear();
            }
            if (rank == best) first.add(candidate);
        }
        Villager chosen = first.get(random.nextInt(first.size()));
        convertToNoble(level, village, chosen);
    }

    /** Lower is elected first: unemployed, nitwit, then by trade level and experience. */
    private static int electionRank(Villager villager) {
        VillagerProfession profession = villager.getVillagerData().getProfession();
        if (profession.equals(VillagerProfession.NONE)) return 0;
        if (profession.equals(VillagerProfession.NITWIT)) return 1;
        return 2 + villager.getVillagerData().getLevel() * 1000 + Math.min(999, villager.getVillagerXp());
    }

    /**
     * Debug: why a village elects (or not), see {@code /recruits admin debugManager listVillages}.
     * Einwohner, gewollte Nobles, Kandidaten (nur wenn geladen), letzte Versammlung, Cooldown.
     */
    public List<String> describe(ServerLevel level) {
        List<String> lines = new ArrayList<>();
        long day = getDay(level);
        long time = level.getDayTime() % DAY_TICKS;
        lines.add("Day " + day + ", time " + time + " (meeting " + MEETING_TIME + "-" + MEETING_END + "), villages: " + villages.size());
        for (RecruitsVillage village : villages.values()) {
            if (!village.getDimension().equals(level.dimension())) continue;
            BlockPos c = village.getCenter();
            int inhabitants = village.getInhabitants(day);
            int desired = RecruitsVillage.getDesiredNobles(inhabitants,
                    RecruitsServerConfig.NobleMinInhabitants.get(),
                    RecruitsServerConfig.NobleInhabitantsPerAdditional.get(),
                    RecruitsServerConfig.NobleMaxPerVillage.get());
            boolean loaded = level.isPositionEntityTicking(c);
            String candidates = loaded ? String.valueOf(level.getEntitiesOfClass(Villager.class,
                    village.getArea(), villager -> isCandidate(village, villager)).size()) : "?";
            boolean cooldown = day - village.lastNobleDeathDay < NOBLE_DEATH_COOLDOWN_DAYS;
            lines.add(String.format(java.util.Locale.ROOT,
                    "- %d %d %d: inhabitants %d, nobles %d/%d, candidates %s, last meeting day %d%s%s",
                    c.getX(), c.getY(), c.getZ(), inhabitants, village.nobles.size(), desired, candidates,
                    village.lastElectionDay, loaded ? "" : ", not loaded", cooldown ? ", cooldown (noble died)" : ""));
        }
        return lines;
    }

    /** Einwohner, erwachsen, Beruf NONE, wach. */
    private boolean isCandidate(RecruitsVillage village, Villager villager) {
        if (!villager.isAlive() || villager.isBaby() || villager.isSleeping()) return false;
        if (villager.isPassenger() || villager.isLeashed()) return false;
        // any profession: who is preferred, see electionRank
        if (!village.residents.containsKey(villager.getUUID())) return false;
        RecruitsVillage bedVillage = getVillageOfVillager(villager);
        return bedVillage == village;
    }

    @Nullable
    public VillagerNobleEntity convertToNoble(ServerLevel level, RecruitsVillage village, Villager villager) {
        VillagerNobleEntity noble = ModEntityTypes.VILLAGER_NOBLE.get().create(level);
        if (noble == null) return null;

        if (villager.isSleeping()) villager.stopSleeping();

        noble.copyPosition(villager);
        noble.initSpawn();
        AbstractRecruitEntity.applyVariantFromVillager(noble, villager);
        noble.setTraderType(pickTraderType(level, village));

        for (ItemStack stack : villager.getInventory().items) {
            if (!stack.isEmpty()) noble.getInventory().addItem(stack.copy());
        }

        if (villager.hasCustomName()) noble.setCustomName(villager.getCustomName());

        // Bett NICHT freigeben – es gehört jetzt dem Noble.
        villager.getBrain().getMemory(MemoryModuleType.HOME)
                .filter(home -> home.dimension().equals(level.dimension()))
                .ifPresent(home -> noble.setHomeBed(home.pos()));

        int slot = village.getNextFreeSlot();
        noble.setVillage(village.getId(), slot);
        noble.goToAnchor(village.getAnchor(slot));

        Team team = villager.getTeam();
        if (team != null) {
            PlayerTeam playerTeam = level.getScoreboard().getPlayerTeam(team.getName());
            if (playerTeam != null) level.getScoreboard().addPlayerToTeam(noble.getStringUUID(), playerTeam);
        }

        ForgeEventFactory.onLivingConvert(villager, noble);
        level.addFreshEntity(noble);

        if (RecruitsServerConfig.RecruitTablesPOIReleasing.get()) villager.releasePoi(MemoryModuleType.JOB_SITE);
        villager.releasePoi(MemoryModuleType.POTENTIAL_JOB_SITE);
        villager.releasePoi(MemoryModuleType.MEETING_POINT);
        village.residents.remove(villager.getUUID());
        villager.discard();

        village.addNoble(noble.getUUID(), slot, noble.getTraderType());
        village.lastResidentSeenTime = level.getGameTime();

        playElectionCeremony(level, village, noble);
        return noble;
    }

    /**
     * Trader type of a new noble: one the village does not have yet. In a claim with a Governor, the types that offer
     * the units he can not hire are more likely (he canvasses for them at the election), the lower the trader level of
     * the unit the more, since a new noble starts on level 1. It stays a draw.
     */
    private String pickTraderType(ServerLevel level, RecruitsVillage village) {
        List<String> all = RecruitsHireTradesRegistry.getAllTraderTypes();
        if (all.isEmpty()) return "";
        Set<String> used = village.getUsedTraderTypes();
        List<String> unused = new ArrayList<>(all);
        unused.removeAll(used);
        List<String> pool = unused.isEmpty() ? all : unused;

        Set<String> wanted = GovernorManager.getWantedUnits(GovernorManager.getClaimAt(level, village.getCenter()));
        if (wanted.isEmpty()) return pool.get(random.nextInt(pool.size()));

        int[] weights = new int[pool.size()];
        int total = 0;
        for (int i = 0; i < pool.size(); i++) {
            int points = 0;
            for (String unit : wanted) {
                int tradeLevel = RecruitsHireTradesRegistry.getOfferLevel(pool.get(i), ResourceLocation.tryParse(unit));
                if (tradeLevel > 0) points += WISH_POINTS[Math.min(tradeLevel, WISH_POINTS.length - 1)];
            }
            weights[i] = 1 + WISH_WEIGHT * points;
            total += weights[i];
        }
        int roll = random.nextInt(total);
        for (int i = 0; i < pool.size(); i++) {
            roll -= weights[i];
            if (roll < 0) return pool.get(i);
        }
        return pool.get(pool.size() - 1);
    }

    private void playElectionCeremony(ServerLevel level, RecruitsVillage village, VillagerNobleEntity noble) {
        BlockPos center = village.getCenter();
        level.playSound(null, center, SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 2.0F, 1.0F);
        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, noble.getX(), noble.getY() + 1.0D, noble.getZ(), 20, 0.5D, 1.0D, 0.5D, 0.1D);
        level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, noble.getX(), noble.getY() + 1.0D, noble.getZ(), 30, 0.5D, 1.0D, 0.5D, 0.2D);

        Component message = Component.translatable("chat.recruits.noble.elected");
        for (ServerPlayer player : level.players()) {
            if (village.isInRange(level.dimension(), player.blockPosition())) {
                player.sendSystemMessage(message);
            }
        }
    }

    /* ===================== Ruf ===================== */

    public record Actor(UUID player, @Nullable String faction) {
    }

    /** Spieler direkt, oder der Owner eines Recruits. */
    @Nullable
    public Actor resolveActor(@Nullable Entity entity) {
        if (entity instanceof ServerPlayer player) {
            return new Actor(player.getUUID(), getFactionId(player));
        }
        if (entity instanceof AbstractRecruitEntity recruit && recruit.isOwned() && recruit.getOwnerUUID() != null) {
            Player owner = recruit.getOwner();
            String faction = owner instanceof ServerPlayer serverOwner ? getFactionId(serverOwner) : getFactionId(recruit.getTeam());
            return new Actor(recruit.getOwnerUUID(), faction);
        }
        return null;
    }

    @Nullable
    public static String getFactionId(@Nullable Player player) {
        return player == null ? null : getFactionId(player.getTeam());
    }

    @Nullable
    public static String getFactionId(@Nullable Team team) {
        if (team == null || FactionEvents.recruitsFactionManager == null) return null;
        return FactionEvents.recruitsFactionManager.getFactionByStringID(team.getName()) != null ? team.getName() : null;
    }

    /** Fraktion eines (evtl. offline) Spielers über die Mitgliederlisten. */
    @Nullable
    public static String getFactionOf(MinecraftServer server, UUID player) {
        ServerPlayer online = server.getPlayerList().getPlayer(player);
        if (online != null) return getFactionId(online);
        if (FactionEvents.recruitsFactionManager == null) return null;
        for (RecruitsFaction faction : FactionEvents.recruitsFactionManager.getFactions()) {
            if (player.equals(faction.getTeamLeaderUUID())) return faction.getStringID();
            for (RecruitsPlayerInfo member : faction.members) {
                if (member != null && player.equals(member.getUUID())) return faction.getStringID();
            }
        }
        return null;
    }

    public static boolean isLeader(UUID player, @Nullable String factionId) {
        if (factionId == null || FactionEvents.recruitsFactionManager == null) return false;
        RecruitsFaction faction = FactionEvents.recruitsFactionManager.getFactionByStringID(factionId);
        return faction != null && player.equals(faction.getTeamLeaderUUID());
    }

    /** Spieler-Ruf um Δ, Fraktions-Ruf um Δ / 2. */
    public void addReputation(RecruitsVillage village, Actor actor, int delta) {
        if (!isReputationEnabled() || village == null || actor == null) return;
        village.addPlayerReputation(actor.player(), delta);
        village.addFactionReputation(actor.faction(), NobleReputation.getFactionDelta(delta));
    }

    public int getEffectiveReputation(RecruitsVillage village, UUID player, @Nullable String faction) {
        int playerRep = village.getPlayerReputation(player);
        if (faction == null) return NobleReputation.getEffective(playerRep, 0, false, false);
        return NobleReputation.getEffective(playerRep, village.getFactionReputation(faction), true, isLeader(player, faction));
    }

    public int getEffectiveReputation(RecruitsVillage village, ServerPlayer player) {
        return getEffectiveReputation(village, player.getUUID(), getFactionId(player));
    }

    /** Ruf ist für diesen Noble aktiv (Config an und Noble hat ein Dorf). */
    @Nullable
    private RecruitsVillage getReputationVillage(VillagerNobleEntity noble) {
        if (!isReputationEnabled()) return null;
        return getVillageOfNoble(noble);
    }

    /**
     * Effektiver Ruf eines (vielleicht offline) Spielers im Dorf des Nobles; 0 ohne Ruf-System, ohne Dorf oder
     * ohne Spieler.
     */
    public int getReputationAt(MinecraftServer server, @Nullable UUID player, VillagerNobleEntity noble) {
        if (player == null) return 0;
        RecruitsVillage village = getReputationVillage(noble);
        return village == null ? 0 : getEffectiveReputation(village, player, getFactionOf(server, player));
    }

    /** Arbeitslose, die das Dorf des Nobles für ein Anheuern dieses Spielers braucht. */
    public int getMinJobless(MinecraftServer server, @Nullable UUID player, VillagerNobleEntity noble) {
        if (player == null || getReputationVillage(noble) == null) return NobleReputation.DEFAULT_MIN_JOBLESS;
        return NobleReputation.getMinJobless(getReputationAt(server, player, noble));
    }

    /** Embargo der Fraktion des Nobles gegen den Spieler (wie beim Rechtsklick in VillagerEvents). */
    public static boolean hasEmbargo(ServerPlayer player, VillagerNobleEntity noble) {
        String teamId = noble.getEmbargoTeamID();
        if (teamId == null || teamId.isEmpty() || FactionEvents.recruitsDiplomacyManager == null) return false;
        return FactionEvents.recruitsDiplomacyManager.hasEmbargo(player.getUUID(), teamId);
    }

    public boolean isHostile(ServerPlayer player, VillagerNobleEntity noble) {
        RecruitsVillage village = getReputationVillage(noble);
        return village != null && NobleReputation.getTier(getEffectiveReputation(village, player)) == NobleReputation.Tier.HOSTILE;
    }

    /**
     * Price for a (maybe offline) player, e.g. when his Governor hires. −1 if he may not buy this trade.
     * Same rules as {@link #getHirePrice(ServerPlayer, VillagerNobleEntity, RecruitsHireTrade)}.
     */
    public int getHirePrice(MinecraftServer server, UUID player, VillagerNobleEntity noble, RecruitsHireTrade trade) {
        String teamId = noble.getEmbargoTeamID();
        if (teamId != null && !teamId.isEmpty() && FactionEvents.recruitsDiplomacyManager != null
                && FactionEvents.recruitsDiplomacyManager.hasEmbargo(player, teamId)) return -1;
        RecruitsVillage village = getReputationVillage(noble);
        if (village == null) return trade.cost;

        int reputation = getEffectiveReputation(village, player, getFactionOf(server, player));
        if (NobleReputation.getTier(reputation) == NobleReputation.Tier.HOSTILE) return -1;

        int tradeLevel = RecruitsHireTradesRegistry.getTradeLevel(noble.getTraderType(), trade.resourceLocation);
        if (!NobleReputation.isTradeLevelUnlocked(reputation, tradeLevel)) return -1;

        return NobleReputation.getPrice(trade.cost, reputation);
    }

    /** Preis auf dem Server. −1, wenn der Spieler diesen Trade nicht kaufen darf. */
    public int getHirePrice(ServerPlayer player, VillagerNobleEntity noble, RecruitsHireTrade trade) {
        if (hasEmbargo(player, noble)) return -1;
        RecruitsVillage village = getReputationVillage(noble);
        if (village == null) return trade.cost;

        int reputation = getEffectiveReputation(village, player);
        if (NobleReputation.getTier(reputation) == NobleReputation.Tier.HOSTILE) return -1;

        int tradeLevel = RecruitsHireTradesRegistry.getTradeLevel(noble.getTraderType(), trade.resourceLocation);
        if (!NobleReputation.isTradeLevelUnlocked(reputation, tradeLevel)) return -1;

        return NobleReputation.getPrice(trade.cost, reputation);
    }

    /* ===================== Ereignisse ===================== */

    @Nullable
    private RecruitsVillage getVillageOfVictim(LivingEntity victim) {
        if (victim instanceof VillagerNobleEntity noble) return getVillageOfNoble(noble);
        if (victim instanceof Villager villager) return getVillageOfVillager(villager);
        return null;
    }

    /** Dorfbewohner oder Noble geschlagen: −3, höchstens einmal pro Sekunde je Opfer. */
    public void onVictimHurt(LivingEntity victim, DamageSource source) {
        if (!isReputationEnabled()) return;
        RecruitsVillage village = getVillageOfVictim(victim);
        if (village == null) return;

        Actor actor = resolveActor(source.getEntity());
        if (actor == null) return;

        long now = victim.level().getGameTime();
        CompoundTag data = victim.getPersistentData();
        if (data.contains(HIT_THROTTLE_KEY) && now - data.getLong(HIT_THROTTLE_KEY) < HIT_THROTTLE_TICKS) return;
        data.putLong(HIT_THROTTLE_KEY, now);

        addReputation(village, actor, REP_HIT);
    }

    /**
     * Who gets the credit for a kill: the attacker, the owner of a projectile, the recruit that operates a
     * siege weapon or cannon, or - for deaths by fire, falling and the like - whoever hurt the victim last.
     */
    @Nullable
    public Entity resolveKiller(LivingEntity victim, DamageSource source) {
        Entity entity = source.getEntity();
        if (entity == null && source.getDirectEntity() instanceof Projectile projectile) entity = projectile.getOwner();
        if (entity != null && !(entity instanceof Player) && !(entity instanceof AbstractRecruitEntity)) {
            Entity operator = entity.getControllingPassenger();
            if (!(operator instanceof AbstractRecruitEntity)) {
                operator = null;
                for (Entity passenger : entity.getPassengers()) {
                    if (passenger instanceof AbstractRecruitEntity) {
                        operator = passenger;
                        break;
                    }
                }
            }
            if (operator != null) entity = operator;
        }
        if (resolveActor(entity) == null) {
            LivingEntity credit = victim.getKillCredit();
            if (credit != null && credit != victim) entity = credit;
        }
        return entity;
    }

    public void onLivingDeath(ServerLevel level, LivingEntity victim, DamageSource source) {
        Entity killer = resolveKiller(victim, source);
        Actor actor = resolveActor(killer);

        // Ruf: Dorfbewohner −15, Noble −40
        if (actor != null && isReputationEnabled()) {
            RecruitsVillage village = getVillageOfVictim(victim);
            if (village != null) {
                addReputation(village, actor, victim instanceof VillagerNobleEntity ? REP_KILL_NOBLE : REP_KILL_VILLAGER);
            }
        }

        if (actor == null || activeQuests.isEmpty()) return;

        // progress of every kill mission of the killer
        List<NobleQuestProgress> list = activeQuests.get(actor.player());
        if (list == null || list.isEmpty()) return;
        ServerPlayer holder = level.getServer().getPlayerList().getPlayer(actor.player());
        String victimFaction = getFactionId(victim.getTeam());

        for (NobleQuestProgress progress : new ArrayList<>(list)) {
            if (progress.completed || progress.isExpired(level.getGameTime())) continue;
            NobleQuest quest = progress.quest;
            boolean counts = switch (quest.type) {
                // monsters and raiders: anywhere, not only in the village
                case MONSTER_HUNT -> NobleQuestRegistry.matchesMonster(quest.target, victim.getType());
                case RAIDER_HUNT -> NobleQuestRegistry.matchesMonster(NobleQuestRegistry.RAIDERS, victim.getType());
                // troops or members of the enemy faction, anywhere
                case WAR_HUNT -> victimFaction != null && victimFaction.equals(quest.target) && !victimFaction.equals(actor.faction());
                case BOUNTY -> victim instanceof ServerPlayer target && target.getUUID().equals(quest.getTargetUUID());
                default -> false;
            };
            if (!counts) continue;

            progress.addProgress(1);

            if (quest.type == NobleQuest.Type.BOUNTY) {
                // Schuld beglichen: Ziel bekommt +15
                RecruitsVillage village = getVillage(progress.villageId);
                if (village != null && isReputationEnabled()) {
                    if (quest.isFactionBounty()) village.addFactionReputation(quest.targetFaction, NobleQuestRegistry.BOUNTY_ATONEMENT);
                    else village.addPlayerReputation(quest.getTargetUUID(), NobleQuestRegistry.BOUNTY_ATONEMENT);
                }
            }
            if (holder != null) {
                holder.sendSystemMessage(progress.completed
                        ? Component.translatable("chat.recruits.noble.quest.completed")
                        : Component.translatable("chat.recruits.noble.quest.progress", progress.progress, quest.count));
            }
        }
    }

    /* ===================== Aufträge ===================== */

    private List<NobleQuestRegistry.BountyTarget> getBountyTargets(MinecraftServer server, RecruitsVillage village) {
        List<NobleQuestRegistry.BountyTarget> targets = new ArrayList<>();
        if (!isReputationEnabled()) return targets;

        village.playerReputation.forEach((uuid, value) -> {
            if (value > NobleQuestRegistry.BOUNTY_THRESHOLD) return;
            String name = getPlayerName(server, uuid);
            if (name != null) targets.add(new NobleQuestRegistry.BountyTarget(uuid, name, null));
        });

        if (FactionEvents.recruitsFactionManager != null) {
            village.factionReputation.forEach((factionId, value) -> {
                if (value > NobleQuestRegistry.BOUNTY_THRESHOLD) return;
                RecruitsFaction faction = FactionEvents.recruitsFactionManager.getFactionByStringID(factionId);
                if (faction == null || !isRealPlayer(faction.getTeamLeaderUUID())) return;
                targets.add(new NobleQuestRegistry.BountyTarget(faction.getTeamLeaderUUID(), faction.getTeamLeaderName(), factionId));
            });
        }
        return targets;
    }

    /** Admin-/NPC-Fraktionen haben als Leader den Platzhalter UUID(0,0) „none“ – kein Kopfgeld-Ziel. */
    private static boolean isRealPlayer(@Nullable UUID uuid) {
        return uuid != null && !(uuid.getMostSignificantBits() == 0L && uuid.getLeastSignificantBits() == 0L);
    }

    @Nullable
    private static String getPlayerName(MinecraftServer server, UUID uuid) {
        ServerPlayer online = server.getPlayerList().getPlayer(uuid);
        if (online != null) return online.getScoreboardName();
        GameProfileCache cache = server.getProfileCache();
        if (cache == null) return null;
        return cache.get(uuid).map(GameProfile::getName).orElse(null);
    }

    /* ----- Krieg ----- */

    /** Kriegserklärung oder Frieden zwischen zwei Fraktionen (aus {@link DiplomacyEvent.RelationChanged}). */
    public void onRelationChanged(ServerLevel level, String factionA, String factionB, RecruitsDiplomacyManager.DiplomacyStatus status) {
        if (factionA == null || factionB == null) return;
        if (status == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY) {
            long day = getDay(level);
            warDays.put(factionA + "|" + factionB, day);
            warDays.put(factionB + "|" + factionA, day);
        }
    }

    private static boolean isAtWar(String factionA, String factionB) {
        RecruitsDiplomacyManager diplomacy = FactionEvents.recruitsDiplomacyManager;
        if (diplomacy == null) return false;
        return diplomacy.getRelation(factionA, factionB) == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY
                || diplomacy.getRelation(factionB, factionA) == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY;
    }

    /** The faction that owns the claim of the village, null without claim. */
    @Nullable
    private static String getVillageFaction(RecruitsVillage village) {
        RecruitsClaim claim = village.getClaim();
        if (claim == null) return null;
        String id = claim.getOwnerFactionStringID();
        return id == null || id.isEmpty() ? null : id;
    }

    /** Factions the village's faction went to war with (from the day after, {@link NobleQuestRegistry#WAR_DAYS} days) and still is. */
    private List<String> getRecentEnemies(RecruitsVillage village, long day) {
        List<String> enemies = new ArrayList<>();
        String own = getVillageFaction(village);
        if (own == null) return enemies;
        String prefix = own + "|";
        warDays.forEach((key, declared) -> {
            // from the day after the declaration, for WAR_DAYS days
            long since = day - declared;
            if (!key.startsWith(prefix) || since < 1 || since > NobleQuestRegistry.WAR_DAYS) return;
            String enemy = key.substring(prefix.length());
            if (isAtWar(own, enemy)) enemies.add(enemy);
        });
        return enemies;
    }

    private static String getFactionName(String factionId) {
        if (FactionEvents.recruitsFactionManager == null) return factionId;
        RecruitsFaction faction = FactionEvents.recruitsFactionManager.getFactionByStringID(factionId);
        return faction == null ? factionId : faction.getTeamDisplayName();
    }

    /* ----- Bedarf des Dorfes ----- */

    /** What the claim of the village needs (from the Governor's modules); empty without a Governor. */
    private record Needs(Map<String, Integer> amounts, Set<String> urgent) {
        static final Needs NONE = new Needs(Map.of(), Set.of());
    }

    private static Needs computeNeeds(ServerLevel level, RecruitsVillage village) {
        RecruitsClaim claim = village.getClaim();
        if (claim == null || GovernorModules.isEmpty()) return Needs.NONE;
        Map<ResourceLocation, Integer> amounts = new LinkedHashMap<>();
        Set<ResourceLocation> urgent = new HashSet<>();
        ServerLevel overworld = level.getServer().overworld();
        for (IGovernorModule module : GovernorModules.getAll()) {
            GovernorContext ctx = GovernorAccess.forClaim(overworld, claim.getUUID(), module.id());
            if (ctx == null) return Needs.NONE;
            try {
                module.collectVillageNeeds(ctx, amounts, urgent);
            } catch (Exception ignored) {
                // a module that fails gives no needs
            }
        }
        Map<String, Integer> byId = new LinkedHashMap<>();
        amounts.forEach((id, amount) -> {
            Item item = ForgeRegistries.ITEMS.getValue(id);
            if (item != null && item != Items.AIR && amount > 0) byId.merge(id.toString(), amount, Integer::sum);
        });
        Set<String> urgentIds = new HashSet<>();
        for (ResourceLocation id : urgent) urgentIds.add(id.toString());
        return new Needs(byId, urgentIds);
    }

    /* ----- Angebote ziehen ----- */

    /** The noble's offers, made for today if he has none yet (a new noble, a skipped meeting). */
    private void ensureOffers(ServerLevel level, RecruitsVillage village, UUID nobleId, RecruitsVillage.NobleEntry entry) {
        if (!isQuestsEnabled()) return;
        long day = getDay(level);
        if (entry.offersDay == day) return;
        refreshOffers(level, village, nobleId, entry, day, computeNeeds(level, village));
    }

    /**
     * The noble's offers for the day: the expired ones go (the urgent ones stay a few days), up to
     * {@link NobleQuestRegistry#OFFERS_PER_DAY} new ones come, at most {@link NobleQuestRegistry#MAX_OFFERS}.
     * No mission twice in the village.
     */
    private void refreshOffers(ServerLevel level, RecruitsVillage village, UUID nobleId, RecruitsVillage.NobleEntry entry, long day, Needs needs) {
        entry.offers.removeIf(offer -> offer.expiresDay < day || !isStillValid(level, village, offer));
        entry.offersDay = day;

        Set<String> keys = new HashSet<>();
        for (NobleQuest offer : village.getAllOffers()) keys.add(offer.getKey());

        int wanted = Math.min(NobleQuestRegistry.OFFERS_PER_DAY, NobleQuestRegistry.MAX_OFFERS - entry.offers.size());
        if (wanted <= 0) return;

        // how big the missions are: by the inhabitants of the village
        double size = NobleQuestRegistry.sizeFactor(village.getInhabitants(day));

        // what is possible here today, with its weight
        List<String> enemies = getRecentEnemies(village, day);
        List<NobleQuestRegistry.BountyTarget> bountyTargets = getBountyTargets(level.getServer(), village);
        List<RecruitsVillage> messengerTargets = getMessengerTargets(village);
        Map<NobleQuest.Type, Integer> weights = new EnumMap<>(NobleQuest.Type.class);
        for (NobleQuest.Type type : NobleQuest.Type.values()) {
            boolean possible = switch (type) {
                case MONSTER_HUNT -> NobleQuestRegistry.monstersPossible(level);
                case RAIDER_HUNT -> NobleQuestRegistry.raidersPossible(level);
                case BOUNTY -> !bountyTargets.isEmpty();
                case WAR_HUNT -> !enemies.isEmpty();
                case MESSENGER -> !messengerTargets.isEmpty();
                case RAID_DEFENSE -> false;
                default -> true;
            };
            int weight = NobleQuestRegistry.weight(type);
            if (possible && weight > 0) weights.put(type, weight);
        }

        int added = 0;
        // first what is urgent: the war, what the claim needs most
        for (String enemy : enemies) {
            if (added >= wanted) break;
            added += addOffer(entry, keys, NobleQuestRegistry.createWarHunt(enemy, getFactionName(enemy), random, size), day);
        }
        for (String id : needs.urgent()) {
            if (added >= wanted) break;
            Integer amount = needs.amounts().get(id);
            if (amount == null) continue;
            added += addOffer(entry, keys, NobleQuestRegistry.createDelivery(id, clampDelivery(amount), true), day);
        }

        for (int attempt = 0; added < wanted && attempt < 30 && !weights.isEmpty(); attempt++) {
            NobleQuest.Type type = pickWeighted(weights);
            NobleQuest quest = switch (type) {
                case DELIVERY -> createDelivery(needs, keys, size);
                case MONSTER_HUNT -> NobleQuestRegistry.createMonsterHunt(level, random, targetsOf(keys, NobleQuest.Type.MONSTER_HUNT), size);
                case RAIDER_HUNT -> NobleQuestRegistry.createRaiderHunt(level, random, size);
                case BOUNTY -> {
                    NobleQuestRegistry.BountyTarget target = bountyTargets.get(random.nextInt(bountyTargets.size()));
                    yield NobleQuestRegistry.createBounty(target.player(), target.name(), target.faction());
                }
                case WAR_HUNT -> {
                    String enemy = enemies.get(random.nextInt(enemies.size()));
                    yield NobleQuestRegistry.createWarHunt(enemy, getFactionName(enemy), random, size);
                }
                case MESSENGER -> createMessenger(level, messengerTargets, day);
                case GUARD -> NobleQuestRegistry.createGuard(random, size);
                case ANIMALS -> NobleQuestRegistry.createAnimals(random, targetsOf(keys, NobleQuest.Type.ANIMALS), size);
                case TRIBUTE -> NobleQuestRegistry.createTribute(random, size);
                case RAID_DEFENSE -> null;
            };
            if (quest == null) {
                // nothing left of this kind (all taken, none possible)
                weights.remove(type);
                continue;
            }
            added += addOffer(entry, keys, quest, day);
        }
    }

    /** Adds the offer unless the village already has it. Returns 1 if added. */
    private static int addOffer(RecruitsVillage.NobleEntry entry, Set<String> keys, @Nullable NobleQuest quest, long day) {
        if (quest == null || entry.offers.size() >= NobleQuestRegistry.MAX_OFFERS || !keys.add(quest.getKey())) return 0;
        quest.expiresDay = quest.urgent ? day + NobleQuestRegistry.URGENT_DAYS - 1 : day;
        entry.offers.add(quest);
        return 1;
    }

    private NobleQuest.Type pickWeighted(Map<NobleQuest.Type, Integer> weights) {
        int total = 0;
        for (int weight : weights.values()) total += weight;
        int roll = random.nextInt(total);
        for (Map.Entry<NobleQuest.Type, Integer> entry : weights.entrySet()) {
            roll -= entry.getValue();
            if (roll < 0) return entry.getKey();
        }
        return weights.keySet().iterator().next();
    }

    private static Set<String> targetsOf(Set<String> keys, NobleQuest.Type type) {
        Set<String> targets = new HashSet<>();
        String prefix = type.name() + "|";
        for (String key : keys) {
            if (!key.startsWith(prefix)) continue;
            String rest = key.substring(prefix.length());
            int bar = rest.indexOf('|');
            targets.add(bar < 0 ? rest : rest.substring(0, bar));
        }
        return targets;
    }

    private static int clampDelivery(int amount) {
        return Math.max(1, Math.min(64, amount));
    }

    /** A delivery: what the claim needs (with a Governor), else what brings the village forward (food). */
    @Nullable
    private NobleQuest createDelivery(Needs needs, Set<String> keys, double size) {
        Set<String> offered = targetsOf(keys, NobleQuest.Type.DELIVERY);
        List<String> open = new ArrayList<>();
        for (String id : needs.amounts().keySet()) if (!offered.contains(id)) open.add(id);
        if (!open.isEmpty()) {
            String id = open.get(random.nextInt(open.size()));
            return NobleQuestRegistry.createDelivery(id, clampDelivery(needs.amounts().get(id)), needs.urgent().contains(id));
        }
        return NobleQuestRegistry.createFoodDelivery(random, offered, size);
    }

    /** Villages with a noble in the same dimension, not too near and not too far. */
    private List<RecruitsVillage> getMessengerTargets(RecruitsVillage from) {
        List<RecruitsVillage> targets = new ArrayList<>();
        long min = (long) NobleQuestRegistry.MESSENGER_MIN_DISTANCE * NobleQuestRegistry.MESSENGER_MIN_DISTANCE;
        long max = (long) NobleQuestRegistry.MESSENGER_MAX_DISTANCE * NobleQuestRegistry.MESSENGER_MAX_DISTANCE;
        for (RecruitsVillage village : villages.values()) {
            if (village == from || village.nobles.isEmpty() || !village.getDimension().equals(from.getDimension())) continue;
            double distance = village.distanceSqr(from.getCenter());
            if (distance >= min && distance <= max) targets.add(village);
        }
        return targets;
    }

    /** A message, or goods the other village needs (half of the time), for its noble. */
    @Nullable
    private NobleQuest createMessenger(ServerLevel level, List<RecruitsVillage> targets, long day) {
        if (targets.isEmpty()) return null;
        RecruitsVillage target = targets.get(random.nextInt(targets.size()));
        UUID targetNoble = target.nobles.keySet().iterator().next();
        BlockPos center = target.getCenter();
        RecruitsClaim claim = target.getClaim();
        String name = claim != null && claim.getName() != null && !claim.getName().isEmpty()
                ? claim.getName() : center.getX() + ", " + center.getZ();

        String item = null;
        int count = 1;
        if (random.nextBoolean()) {
            Needs needs = computeNeeds(level, target);
            if (!needs.amounts().isEmpty()) {
                List<String> ids = new ArrayList<>(needs.amounts().keySet());
                item = ids.get(random.nextInt(ids.size()));
                count = clampDelivery(needs.amounts().get(item));
            } else {
                NobleQuestRegistry.Entry food = NobleQuestRegistry.DELIVERIES.get(random.nextInt(NobleQuestRegistry.DELIVERIES.size()));
                item = food.target();
                // half a delivery, by the size of the village it goes to
                count = Math.max(4, food.roll(random, NobleQuestRegistry.sizeFactor(target.getInhabitants(day)), NobleQuestRegistry.CAP_ITEMS) / 2);
            }
        }
        return NobleQuestRegistry.createMessenger(targetNoble, name, target.getId(), center.getX(), center.getZ(), item, count);
    }

    /** An offer that no longer makes sense goes: the war is over, the raid is over. */
    private boolean isStillValid(ServerLevel level, RecruitsVillage village, NobleQuest offer) {
        return switch (offer.type) {
            case WAR_HUNT -> {
                String own = getVillageFaction(village);
                yield own != null && isAtWar(own, offer.target);
            }
            case RAID_DEFENSE -> {
                Raid raid = getRaid(level, offer.target);
                yield raid != null && raid.isActive() && !raid.isOver();
            }
            default -> true;
        };
    }

    /* ----- Raid ----- */

    @Nullable
    private static Raid getRaid(ServerLevel level, String id) {
        try {
            return level.getRaids().get(Integer.parseInt(id));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** During a raid on the village each of its nobles asks for help; afterwards the offer goes. */
    private void updateRaidOffers(ServerLevel level, RecruitsVillage village, long day) {
        if (village.nobles.isEmpty()) return;
        Raid raid = level.getRaidAt(village.getCenter());
        boolean active = raid != null && raid.isActive() && !raid.isOver();
        for (RecruitsVillage.NobleEntry entry : village.nobles.values()) {
            entry.offers.removeIf(offer -> offer.type == NobleQuest.Type.RAID_DEFENSE && !isStillValid(level, village, offer));
            if (!active) continue;
            String raidId = Integer.toString(raid.getId());
            boolean has = false;
            for (NobleQuest offer : entry.offers) has |= offer.type == NobleQuest.Type.RAID_DEFENSE && offer.target.equals(raidId);
            if (has) continue;
            // full: a normal offer gives way to the raid
            if (entry.offers.size() >= NobleQuestRegistry.MAX_OFFERS) {
                for (int i = entry.offers.size() - 1; i >= 0; i--) {
                    if (!entry.offers.get(i).urgent) {
                        entry.offers.remove(i);
                        break;
                    }
                }
            }
            NobleQuest defense = NobleQuestRegistry.createRaidDefense(raid.getId());
            if (entry.offers.size() < NobleQuestRegistry.MAX_OFFERS) {
                defense.expiresDay = day + 1;
                entry.offers.add(0, defense);
            }
        }
    }

    /** Every 100 ticks: the night watch counts the recruits in the village, the raid decides the defense. */
    private void updateRunningQuests(ServerLevel level, long time) {
        if (activeQuests.isEmpty()) return;
        boolean night = time >= 13000L && time < 23000L;
        MinecraftServer server = level.getServer();
        for (Map.Entry<UUID, List<NobleQuestProgress>> entry : activeQuests.entrySet()) {
            UUID player = entry.getKey();
            Iterator<NobleQuestProgress> iterator = entry.getValue().iterator();
            while (iterator.hasNext()) {
                NobleQuestProgress progress = iterator.next();
                if (progress.completed) continue;
                NobleQuest quest = progress.quest;
                if (quest.type != NobleQuest.Type.GUARD && quest.type != NobleQuest.Type.RAID_DEFENSE) continue;
                RecruitsVillage village = getVillage(progress.villageId);
                if (village == null || !village.getDimension().equals(level.dimension())) continue;
                ServerPlayer holder = server.getPlayerList().getPlayer(player);

                if (quest.type == NobleQuest.Type.GUARD) {
                    if (!night || !level.isPositionEntityTicking(village.getCenter())) continue;
                    int need = NobleQuestRegistry.guardRecruits(quest);
                    int there = level.getEntitiesOfClass(AbstractRecruitEntity.class, village.getArea(),
                            recruit -> recruit.isAlive() && player.equals(recruit.getOwnerUUID())
                                    && village.isInRange(level.dimension(), recruit.blockPosition())).size();
                    if (there < need) continue;
                    progress.addProgress(1);
                    if (progress.completed && holder != null) holder.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.completed"));
                } else {
                    Raid raid = getRaid(level, quest.target);
                    if (raid != null && raid.isVictory()) {
                        progress.addProgress(quest.count);
                        if (holder != null) holder.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.completed"));
                    } else if (raid == null || raid.isLoss() || raid.isStopped()) {
                        iterator.remove();
                        if (holder != null) holder.sendSystemMessage(Component.translatableWithFallback("chat.recruits.noble.quest.failed",
                                "Mission failed: %s", quest.getTitle()));
                    }
                }
            }
        }
        activeQuests.values().removeIf(List::isEmpty);
    }

    /* ----- Aktive Missionen ----- */

    /** Die aktiven Missionen des Spielers (ohne abgelaufene, die räumt der Tick weg). */
    public List<NobleQuestProgress> getActiveQuests(UUID player) {
        List<NobleQuestProgress> list = activeQuests.get(player);
        return list == null ? List.of() : Collections.unmodifiableList(list);
    }

    /** @deprecated Ein Spieler kann mehrere Missionen haben, siehe {@link #getActiveQuests}. Die erste davon. */
    @Deprecated
    @Nullable
    public NobleQuestProgress getActiveQuest(UUID player) {
        List<NobleQuestProgress> list = activeQuests.get(player);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    @Nullable
    private NobleQuestProgress findProgress(UUID player, UUID questId) {
        List<NobleQuestProgress> list = activeQuests.get(player);
        if (list == null) return null;
        for (NobleQuestProgress progress : list) if (progress.quest.id.equals(questId)) return progress;
        return null;
    }

    private void removeProgress(UUID player, NobleQuestProgress progress) {
        List<NobleQuestProgress> list = activeQuests.get(player);
        if (list == null) return;
        list.remove(progress);
        if (list.isEmpty()) activeQuests.remove(player);
    }

    private int countActive(UUID player, long gameTime) {
        int count = 0;
        for (NobleQuestProgress progress : getActiveQuests(player)) if (!progress.isExpired(gameTime)) count++;
        return count;
    }

    private void expireQuests(MinecraftServer server, long gameTime) {
        Iterator<Map.Entry<UUID, List<NobleQuestProgress>>> iterator = activeQuests.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, List<NobleQuestProgress>> entry = iterator.next();
            Iterator<NobleQuestProgress> quests = entry.getValue().iterator();
            while (quests.hasNext()) {
                NobleQuestProgress progress = quests.next();
                if (!progress.isExpired(gameTime)) continue;
                quests.remove();
                ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
                if (player != null) player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.expired"));
            }
            if (entry.getValue().isEmpty()) iterator.remove();
        }
    }

    /* ----- Spieler: annehmen, abgeben, ablehnen ----- */

    public void acceptQuest(ServerPlayer player, VillagerNobleEntity noble, UUID offerId) {
        if (!isQuestsEnabled()) return;
        RecruitsVillage village = getVillageOfNoble(noble);
        if (village == null || hasEmbargo(player, noble)) return;
        RecruitsVillage.NobleEntry entry = village.nobles.get(noble.getUUID());
        if (entry == null) return;

        if (isHostile(player, noble)) {
            player.sendSystemMessage(Component.translatable("chat.recruits.noble.hostile"));
            return;
        }

        NobleQuest offer = entry.getOffer(offerId);
        if (offer == null || offer.takenBy.contains(player.getUUID()) || findProgress(player.getUUID(), offerId) != null) return;

        long gameTime = player.serverLevel().getGameTime();
        if (countActive(player.getUUID(), gameTime) >= NobleQuestRegistry.MAX_ACTIVE) {
            player.sendSystemMessage(Component.translatableWithFallback("chat.recruits.noble.quest.too_many",
                    "You already have %s missions. Finish or abandon one first.", NobleQuestRegistry.MAX_ACTIVE));
            return;
        }

        String takerFaction = getFactionId(player);
        if (offer.type == NobleQuest.Type.BOUNTY) {
            UUID target = offer.getTargetUUID();
            if (target == null || target.equals(player.getUUID())) {
                player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.bounty_not_allowed"));
                return;
            }
            String targetFaction = offer.isFactionBounty() ? offer.targetFaction : getFactionOf(player.getServer(), target);
            if (takerFaction != null && takerFaction.equals(targetFaction)) {
                player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.bounty_not_allowed"));
                return;
            }
        }
        if (offer.type == NobleQuest.Type.WAR_HUNT && offer.target.equals(takerFaction)) {
            player.sendSystemMessage(Component.translatableWithFallback("chat.recruits.noble.quest.own_faction",
                    "You cannot hunt your own faction."));
            return;
        }

        offer.takenBy.add(player.getUUID());
        NobleQuestProgress progress = new NobleQuestProgress(offer.copy(), village.getId(), noble.getUUID(),
                gameTime + NobleQuestProgress.durationOf(offer));
        activeQuests.computeIfAbsent(player.getUUID(), k -> new ArrayList<>()).add(progress);
        player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.accepted", offer.getDescription()));

        if (offer.type == NobleQuest.Type.BOUNTY) {
            ServerPlayer target = player.getServer().getPlayerList().getPlayer(offer.getTargetUUID());
            if (target != null) target.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.bounty_on_you"));
        }
    }

    /** @deprecated Turns in the first mission the player can turn in at this noble. */
    @Deprecated
    public void turnInQuest(ServerPlayer player, VillagerNobleEntity noble) {
        for (NobleQuestProgress progress : new ArrayList<>(getActiveQuests(player.getUUID()))) {
            if (canTurnInHere(progress, noble)) {
                turnInQuest(player, noble, progress.quest.id);
                return;
            }
        }
    }

    /** At this noble: the one who gave it, a messenger at the noble he goes to. */
    private boolean canTurnInHere(NobleQuestProgress progress, VillagerNobleEntity noble) {
        if (progress.quest.type == NobleQuest.Type.MESSENGER) return noble.getUUID().equals(progress.quest.getTargetUUID());
        RecruitsVillage village = getVillageOfNoble(noble);
        return village != null && progress.isFrom(noble.getUUID(), village.getId());
    }

    public void turnInQuest(ServerPlayer player, VillagerNobleEntity noble, UUID questId) {
        NobleQuestProgress progress = findProgress(player.getUUID(), questId);
        if (progress == null || hasEmbargo(player, noble)) return;

        RecruitsVillage village = getVillageOfNoble(noble);
        if (village == null || !canTurnInHere(progress, noble)) {
            player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.wrong_village"));
            return;
        }
        if (isHostile(player, noble)) {
            player.sendSystemMessage(Component.translatable("chat.recruits.noble.hostile"));
            return;
        }

        NobleQuest quest = progress.quest;
        ServerLevel level = player.serverLevel();
        if (!progress.completed) {
            switch (quest.type) {
                case DELIVERY, MESSENGER -> {
                    if (quest.needsItems()) {
                        if (quest.countDeliveryItems(player) < quest.count) {
                            player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.missing_items", quest.count, quest.getTargetDisplayName()));
                            return;
                        }
                        deliverToVillage(level, village, noble, quest.removeDeliveryItems(player));
                    }
                    progress.addProgress(quest.count);
                }
                case ANIMALS -> {
                    List<Mob> animals = findLeashedAnimals(player, noble, quest);
                    if (animals.size() < quest.count) {
                        player.sendSystemMessage(Component.translatableWithFallback("chat.recruits.noble.quest.missing_animals",
                                "Bring %s %s to me on a lead.", quest.count, quest.getTargetDisplayName()));
                        return;
                    }
                    // they stay in the village
                    for (int i = 0; i < quest.count; i++) animals.get(i).dropLeash(true, true);
                    progress.addProgress(quest.count);
                }
                case TRIBUTE -> {
                    Item currency = getCurrencyItem();
                    if (countItem(player, currency) < quest.count) {
                        player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.missing_items", quest.count, currency.getDescription()));
                        return;
                    }
                    removeItem(player, currency, quest.count);
                    progress.addProgress(quest.count);
                }
                default -> {
                    player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.not_done"));
                    return;
                }
            }
        }

        removeProgress(player.getUUID(), progress);
        Actor actor = new Actor(player.getUUID(), getFactionId(player));
        addReputation(village, actor, quest.rewardReputation);
        // a messenger: the village that sent him is pleased as well
        if (quest.type == NobleQuest.Type.MESSENGER) {
            RecruitsVillage origin = getVillage(progress.villageId);
            if (origin != null && origin != village) addReputation(origin, actor, quest.rewardReputation);
        }
        giveCurrency(player, quest.rewardCurrency);
        player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.rewarded", NobleReputation.format(quest.rewardReputation)));
    }

    /** @deprecated Abandons all missions. */
    @Deprecated
    public void abandonQuest(ServerPlayer player) {
        if (activeQuests.remove(player.getUUID()) != null) {
            player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.abandoned"));
        }
    }

    public void abandonQuest(ServerPlayer player, UUID questId) {
        NobleQuestProgress progress = findProgress(player.getUUID(), questId);
        if (progress == null) return;
        removeProgress(player.getUUID(), progress);
        player.sendSystemMessage(Component.translatable("chat.recruits.noble.quest.abandoned"));
    }

    /** Animals of the mission's kind near the noble on the player's lead. */
    private static List<Mob> findLeashedAnimals(ServerPlayer player, VillagerNobleEntity noble, NobleQuest quest) {
        Optional<EntityType<?>> type = EntityType.byString(quest.target);
        if (type.isEmpty()) return List.of();
        return noble.level().getEntitiesOfClass(Mob.class, noble.getBoundingBox().inflate(12.0D),
                mob -> mob.isAlive() && mob.getType() == type.get() && mob.getLeashHolder() == player);
    }

    /**
     * Delivered goods: into the Governor's treasury if the claim has one, else the noble hands them to the
     * villagers around him (they eat the food, farmers sow the seeds), or drops them if none is near.
     */
    private static void deliverToVillage(ServerLevel level, RecruitsVillage village, VillagerNobleEntity noble, List<ItemStack> stacks) {
        RecruitsClaim claim = village.getClaim();
        GovernorManager manager = GovernorManager.get();
        ClaimGovernorData data = claim == null || manager == null ? null : manager.getData(claim.getUUID());
        Container treasury = data != null && data.hasGovernor() ? GovernorGarrison.getContainer(level, data.getTreasuryPos()) : null;

        List<Villager> villagers = treasury != null ? List.of() : level.getEntitiesOfClass(Villager.class,
                noble.getBoundingBox().inflate(16.0D), villager -> villager.isAlive() && !villager.isBaby());
        int next = 0;
        for (ItemStack stack : stacks) {
            ItemStack rest = treasury != null ? GovernorGarrison.insert(treasury, stack) : stack;
            if (rest.isEmpty()) continue;
            if (villagers.isEmpty()) {
                noble.spawnAtLocation(rest);
                continue;
            }
            // split among the villagers, a part for each
            int parts = Math.min(villagers.size(), rest.getCount());
            int each = Math.max(1, rest.getCount() / parts);
            while (!rest.isEmpty()) {
                Villager villager = villagers.get(next++ % villagers.size());
                BehaviorUtils.throwItem(noble, rest.split(Math.min(each, rest.getCount())), villager.position());
            }
        }
        if (treasury != null) treasury.setChanged();
    }

    private static Item getCurrencyItem() {
        ResourceLocation id = ResourceLocation.tryParse(RecruitsServerConfig.RecruitCurrency.get());
        Item item = id != null ? ForgeRegistries.ITEMS.getValue(id) : null;
        return item == null || item == Items.AIR ? Items.EMERALD : item;
    }

    private static int countItem(Player player, Item item) {
        int count = 0;
        for (ItemStack stack : player.getInventory().items) if (stack.is(item)) count += stack.getCount();
        return count;
    }

    private static void removeItem(Player player, Item item, int amount) {
        for (ItemStack stack : player.getInventory().items) {
            if (amount <= 0) break;
            if (!stack.is(item)) continue;
            int take = Math.min(amount, stack.getCount());
            stack.shrink(take);
            amount -= take;
        }
        player.getInventory().setChanged();
    }

    private static void giveCurrency(ServerPlayer player, int amount) {
        if (amount <= 0) return;
        ItemStack stack = new ItemStack(getCurrencyItem(), amount);
        if (!player.getInventory().add(stack)) player.drop(stack, false);
    }

    /* ===================== Aufträge durch den Governor ===================== */

    /**
     * What the Governor can do for his owner: bring items or coins from the treasury, let the garrison hunt
     * (kills of the owner's recruits count for him), keep watch, fight off the raid. Not: bounties, messengers, animals.
     */
    public static boolean canGovernorDo(NobleQuest.Type type) {
        return switch (type) {
            case DELIVERY, TRIBUTE, MONSTER_HUNT, RAIDER_HUNT, WAR_HUNT, GUARD, RAID_DEFENSE -> true;
            case BOUNTY, MESSENGER, ANIMALS -> false;
        };
    }

    /** The Governor's choice: the offers of a noble of the village, made for today if he has none. */
    public List<NobleQuest> getOffers(ServerLevel level, RecruitsVillage village, UUID nobleId) {
        RecruitsVillage.NobleEntry entry = village.nobles.get(nobleId);
        if (entry == null) return List.of();
        ensureOffers(level, village, nobleId, entry);
        return Collections.unmodifiableList(entry.offers);
    }

    /** @deprecated The offer of any noble of the village, see {@link #acceptQuestFor(ServerLevel, UUID, String, RecruitsVillage, UUID, UUID)}. */
    @Deprecated
    @Nullable
    public NobleQuestProgress acceptQuestFor(ServerLevel level, UUID owner, @Nullable String faction, RecruitsVillage village, UUID offerId) {
        return acceptQuestFor(level, owner, faction, village, null, offerId);
    }

    /**
     * The Governor takes an offer of a noble for his (maybe offline) owner. Same rules as for the player:
     * not when hostile, every offer once per player, at most {@link NobleQuestRegistry#MAX_ACTIVE}.
     * Only what he can do himself ({@link #canGovernorDo}); bounties, messengers and animals are left to the player.
     */
    @Nullable
    public NobleQuestProgress acceptQuestFor(ServerLevel level, UUID owner, @Nullable String faction, RecruitsVillage village,
                                             @Nullable UUID nobleId, UUID offerId) {
        if (!isQuestsEnabled()) return null;
        if (isReputationEnabled() && NobleReputation.getTier(getEffectiveReputation(village, owner, faction)) == NobleReputation.Tier.HOSTILE) return null;

        long gameTime = level.getGameTime();
        if (countActive(owner, gameTime) >= NobleQuestRegistry.MAX_ACTIVE || findProgress(owner, offerId) != null) return null;

        UUID giver = nobleId;
        NobleQuest offer = null;
        if (nobleId != null) {
            RecruitsVillage.NobleEntry entry = village.nobles.get(nobleId);
            offer = entry == null ? null : entry.getOffer(offerId);
        } else {
            for (Map.Entry<UUID, RecruitsVillage.NobleEntry> entry : village.nobles.entrySet()) {
                offer = entry.getValue().getOffer(offerId);
                if (offer != null) {
                    giver = entry.getKey();
                    break;
                }
            }
        }
        if (offer == null || offer.takenBy.contains(owner)) return null;
        if (!canGovernorDo(offer.type)) return null;

        offer.takenBy.add(owner);
        NobleQuestProgress progress = new NobleQuestProgress(offer.copy(), village.getId(), giver, gameTime + NobleQuestProgress.durationOf(offer));
        activeQuests.computeIfAbsent(owner, k -> new ArrayList<>()).add(progress);
        return progress;
    }

    /** @deprecated Turns in the first mission of the owner from this village the Governor can turn in. */
    @Deprecated
    public int turnInQuestFor(ServerLevel level, UUID owner, @Nullable String faction, RecruitsVillage village, boolean deliveredItems) {
        for (NobleQuestProgress progress : new ArrayList<>(getActiveQuests(owner))) {
            if (!village.getId().equals(progress.villageId)) continue;
            int reward = turnInQuestFor(level, owner, faction, village, progress.quest.id, deliveredItems);
            if (reward >= 0) return reward;
        }
        return -1;
    }

    /**
     * The Governor turns in a mission of the owner from this village. A delivery counts as done when he brought
     * the items (they go to the treasury). Gives the reputation to the owner and returns the currency reward (goes to
     * the treasury), −1 if nothing was turned in.
     */
    public int turnInQuestFor(ServerLevel level, UUID owner, @Nullable String faction, RecruitsVillage village, UUID questId, boolean deliveredItems) {
        NobleQuestProgress progress = findProgress(owner, questId);
        if (progress == null || !village.getId().equals(progress.villageId) || progress.isExpired(level.getGameTime())) return -1;
        // a delivery or a tribute: done when he brought the items or the coins
        boolean brought = progress.quest.type == NobleQuest.Type.DELIVERY || progress.quest.type == NobleQuest.Type.TRIBUTE;
        if (brought && !progress.completed && deliveredItems) {
            progress.completed = true;
            progress.progress = progress.quest.count;
        }
        if (!progress.completed) return -1;

        removeProgress(owner, progress);
        addReputation(village, new Actor(owner, faction), progress.quest.rewardReputation);
        return progress.quest.rewardCurrency;
    }

    /* ===================== Client-Info ===================== */

    public NobleVillageInfo buildInfo(ServerPlayer player, VillagerNobleEntity noble) {
        NobleVillageInfo info = new NobleVillageInfo();
        info.nobleId = noble.getUUID();

        RecruitsVillage village = getVillageOfNoble(noble);
        info.hasVillage = village != null;
        if (village == null) {
            info.joblessVillagers = findHireableVillagers(player.serverLevel(), noble).size();
            return info;
        }

        long day = getDay(player.level());
        info.inhabitants = village.getInhabitants(day);
        info.joblessVillagers = findJoblessResidents(player.serverLevel(), village).size();

        info.reputationActive = isReputationEnabled();
        if (info.reputationActive) {
            String faction = getFactionId(player);
            info.playerReputation = village.getPlayerReputation(player.getUUID());
            info.hasFaction = faction != null;
            info.factionReputation = village.getFactionReputation(faction);
            info.isLeader = isLeader(player.getUUID(), faction);
            info.effectiveReputation = getEffectiveReputation(village, player.getUUID(), faction);
        }

        info.questsActive = isQuestsEnabled();
        long gameTime = player.serverLevel().getGameTime();
        if (info.questsActive) {
            RecruitsVillage.NobleEntry entry = village.nobles.get(noble.getUUID());
            if (entry != null) {
                ensureOffers(player.serverLevel(), village, noble.getUUID(), entry);
                for (NobleQuest offer : entry.offers) {
                    NobleQuestProgress progress = findProgress(player.getUUID(), offer.id);
                    // taken: only when it is not active any more (done, abandoned, expired)
                    info.addOffer(offer, offer.takenBy.contains(player.getUUID()) && progress == null);
                }
            }
        }

        // the player's missions: those of this noble, and messengers who bring something to him
        for (NobleQuestProgress progress : getActiveQuests(player.getUUID())) {
            if (progress.isExpired(gameTime)) continue;
            boolean here = canTurnInHere(progress, noble);
            boolean fromHere = progress.isFrom(noble.getUUID(), village.getId());
            if (!here && !fromHere) continue;
            info.addActive(progress.quest, progress.progress, progress.completed, here, progress.expiresAt - gameTime);
        }
        info.activeTotal = countActive(player.getUUID(), gameTime);
        return info;
    }

    public void sendInfo(ServerPlayer player, VillagerNobleEntity noble, boolean openScreen) {
        Main.SIMPLE_CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new MessageToClientNobleInfo(buildInfo(player, noble), openScreen));
    }

    @Nullable
    public static VillagerNobleEntity findNoble(ServerPlayer player, UUID nobleId, double range) {
        return player.serverLevel().getEntitiesOfClass(VillagerNobleEntity.class,
                        player.getBoundingBox().inflate(range),
                        noble -> noble.getUUID().equals(nobleId) && noble.isAlive())
                .stream().findAny().orElse(null);
    }

    /** Für Debug/Admin: Anker eines Nobles. */
    @Nullable
    public Vec3 getAnchor(VillagerNobleEntity noble) {
        RecruitsVillage village = getVillageOfNoble(noble);
        if (village == null) return null;
        RecruitsVillage.NobleEntry entry = village.nobles.get(noble.getUUID());
        return village.getAnchor(entry != null ? entry.slot : Math.max(0, noble.getVillageSlot()));
    }
}
