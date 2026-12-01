package com.talhanation.recruits.world;

import com.talhanation.recruits.ClaimEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Ein Dorf = eine Mitte (die erste gefundene Glocke) und ein Radius von 48 Blöcken. Liegt die Glocke in einem
 * Claim, ist das Dorf genau der Claim (siehe {@link #isInRange}); ein Claim hat dann nur ein Dorf.
 */
public class RecruitsVillage {

    /** Reichweite, in der Vanilla-Villager ihre Glocke suchen (AcquirePoi). */
    public static final int RADIUS = 48;
    public static final long RADIUS_SQR = (long) RADIUS * RADIUS;
    /** Abstand der Nobles von der Mitte. */
    public static final double ANCHOR_RADIUS = 3D;

    public static class NobleEntry {
        public final int slot;
        public String traderType;
        /** Die Missionen dieses Nobles (höchstens {@link NobleQuestRegistry#MAX_OFFERS}). */
        public final List<NobleQuest> offers = new ArrayList<>();
        public long offersDay = -1;

        public NobleEntry(int slot, String traderType) {
            this.slot = slot;
            this.traderType = traderType == null ? "" : traderType;
        }

        @Nullable
        public NobleQuest getOffer(UUID offerId) {
            for (NobleQuest quest : offers) {
                if (quest.id.equals(offerId)) return quest;
            }
            return null;
        }
    }

    private final UUID id;
    private final ResourceKey<Level> dimension;
    private final BlockPos center;

    /** Villager-UUID → letzter Tag, an dem er mit Bett im Dorf gesehen wurde. */
    public final Map<UUID, Long> residents = new HashMap<>();
    public final Map<UUID, NobleEntry> nobles = new LinkedHashMap<>();

    public long lastElectionDay = -1;
    public long lastNobleDeathDay = Long.MIN_VALUE / 2;

    /** Spielzeit, zu der zuletzt ein Einwohner oder Noble gesehen wurde. */
    public long lastResidentSeenTime;
    /** Ticks, die die Mitte geladen war, ohne dass ein Einwohner gesehen wurde. */
    public long emptyLoadedTicks;

    public final Map<UUID, Integer> playerReputation = new HashMap<>();
    public final Map<String, Integer> factionReputation = new HashMap<>();

    /** @deprecated Missionen gehören jetzt zum Noble ({@link NobleEntry#offers}); bleibt leer. */
    @Deprecated
    public final List<NobleQuest> offers = new ArrayList<>();
    /** @deprecated siehe {@link NobleEntry#offersDay}. */
    @Deprecated
    public long offersDay = -1;

    public RecruitsVillage(UUID id, ResourceKey<Level> dimension, BlockPos center) {
        this.id = id;
        this.dimension = dimension;
        this.center = center.immutable();
    }

    public UUID getId() {
        return id;
    }

    public ResourceKey<Level> getDimension() {
        return dimension;
    }

    public BlockPos getCenter() {
        return center;
    }

    /**
     * In the village: in the claim its bell lies in - then the village is exactly the claim - else within
     * {@link #RADIUS} of the bell.
     */
    public boolean isInRange(ResourceKey<Level> dim, BlockPos pos) {
        if (!dimension.equals(dim)) return false;
        RecruitsClaim claim = getClaim();
        if (claim != null) return claim.containsChunk(new ChunkPos(pos));
        return center.distSqr(pos) <= RADIUS_SQR;
    }

    /** The claim the bell lies in, or null. Claims exist only in the overworld. */
    @Nullable
    public RecruitsClaim getClaim() {
        if (!Level.OVERWORLD.equals(dimension) || ClaimEvents.recruitsClaimManager == null) return null;
        RecruitsClaim claim = ClaimEvents.recruitsClaimManager.getClaim(new ChunkPos(center));
        return claim == null || claim.isRemoved ? null : claim;
    }

    /** A box around the whole village (its claim, or the radius around the bell), to look for villagers in. */
    public AABB getArea() {
        RecruitsClaim claim = getClaim();
        if (claim == null || claim.getClaimedChunks().isEmpty()) return new AABB(center).inflate(RADIUS);
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            minX = Math.min(minX, chunk.getMinBlockX());
            minZ = Math.min(minZ, chunk.getMinBlockZ());
            maxX = Math.max(maxX, chunk.getMaxBlockX() + 1);
            maxZ = Math.max(maxZ, chunk.getMaxBlockZ() + 1);
        }
        return new AABB(minX, center.getY() - RADIUS, minZ, maxX, center.getY() + RADIUS, maxZ);
    }

    public double distanceSqr(BlockPos pos) {
        return center.distSqr(pos);
    }

    /* ===================== Einwohner und Nobles ===================== */

    /** Entfernt Einwohner, die seit mehr als 2 Tagen nicht gesehen wurden. */
    public void removeStaleResidents(long day) {
        residents.values().removeIf(lastSeen -> day - lastSeen > 2);
    }

    /** Einwohner = Villager mit Bett im Dorf (letzte 2 Tage) + lebende Nobles. */
    public int getInhabitants(long day) {
        int count = 0;
        for (long lastSeen : residents.values()) {
            if (day - lastSeen <= 2) count++;
        }
        return count + nobles.size();
    }

    /**
     * Mit Defaults (7 / 7): der 8. Einwohner wird Noble, der 15. der zweite, der 22. der dritte usw. -
     * immer nach {@code perAdditional} weiteren Einwohnern einer mehr (Nobles zählen als Einwohner mit).
     */
    public static int getDesiredNobles(int inhabitants, int minInhabitants, int perAdditional, int max) {
        if (inhabitants <= minInhabitants) return 0;
        int desired = 1 + (inhabitants - minInhabitants - 1) / Math.max(1, perAdditional);
        return Math.min(desired, max);
    }

    public int getNextFreeSlot() {
        Set<Integer> used = new HashSet<>();
        for (NobleEntry entry : nobles.values()) used.add(entry.slot);
        int slot = 0;
        while (used.contains(slot)) slot++;
        return slot;
    }

    public void addNoble(UUID uuid, int slot, String traderType) {
        nobles.put(uuid, new NobleEntry(slot, traderType));
    }

    public Set<String> getUsedTraderTypes() {
        Set<String> types = new HashSet<>();
        for (NobleEntry entry : nobles.values()) {
            if (!entry.traderType.isEmpty()) types.add(entry.traderType);
        }
        return types;
    }

    /** Halteposition eines Nobles: Mitte + Versatz auf 120°-Teilung, Radius 3. */
    public Vec3 getAnchor(int slot) {
        int ring = Math.max(0, slot) / 3;
        double angle = Math.toRadians((slot % 3) * 120D + ring * 60D);
        double radius = ANCHOR_RADIUS + ring;
        return new Vec3(
                center.getX() + 0.5D + Math.cos(angle) * radius,
                center.getY(),
                center.getZ() + 0.5D + Math.sin(angle) * radius);
    }

    /* ===================== Ruf ===================== */

    public int getPlayerReputation(UUID player) {
        return playerReputation.getOrDefault(player, 0);
    }

    public int getFactionReputation(String faction) {
        if (faction == null || faction.isEmpty()) return 0;
        return factionReputation.getOrDefault(faction, 0);
    }

    public void addPlayerReputation(UUID player, int delta) {
        if (player == null || delta == 0) return;
        int value = NobleReputation.clamp(getPlayerReputation(player) + delta);
        if (value == 0) playerReputation.remove(player);
        else playerReputation.put(player, value);
    }

    public void addFactionReputation(String faction, int delta) {
        if (faction == null || faction.isEmpty() || delta == 0) return;
        int value = NobleReputation.clamp(getFactionReputation(faction) + delta);
        if (value == 0) factionReputation.remove(faction);
        else factionReputation.put(faction, value);
    }

    /* ===================== Aufträge ===================== */

    /** Eine Mission irgendeines Nobles des Dorfes. */
    @Nullable
    public NobleQuest getOffer(UUID offerId) {
        for (NobleEntry noble : nobles.values()) {
            NobleQuest quest = noble.getOffer(offerId);
            if (quest != null) return quest;
        }
        return null;
    }

    /** Alle Missionen der Nobles des Dorfes. */
    public List<NobleQuest> getAllOffers() {
        List<NobleQuest> all = new ArrayList<>();
        for (NobleEntry noble : nobles.values()) all.addAll(noble.offers);
        return all;
    }

    /* ===================== NBT ===================== */

    public CompoundTag toNBT() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putString("dimension", dimension.location().toString());
        tag.put("center", NbtUtils.writeBlockPos(center));
        tag.putLong("lastElectionDay", lastElectionDay);
        tag.putLong("lastNobleDeathDay", lastNobleDeathDay);
        tag.putLong("lastResidentSeenTime", lastResidentSeenTime);
        tag.putLong("emptyLoadedTicks", emptyLoadedTicks);

        ListTag residentList = new ListTag();
        residents.forEach((uuid, day) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("uuid", uuid);
            entry.putLong("day", day);
            residentList.add(entry);
        });
        tag.put("residents", residentList);

        ListTag nobleList = new ListTag();
        nobles.forEach((uuid, noble) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("uuid", uuid);
            entry.putInt("slot", noble.slot);
            entry.putString("type", noble.traderType);
            entry.putLong("offersDay", noble.offersDay);
            ListTag nobleOffers = new ListTag();
            for (NobleQuest quest : noble.offers) nobleOffers.add(quest.toNBT());
            entry.put("offers", nobleOffers);
            nobleList.add(entry);
        });
        tag.put("nobles", nobleList);

        ListTag playerRepList = new ListTag();
        playerReputation.forEach((uuid, value) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("uuid", uuid);
            entry.putInt("value", value);
            playerRepList.add(entry);
        });
        tag.put("playerReputation", playerRepList);

        ListTag factionRepList = new ListTag();
        factionReputation.forEach((faction, value) -> {
            CompoundTag entry = new CompoundTag();
            entry.putString("faction", faction);
            entry.putInt("value", value);
            factionRepList.add(entry);
        });
        tag.put("factionReputation", factionRepList);


        return tag;
    }

    public static RecruitsVillage fromNBT(CompoundTag tag) {
        if (!tag.hasUUID("id")) return null;
        ResourceLocation dimId = ResourceLocation.tryParse(tag.getString("dimension"));
        if (dimId == null) return null;

        RecruitsVillage village = new RecruitsVillage(
                tag.getUUID("id"),
                ResourceKey.create(Registries.DIMENSION, dimId),
                NbtUtils.readBlockPos(tag.getCompound("center")));

        village.lastElectionDay = tag.getLong("lastElectionDay");
        village.lastNobleDeathDay = tag.contains("lastNobleDeathDay") ? tag.getLong("lastNobleDeathDay") : Long.MIN_VALUE / 2;
        village.lastResidentSeenTime = tag.getLong("lastResidentSeenTime");
        village.emptyLoadedTicks = tag.getLong("emptyLoadedTicks");

        ListTag residentList = tag.getList("residents", Tag.TAG_COMPOUND);
        for (int i = 0; i < residentList.size(); i++) {
            CompoundTag entry = residentList.getCompound(i);
            if (entry.hasUUID("uuid")) village.residents.put(entry.getUUID("uuid"), entry.getLong("day"));
        }

        ListTag nobleList = tag.getList("nobles", Tag.TAG_COMPOUND);
        for (int i = 0; i < nobleList.size(); i++) {
            CompoundTag entry = nobleList.getCompound(i);
            if (!entry.hasUUID("uuid")) continue;
            village.addNoble(entry.getUUID("uuid"), entry.getInt("slot"), entry.getString("type"));
            NobleEntry noble = village.nobles.get(entry.getUUID("uuid"));
            if (noble == null) continue;
            noble.offersDay = entry.contains("offersDay") ? entry.getLong("offersDay") : -1;
            ListTag nobleOffers = entry.getList("offers", Tag.TAG_COMPOUND);
            for (int j = 0; j < nobleOffers.size(); j++) noble.offers.add(NobleQuest.fromNBT(nobleOffers.getCompound(j)));
        }

        ListTag playerRepList = tag.getList("playerReputation", Tag.TAG_COMPOUND);
        for (int i = 0; i < playerRepList.size(); i++) {
            CompoundTag entry = playerRepList.getCompound(i);
            if (entry.hasUUID("uuid")) village.playerReputation.put(entry.getUUID("uuid"), NobleReputation.clamp(entry.getInt("value")));
        }

        ListTag factionRepList = tag.getList("factionReputation", Tag.TAG_COMPOUND);
        for (int i = 0; i < factionRepList.size(); i++) {
            CompoundTag entry = factionRepList.getCompound(i);
            village.factionReputation.put(entry.getString("faction"), NobleReputation.clamp(entry.getInt("value")));
        }


        return village;
    }
}
