package com.talhanation.recruits.world;

import com.talhanation.recruits.config.RecruitsServerConfig;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Die Missionen der Nobles: was es gibt, wie viel, was es bringt, und ob eine Art auf diesem Server überhaupt
 * möglich ist (keine Monsterjagd auf Friedlich, ...). Gezogen werden sie in {@link RecruitsVillageManager}.
 */
public class NobleQuestRegistry {

    /** Neue Angebote eines Nobles pro Tag. */
    public static final int OFFERS_PER_DAY = 3;
    /** Höchstens so viele Angebote hat ein Noble (dringende bleiben länger stehen). */
    public static final int MAX_OFFERS = 5;
    /** Höchstens so viele aktive Missionen hat ein Spieler gleichzeitig. */
    public static final int MAX_ACTIVE = 5;
    /** So viele Tage bleibt ein dringendes Angebot stehen. */
    public static final int URGENT_DAYS = 3;
    /** Ab dem Tag nach einer Kriegserklärung so viele Tage bieten die Nobles die Jagd auf den Feind an. */
    public static final int WAR_DAYS = 7;

    public static final int REWARD_REPUTATION = 5;
    public static final int BOUNTY_REWARD_REPUTATION = 10;
    public static final int WAR_REWARD_REPUTATION = 10;
    public static final int RAID_REWARD_REPUTATION = 15;
    public static final int TRIBUTE_REWARD_REPUTATION = 8;
    public static final int REWARD_CURRENCY = 1;

    /** Ab diesem Ruf (Spieler oder Fraktion) kann ein Kopfgeld ausgesetzt werden. */
    public static final int BOUNTY_THRESHOLD = -30;
    /** „Schuld beglichen“: Ruf-Gewinn für das Ziel nach erfülltem Kopfgeld. */
    public static final int BOUNTY_ATONEMENT = 15;

    /** Wache: Prüfungen in der Nacht (alle 100 Ticks), bei denen genug Rekruten im Dorf sein müssen. */
    public static final int GUARD_CHECKS = 80;
    public static final int GUARD_CHECK_INTERVAL = 100;
    /** Bote: Ziel-Dörfer in dieser Entfernung (Blöcke). */
    public static final int MESSENGER_MIN_DISTANCE = 100;
    public static final int MESSENGER_MAX_DISTANCE = 2000;

    public record Entry(String target, int min, int max) {
        int roll(RandomSource random) {
            return min + random.nextInt(max - min + 1);
        }

        /** Gewürfelt und nach der Größe des Dorfes ({@link #sizeFactor}). */
        int roll(RandomSource random, double size, int cap) {
            return scale(roll(random), size, cap);
        }
    }

    /** Einwohner, bei denen die Mengen der Missionen wie in den Tabellen sind. */
    public static final int BASE_INHABITANTS = 10;

    /**
     * Wie groß die Missionen eines Dorfes sind: nach seinen Einwohnern, ein Dorf mit 10 hat die Mengen der
     * Tabellen, eins mit 5 die Hälfte, eins mit 30 das Dreifache (mehr nicht).
     */
    public static double sizeFactor(int inhabitants) {
        return Math.max(0.5D, Math.min(3D, inhabitants / (double) BASE_INHABITANTS));
    }

    /** {@code amount} nach der Größe des Dorfes, mindestens 1, höchstens {@code cap}. */
    public static int scale(int amount, double size, int cap) {
        return Math.max(1, Math.min(cap, (int) Math.round(amount * size)));
    }

    /** Obergrenzen: Items, Kills, Rekruten der Wache, Tiere, Münzen. */
    public static final int CAP_ITEMS = 128;
    public static final int CAP_KILLS = 20;
    public static final int CAP_GUARDS = 8;
    public static final int CAP_ANIMALS = 8;
    public static final int CAP_TRIBUTE = 64;

    /** Lieferung ohne Governor: was das Dorf weiterbringt, vor allem Essen (der Noble gibt es den Dorfbewohnern). */
    public static final List<Entry> DELIVERIES = List.of(
            new Entry("minecraft:bread", 8, 16),
            new Entry("minecraft:carrot", 16, 32),
            new Entry("minecraft:potato", 16, 32),
            new Entry("minecraft:beetroot", 16, 32),
            new Entry("minecraft:wheat", 16, 32)
    );

    /** Monsterjagd. Nur die, die auf diesem Server spawnen können ({@link #canSpawn}). */
    public static final List<Entry> MONSTER_HUNTS = List.of(
            new Entry("minecraft:zombie", 4, 8),
            new Entry("minecraft:skeleton", 4, 8),
            new Entry("minecraft:spider", 3, 6),
            new Entry("minecraft:creeper", 3, 5)
    );

    /** Tiere bringen. */
    public static final List<Entry> ANIMALS = List.of(
            new Entry("minecraft:cow", 2, 3),
            new Entry("minecraft:sheep", 2, 4),
            new Entry("minecraft:pig", 2, 3),
            new Entry("minecraft:chicken", 3, 5)
    );

    public static final String RAIDERS = "#raiders";

    /** A monster hunt for zombies also counts husks, drowned and zombie villagers, and so on. */
    private static final Map<String, Set<String>> MONSTER_FAMILIES = Map.of(
            "minecraft:zombie", Set.of("minecraft:zombie", "minecraft:husk", "minecraft:drowned", "minecraft:zombie_villager"),
            "minecraft:skeleton", Set.of("minecraft:skeleton", "minecraft:stray"),
            "minecraft:spider", Set.of("minecraft:spider", "minecraft:cave_spider")
    );

    public static boolean matchesMonster(String target, EntityType<?> type) {
        if (target == null) return false;
        if (RAIDERS.equals(target)) return type.is(EntityTypeTags.RAIDERS);
        String id = EntityType.getKey(type).toString();
        if (id.equals(target)) return true;
        Set<String> family = MONSTER_FAMILIES.get(target);
        return family != null && family.contains(id);
    }

    /* ===================== Was auf dem Server möglich ist ===================== */

    /** Monster gibt es: nicht friedlich und Mob-Spawning an. */
    public static boolean monstersPossible(ServerLevel level) {
        return level.getDifficulty() != Difficulty.PEACEFUL && level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);
    }

    /**
     * Plünderer gibt es: nicht friedlich und Außenposten (Mob-Spawning), Patrouillen (Gamerule) oder die
     * Plünderer-Spawns von Recruits sind an.
     */
    public static boolean raidersPossible(ServerLevel level) {
        if (level.getDifficulty() == Difficulty.PEACEFUL) return false;
        return level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)
                || level.getGameRules().getBoolean(GameRules.RULE_DO_PATROL_SPAWNING)
                || RecruitsServerConfig.PillagerSpawn.get()
                || RecruitsServerConfig.ShouldPillagerPatrolsSpawn.get();
    }

    /** Spawnt das Monster in einem Biom dieser Welt? (Datapacks und Mods, die Mobs entfernen, zählen mit.) */
    public static boolean canSpawn(ServerLevel level, String entityId) {
        Optional<EntityType<?>> type = EntityType.byString(entityId);
        if (type.isEmpty()) return false;
        for (Holder<Biome> biome : level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
            for (MobSpawnSettings.SpawnerData spawner : biome.value().getMobSettings().getMobs(MobCategory.MONSTER).unwrap()) {
                if (spawner.type == type.get()) return true;
            }
        }
        return false;
    }

    /* ===================== Erstellen ===================== */

    public static NobleQuest createDelivery(String item, int count, boolean urgent) {
        NobleQuest quest = new NobleQuest(NobleQuest.Type.DELIVERY, item, count, REWARD_REPUTATION);
        quest.urgent = urgent;
        return quest;
    }

    public static NobleQuest createFoodDelivery(RandomSource random, Set<String> exclude, double size) {
        List<Entry> pool = new ArrayList<>(DELIVERIES);
        pool.removeIf(e -> exclude.contains(e.target()));
        if (pool.isEmpty()) return null;
        Entry entry = pool.get(random.nextInt(pool.size()));
        return createDelivery(entry.target(), entry.roll(random, size, CAP_ITEMS), false);
    }

    @Nullable
    public static NobleQuest createMonsterHunt(ServerLevel level, RandomSource random, Set<String> exclude, double size) {
        if (!monstersPossible(level)) return null;
        List<Entry> pool = new ArrayList<>(MONSTER_HUNTS);
        pool.removeIf(e -> exclude.contains(e.target()) || !canSpawn(level, e.target()));
        if (pool.isEmpty()) return null;
        Entry entry = pool.get(random.nextInt(pool.size()));
        return new NobleQuest(NobleQuest.Type.MONSTER_HUNT, entry.target(), entry.roll(random, size, CAP_KILLS), REWARD_REPUTATION);
    }

    @Nullable
    public static NobleQuest createRaiderHunt(ServerLevel level, RandomSource random, double size) {
        if (!raidersPossible(level)) return null;
        NobleQuest quest = new NobleQuest(NobleQuest.Type.RAIDER_HUNT, RAIDERS, scale(3 + random.nextInt(4), size, CAP_KILLS), REWARD_REPUTATION + 2);
        quest.rewardCurrency = 2;
        return quest;
    }

    public static NobleQuest createBounty(UUID target, String targetName, @Nullable String targetFaction) {
        NobleQuest quest = new NobleQuest(NobleQuest.Type.BOUNTY, target.toString(), 1, BOUNTY_REWARD_REPUTATION);
        quest.targetName = targetName == null ? "" : targetName;
        quest.targetFaction = targetFaction == null ? "" : targetFaction;
        return quest;
    }

    public static NobleQuest createWarHunt(String enemyFaction, String enemyName, RandomSource random, double size) {
        NobleQuest quest = new NobleQuest(NobleQuest.Type.WAR_HUNT, enemyFaction, scale(4 + random.nextInt(5), size, CAP_KILLS), WAR_REWARD_REPUTATION);
        quest.targetName = enemyName;
        quest.rewardCurrency = 3;
        quest.urgent = true;
        return quest;
    }

    public static NobleQuest createMessenger(UUID targetNoble, String targetName, UUID targetVillage, int x, int z,
                                            @Nullable String item, int count) {
        NobleQuest quest = new NobleQuest(NobleQuest.Type.MESSENGER, targetNoble.toString(), item == null ? 1 : count, REWARD_REPUTATION);
        quest.targetName = targetName;
        quest.targetVillage = targetVillage.toString();
        quest.targetX = x;
        quest.targetZ = z;
        quest.item = item == null ? "" : item;
        quest.rewardCurrency = item == null ? 1 : 2;
        return quest;
    }

    public static NobleQuest createGuard(RandomSource random, double size) {
        int recruits = scale(2 + random.nextInt(3), size, CAP_GUARDS);
        // target: how many recruits; count: checks in the night with enough of them
        NobleQuest quest = new NobleQuest(NobleQuest.Type.GUARD, Integer.toString(recruits), GUARD_CHECKS, REWARD_REPUTATION + 1);
        quest.rewardCurrency = 2;
        return quest;
    }

    public static int guardRecruits(NobleQuest quest) {
        try {
            return Math.max(1, Integer.parseInt(quest.target));
        } catch (NumberFormatException e) {
            return 2;
        }
    }

    public static NobleQuest createRaidDefense(int raidId) {
        NobleQuest quest = new NobleQuest(NobleQuest.Type.RAID_DEFENSE, Integer.toString(raidId), 1, RAID_REWARD_REPUTATION);
        quest.rewardCurrency = 4;
        quest.urgent = true;
        return quest;
    }

    @Nullable
    public static NobleQuest createAnimals(RandomSource random, Set<String> exclude, double size) {
        List<Entry> pool = new ArrayList<>(ANIMALS);
        pool.removeIf(e -> exclude.contains(e.target()));
        if (pool.isEmpty()) return null;
        Entry entry = pool.get(random.nextInt(pool.size()));
        return new NobleQuest(NobleQuest.Type.ANIMALS, entry.target(), entry.roll(random, size, CAP_ANIMALS), REWARD_REPUTATION);
    }

    public static NobleQuest createTribute(RandomSource random, double size) {
        NobleQuest quest = new NobleQuest(NobleQuest.Type.TRIBUTE, "", scale(16 + random.nextInt(17), size, CAP_TRIBUTE), TRIBUTE_REWARD_REPUTATION);
        quest.rewardCurrency = 0;
        return quest;
    }

    public record BountyTarget(UUID player, String name, @Nullable String faction) {
    }

    /** Wie oft eine Art gezogen wird, wenn sie möglich ist. */
    public static int weight(NobleQuest.Type type) {
        return switch (type) {
            case DELIVERY -> 4;
            case MONSTER_HUNT, MESSENGER, BOUNTY -> 2;
            case WAR_HUNT -> 4;
            case RAIDER_HUNT, GUARD, ANIMALS, TRIBUTE -> 1;
            case RAID_DEFENSE -> 0;
        };
    }
}
