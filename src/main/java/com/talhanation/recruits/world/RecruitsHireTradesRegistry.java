package com.talhanation.recruits.world;

import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.init.ModEntityTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.*;
public class RecruitsHireTradesRegistry {
    private static final Component TITLE_RECRUIT = Component.translatable("description.recruits.title.recruit");
    private static final Component TITLE_SHIELDMAN = Component.translatable("description.recruits.title.shieldman");
    private static final Component TITLE_BOWMAN = Component.translatable("description.recruits.title.bowman");
    private static final Component TITLE_CROSSBOWMAN = Component.translatable("description.recruits.title.crossbowman");
    private static final Component TITLE_NOMAD = Component.translatable("description.recruits.title.nomad");
    private static final Component TITLE_HORSEMAN = Component.translatable("description.recruits.title.horseman");
    private static final Component TITLE_MESSENGER = Component.translatable("description.recruits.title.messenger");
    private static final Component TITLE_SCOUT = Component.translatable("description.recruits.title.scout");
    private static final Component TITLE_CAPTAIN = Component.translatable("description.recruits.title.captain");
    private static final Component TITLE_PATROL_LEADER = Component.translatable("description.recruits.title.commander");
    private static final Component TITLE_SIEGE_ENGINEER = Component.translatable("description.recruits.title.siege_engineer");

    private static final Component DESCRIPTION_RECRUIT = Component.translatable("description.recruits.recruit");
    private static final Component DESCRIPTION_SHIELDMAN = Component.translatable("description.recruits.shieldman");
    private static final Component DESCRIPTION_BOWMAN = Component.translatable("description.recruits.bowman");
    private static final Component DESCRIPTION_CROSSBOWMAN = Component.translatable("description.recruits.crossbowman");
    private static final Component DESCRIPTION_NOMAD = Component.translatable("description.recruits.nomad");
    private static final Component DESCRIPTION_HORSEMAN = Component.translatable("description.recruits.horseman");
    private static final Component DESCRIPTION_MESSENGER = Component.translatable("description.recruits.messenger");
    private static final Component DESCRIPTION_SCOUT = Component.translatable("description.recruits.scout");
    private static final Component DESCRIPTION_CAPTAIN = Component.translatable("description.recruits.captain");
    private static final Component DESCRIPTION_PATROL_LEADER = Component.translatable("description.recruits.commander");
    private static final Component DESCRIPTION_SIEGE_ENGINEER = Component.translatable("description.recruits.siege_engineer");


    public static RecruitsHireTrade RECRUIT = new RecruitsHireTrade(ModEntityTypes.RECRUIT.getId(), RecruitsServerConfig.RecruitCost.get(), TITLE_RECRUIT, DESCRIPTION_RECRUIT);
    public static RecruitsHireTrade SHIELDMAN = new RecruitsHireTrade(ModEntityTypes.RECRUIT_SHIELDMAN.getId(), RecruitsServerConfig.ShieldmanCost.get(), TITLE_SHIELDMAN, DESCRIPTION_SHIELDMAN);
    public static RecruitsHireTrade BOWMAN = new RecruitsHireTrade(ModEntityTypes.BOWMAN.getId(), RecruitsServerConfig.BowmanCost.get(), TITLE_BOWMAN, DESCRIPTION_BOWMAN);
    public static RecruitsHireTrade CROSSBOWMAN = new RecruitsHireTrade(ModEntityTypes.CROSSBOWMAN.getId(), RecruitsServerConfig.CrossbowmanCost.get(), TITLE_CROSSBOWMAN, DESCRIPTION_CROSSBOWMAN);

    public static RecruitsHireTrade NOMAD = new RecruitsHireTrade(ModEntityTypes.NOMAD.getId(), RecruitsServerConfig.NomadCost.get(), TITLE_NOMAD, DESCRIPTION_NOMAD);
    public static RecruitsHireTrade HORSEMAN = new RecruitsHireTrade(ModEntityTypes.HORSEMAN.getId(), RecruitsServerConfig.HorsemanCost.get(), TITLE_HORSEMAN, DESCRIPTION_HORSEMAN);

    public static RecruitsHireTrade MESSENGER = new RecruitsHireTrade(ModEntityTypes.MESSENGER.getId(),32, TITLE_MESSENGER, DESCRIPTION_MESSENGER);
    public static RecruitsHireTrade SCOUT = new RecruitsHireTrade(ModEntityTypes.SCOUT.getId(), 32, TITLE_SCOUT, DESCRIPTION_SCOUT);

    public static RecruitsHireTrade CAPTAIN = new RecruitsHireTrade(ModEntityTypes.CAPTAIN.getId(), 64, TITLE_CAPTAIN, DESCRIPTION_CAPTAIN);
    public static RecruitsHireTrade PATROL_LEADER = new RecruitsHireTrade(ModEntityTypes.PATROL_LEADER.getId(), 64, TITLE_PATROL_LEADER, DESCRIPTION_PATROL_LEADER);

    public static RecruitsHireTrade SIEGE_ENGINEER = new RecruitsHireTrade(ModEntityTypes.SIEGE_ENGINEER.getId(), 48, TITLE_SIEGE_ENGINEER, DESCRIPTION_SIEGE_ENGINEER);


    private static final Map<String, Map<Integer, List<RecruitsHireTrade>>> TRADES = new HashMap<>();

    /**
     * How a unit type grows at the Noble: {@code growth} scales the uses of its trade (the first ones, the new ones
     * on every trader level, what comes back while the Noble sleeps); {@code experience} scales the progress the Noble
     * gets for each hire. Read when used, so they can come from a config. Types without rules: 1 and 1.
     */
    public record TradeRules(java.util.function.DoubleSupplier growth, java.util.function.DoubleSupplier experience) {
    }

    private static final Map<ResourceLocation, TradeRules> RULES = new HashMap<>();

    public static void setRules(ResourceLocation entityId, java.util.function.DoubleSupplier growth, java.util.function.DoubleSupplier experience) {
        RULES.put(entityId, new TradeRules(growth, experience));
    }

    /** Uses of this unit type at the Noble compared to a recruit (1 = as many). */
    public static double getGrowth(@Nullable ResourceLocation entityId) {
        TradeRules rules = entityId == null ? null : RULES.get(entityId);
        return rules == null ? 1D : Math.max(0D, rules.growth().getAsDouble());
    }

    /** Progress of the Noble for hiring this unit type compared to a recruit (1 = as much). */
    public static double getExperience(@Nullable ResourceLocation entityId) {
        TradeRules rules = entityId == null ? null : RULES.get(entityId);
        return rules == null ? 1D : Math.max(0D, rules.experience().getAsDouble());
    }

    /**
     * {@code amount} times the growth of the unit type, rounded by chance (0.25 × 3 = 0.75: one in three of four
     * cases), so small amounts of rare units still come now and then.
     */
    public static int scaleUses(@Nullable ResourceLocation entityId, int amount, net.minecraft.util.RandomSource random) {
        double scaled = amount * getGrowth(entityId);
        int whole = (int) Math.floor(scaled);
        return whole + (random.nextDouble() < scaled - whole ? 1 : 0);
    }

    public static void registerTrades() {
        // companions (captain, commander, messenger, scout, siege engineer): fewer at once, see the config
        for (RecruitsHireTrade companion : new RecruitsHireTrade[]{CAPTAIN, PATROL_LEADER, MESSENGER, SCOUT, SIEGE_ENGINEER}) {
            setRules(companion.resourceLocation, () -> RecruitsServerConfig.NobleCompanionTradeGrowth.get(), () -> 1D);
        }

        // === Trader Type 0 ===
        addTrade("infantry", 1, RECRUIT, SHIELDMAN);
        addTrade("infantry", 2, HORSEMAN);
        addTrade("infantry", 3, CAPTAIN, PATROL_LEADER);

        // === Trader Type 1 ===
        addTrade("infantry2", 1, RECRUIT, SHIELDMAN);
        addTrade("infantry2", 2, SCOUT);
        addTrade("infantry2", 3, SIEGE_ENGINEER, MESSENGER);

        // === Trader Type 2 ===
        addTrade("ranged", 1, RECRUIT, BOWMAN);
        addTrade("ranged", 2, NOMAD);
        addTrade("ranged", 3, MESSENGER, SCOUT);

        // === Trader Type 3 ===
        addTrade("ranged2", 1, RECRUIT, CROSSBOWMAN);
        addTrade("ranged2", 2, SHIELDMAN);
        addTrade("ranged2", 3, MESSENGER, SCOUT);

    }
    public static void addTrade(String traderType, int level, RecruitsHireTrade... units) {
        TRADES.computeIfAbsent(traderType, k -> new HashMap<>())
                .put(level, Arrays.asList(units));
    }

    public static List<RecruitsHireTrade> getTrades(String traderType, int level) {
        return TRADES.getOrDefault(traderType, Collections.emptyMap())
                .getOrDefault(level, Collections.emptyList());
    }

    /**
     * Händlerstufe, auf der ein Trade freigeschaltet wird. Zuerst beim eigenen Händlertyp, sonst die niedrigste
     * Stufe über alle Typen. Unbekannte Trades (z. B. per Admin-Befehl hinzugefügt) zählen als Stufe 1.
     */
    public static int getTradeLevel(String traderType, ResourceLocation resourceLocation) {
        if (resourceLocation == null) return 1;
        Integer own = findLevel(TRADES.get(traderType), resourceLocation);
        if (own != null) return own;

        int best = Integer.MAX_VALUE;
        for (Map<Integer, List<RecruitsHireTrade>> levelMap : TRADES.values()) {
            Integer level = findLevel(levelMap, resourceLocation);
            if (level != null) best = Math.min(best, level);
        }
        return best == Integer.MAX_VALUE ? 1 : best;
    }

    /** Trader level on which this trader type offers the entity, 0 if the type does not offer it. */
    public static int getOfferLevel(String traderType, @Nullable ResourceLocation resourceLocation) {
        if (resourceLocation == null) return 0;
        Integer level = findLevel(TRADES.get(traderType), resourceLocation);
        return level == null ? 0 : level;
    }

    @Nullable
    private static Integer findLevel(@Nullable Map<Integer, List<RecruitsHireTrade>> levelMap, ResourceLocation resourceLocation) {
        if (levelMap == null) return null;
        Integer best = null;
        for (Map.Entry<Integer, List<RecruitsHireTrade>> entry : levelMap.entrySet()) {
            for (RecruitsHireTrade trade : entry.getValue()) {
                if (trade != null && resourceLocation.equals(trade.resourceLocation)) {
                    if (best == null || entry.getKey() < best) best = entry.getKey();
                }
            }
        }
        return best;
    }

    public static List<String> getAllTraderTypes() {
        List<String> list = new ArrayList<>(TRADES.keySet());
        Collections.sort(list);
        return list;
    }

    @Nullable
    public static RecruitsHireTrade getByResourceLocation(ResourceLocation resourceLocation) {
        for (Map<Integer, List<RecruitsHireTrade>> levelMap : TRADES.values()) {
            for (List<RecruitsHireTrade> tradeList : levelMap.values()) {
                for (RecruitsHireTrade trade : tradeList) {
                    if (trade != null && resourceLocation.equals(trade.resourceLocation)) {
                        return trade;
                    }
                }
            }
        }
        return null;
    }
}

