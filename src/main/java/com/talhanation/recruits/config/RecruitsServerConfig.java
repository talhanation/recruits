package com.talhanation.recruits.config;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.core.io.WritingMode;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.fml.common.Mod;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Mod.EventBusSubscriber
public class RecruitsServerConfig {
    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    public static ForgeConfigSpec SERVER;
    public static ForgeConfigSpec.BooleanValue RecruitTablesPOIReleasing;
    public static ForgeConfigSpec.BooleanValue OverrideIronGolemSpawn;
    public static ForgeConfigSpec.BooleanValue PillagerFriendlyFire;
    public static ForgeConfigSpec.BooleanValue PillagerSpawn;
    public static ForgeConfigSpec.BooleanValue PillagerAttackMonsters;
    public static ForgeConfigSpec.BooleanValue ShouldPillagersRaidNaturally;
    public static ForgeConfigSpec.BooleanValue MonstersAttackPillagers;
    public static ForgeConfigSpec.IntValue MaxSpawnRecruitsInVillage;
    public static ForgeConfigSpec.IntValue MaxRecruitsForPlayer;
    public static ForgeConfigSpec.IntValue RecruitsMaxXpForLevelUp;
    public static ForgeConfigSpec.IntValue RecruitsMaxXpLevel;
    public static ForgeConfigSpec.IntValue RecruitTrainingPlayerXpCost;
    public static ForgeConfigSpec.IntValue RecruitTrainingRecruitXp;
    public static ForgeConfigSpec.BooleanValue PillagerIncreasedCombatRange;
    public static ForgeConfigSpec.BooleanValue VindicatorSpawnItems;
    public static ForgeConfigSpec.BooleanValue PillagerSpawnItems;
    public static ForgeConfigSpec.IntValue MaxAssassinCount;
    public static ForgeConfigSpec.IntValue RecruitCost;
    public static ForgeConfigSpec.IntValue BowmanCost;
    public static ForgeConfigSpec.IntValue ShieldmanCost;
    public static ForgeConfigSpec.IntValue NomadCost;
    public static ForgeConfigSpec.IntValue HorsemanCost;
    public static ForgeConfigSpec.IntValue CrossbowmanCost;
    public static ForgeConfigSpec.ConfigValue<List<String>> TargetBlackList;
    public static ForgeConfigSpec.ConfigValue<List<String>> MountWhiteList;
    public static ForgeConfigSpec.ConfigValue<List<String>> RecruitClimbableBlocks;
    public static ForgeConfigSpec.ConfigValue<List<List<String>>> RecruitStartEquipments;
    public static ForgeConfigSpec.ConfigValue<List<List<String>>> ShieldmanStartEquipments;
    public static ForgeConfigSpec.ConfigValue<List<List<String>>> BowmanStartEquipments;
    public static ForgeConfigSpec.ConfigValue<List<List<String>>> CrossbowmanStartEquipments;
    public static ForgeConfigSpec.ConfigValue<List<List<String>>> HorsemanStartEquipments;
    public static ForgeConfigSpec.ConfigValue<List<List<String>>> NomadStartEquipments;
    public static ForgeConfigSpec.ConfigValue<List<String>> AcceptedDamagesourceImmunity;
    public static ForgeConfigSpec.ConfigValue<List<String>> FoodBlackList;
    public static ForgeConfigSpec.IntValue GovernorRecruitsPerChunk;
    public static ForgeConfigSpec.IntValue GovernorTickInterval;
    public static ForgeConfigSpec.IntValue GovernorPatrolInterval;
    public static ForgeConfigSpec.IntValue GovernorMaxPatrols;
    public static ForgeConfigSpec.DoubleValue TravelSpeedOnFoot;
    public static ForgeConfigSpec.DoubleValue TravelSpeedMounted;
    public static ForgeConfigSpec.DoubleValue TravelSpeedSiegeEngine;
    public static ForgeConfigSpec.DoubleValue TravelSpeedFactor;
    public static ForgeConfigSpec.IntValue CommanderMissingTimeout;
    public static ForgeConfigSpec.EnumValue<CommanderRisk> CommanderDefaultRisk;
    public static ForgeConfigSpec.IntValue CommanderCampDistance;
    public static ForgeConfigSpec.DoubleValue CommanderIntelNoise;
    public static ForgeConfigSpec.BooleanValue GovernorDayLoading;
    public static ForgeConfigSpec.IntValue GovernorDayMaxChunks;
    public static ForgeConfigSpec.BooleanValue GovernorDayLog;
    public static ForgeConfigSpec.IntValue GovernorPatrolDwellTicks;
    public static ForgeConfigSpec.IntValue GovernorTaxPer10Inhabitants;
    public static ForgeConfigSpec.IntValue GovernorTaxReputationPenaltyLow;
    public static ForgeConfigSpec.IntValue GovernorTaxReputationPenaltyMedium;
    public static ForgeConfigSpec.IntValue GovernorTaxReputationPenaltyHigh;
    public static ForgeConfigSpec.IntValue GovernorGarrisonBonusFromLevel;
    public static ForgeConfigSpec.IntValue GovernorGarrisonBonusPerLevel;
    public static ForgeConfigSpec.IntValue ChunkRefundPercent;
    public static ForgeConfigSpec.BooleanValue ShouldRecruitPatrolsSpawn;
    public static ForgeConfigSpec.BooleanValue ShouldPillagerPatrolsSpawn;
    public static ForgeConfigSpec.DoubleValue RecruitPatrolsSpawnChance;
    public static ForgeConfigSpec.DoubleValue PillagerPatrolsSpawnChance;
    public static ForgeConfigSpec.ConfigValue<String> RecruitCurrency;
    public static ForgeConfigSpec.BooleanValue NoDamageImmunity;
    public static ForgeConfigSpec.IntValue PillagerPatrolSpawnInterval;
    public static ForgeConfigSpec.IntValue RecruitPatrolSpawnInterval;
    public static ForgeConfigSpec.IntValue RecruitPatrolDespawnTime;
    public static ForgeConfigSpec.IntValue FactionCreationCost;
    public static ForgeConfigSpec.BooleanValue GlobalTeamFriendlyFireSetting;
    public static ForgeConfigSpec.BooleanValue GlobalTeamSeeFriendlyInvisibleSetting;
    public static ForgeConfigSpec.BooleanValue GlobalTeamSetting;
    public static ForgeConfigSpec.BooleanValue RecruitHorseUnitsHorse;
    public static ForgeConfigSpec.BooleanValue RangedRecruitsNeedArrowsToShoot;
    public static ForgeConfigSpec.BooleanValue RecruitsFieldLooting;
    public static ForgeConfigSpec.BooleanValue RecruitsChunkLoading;
    public static ForgeConfigSpec.BooleanValue UpdateCheckerServerside;
    public static ForgeConfigSpec.BooleanValue CompatCorpseMod;
    public static ForgeConfigSpec.BooleanValue UseAsyncPathfinding;
    public static ForgeConfigSpec.IntValue AsyncPathfindingThreadsCount;
    public static ForgeConfigSpec.BooleanValue UseAsyncTargetFinding;
    public static ForgeConfigSpec.IntValue MaxPlayersInFaction;
    public static ForgeConfigSpec.IntValue MaxNPCsInFaction;
    public static ForgeConfigSpec.BooleanValue ShouldFactionEditingBeAllowed;
    public static ForgeConfigSpec.BooleanValue ShouldFactionManagingBeAllowed;
    public static ForgeConfigSpec.BooleanValue AllowArrowCleaning;
    public static ForgeConfigSpec.BooleanValue RecruitsPayment;
    public static ForgeConfigSpec.IntValue RecruitsPaymentInterval;
    public static ForgeConfigSpec.IntValue RecruitsPaymentAmount;
    public static ForgeConfigSpec.EnumValue<AbstractRecruitEntity.NoPaymentAction> RecruitsNoPaymentAction;
    public static ForgeConfigSpec.BooleanValue QuickStartPillagerRaid;
    public static ForgeConfigSpec.BooleanValue BlockPlacingBreakingOnlyWhenClaimed;
    public static ForgeConfigSpec.BooleanValue ExplosionProtectionInClaims;
    public static ForgeConfigSpec.BooleanValue CascadeThePriceOfClaims;
    public static ForgeConfigSpec.IntValue ClaimingCost;
    public static ForgeConfigSpec.IntValue ChunkCost;
    public static ForgeConfigSpec.IntValue MaxClaimChunks;
    public static ForgeConfigSpec.IntValue SiegeClaimsRecruitsAmount;
    public static ForgeConfigSpec.IntValue SiegeClaimsConquerTime;
    public static ForgeConfigSpec.IntValue CaptainChaseLeash;
    public static ForgeConfigSpec.IntValue CaptainAmmoReserveVolleys;
    public static ForgeConfigSpec.BooleanValue NobleVillagerNeedsVillagers;
    public static ForgeConfigSpec.BooleanValue ShouldProfessionBlocksTrade;
    public static ForgeConfigSpec.BooleanValue NobleVillagerSpawn;
    public static ForgeConfigSpec.IntValue NobleMinInhabitants;
    public static ForgeConfigSpec.IntValue NobleInhabitantsPerAdditional;
    public static ForgeConfigSpec.IntValue NobleMaxPerVillage;
    public static ForgeConfigSpec.BooleanValue NobleReputationEnabled;
    public static ForgeConfigSpec.DoubleValue NobleCompanionTradeGrowth;
    public static ForgeConfigSpec.BooleanValue NobleQuestsEnabled;
    public static ForgeConfigSpec.BooleanValue AllowClaiming;
    public static ForgeConfigSpec.BooleanValue FogOfWarEnabled;
    public static ForgeConfigSpec.BooleanValue RecruitsStarving;
    public static ForgeConfigSpec.BooleanValue RecruitsUpdateHungerAndMorale;
    public static ForgeConfigSpec.BooleanValue SiegeRequiresOwnerOnline;

    public static ArrayList<String> TARGET_BLACKLIST = new ArrayList<>(
            Arrays.asList("minecraft:creeper", "minecraft:ghast", "minecraft:enderman", "minecraft:zombified_piglin", "corpse:corpse", "minecraft:armorstand"));
    public static ArrayList<String> FOOD_BLACKLIST = new ArrayList<>(
            Arrays.asList("minecraft:poisonous_potato", "minecraft:spider_eye", "minecraft:pufferfish"));
    public static ArrayList<String> MOUNTS = new ArrayList<>(
            Arrays.asList("minecraft:camel", "minecraft:mule", "minecraft:donkey", "minecraft:horse", "minecraft:llama", "minecraft:pig", "minecraft:boat", "minecraft:minecart", "smallships:cog", "smallships:brigg", "smallships:galley", "smallships:drakkar", "siegeweapons:catapult", "siegeweapons:ballista"));
    public static ArrayList<String> CLIMBABLE_BLOCKS = new ArrayList<>(
            Arrays.asList("minecraft:ladder", "minecraft:vine"));
    public static ArrayList<List<String>> START_EQUIPMENT_RECRUIT = new ArrayList<>(
            List.of(Arrays.asList("minecraft:wooden_sword", "", "", "", "", ""),
                    Arrays.asList("minecraft:stone_sword", "", "", "", "", "")
            ));
    public static ArrayList<List<String>> START_EQUIPMENT_SHIELDMAN = new ArrayList<>(
            List.of(Arrays.asList("minecraft:stone_sword", "minecraft:shield", "", "", "", ""),
                    Arrays.asList("minecraft:wooden_axe", "minecraft:shield", "", "", "", "")
            ));
    public static ArrayList<List<String>> START_EQUIPMENT_HORSEMAN = new ArrayList<>(
            List.of(Arrays.asList("minecraft:stone_sword", "minecraft:shield", "", "", "", ""),
                    Arrays.asList("minecraft:iron_sword", "minecraft:shield", "", "", "", "")
            ));
    public static ArrayList<List<String>> START_EQUIPMENT_BOWMAN = new ArrayList<>(
            List.of(Arrays.asList("minecraft:bow", "", "", "", "", "")
            ));
    public static ArrayList<List<String>> START_EQUIPMENT_NOMAD = new ArrayList<>(
            List.of(Arrays.asList("minecraft:bow", "", "", "", "", "")
            ));
    public static ArrayList<List<String>> START_EQUIPMENT_CROSSBOWMAN = new ArrayList<>(
            List.of(Arrays.asList("minecraft:crossbow", "", "", "", "", "")
            ));
    public static ArrayList<String> DAMAGESOURCE = new ArrayList<>(
            Arrays.asList("inFire", "lava", "sweetBerryBush", "cactus", "lightningBolt", "inWall", "hotFloor", "outOfWorld", "drown"));//add drowning

    public static ArrayList<String> list = new ArrayList<>();

    static {
        BUILDER.comment("Recruits Config:").push("Recruits");

        UpdateCheckerServerside = BUILDER.comment("""
                        
                        UpdateCheckerServerside
                        \t(takes effect after restart)
                        \t
                        Should the client side update checker be active?
                        It is recommended to keep it enabled to receive information about new bug fixes and features.""
                        default: true""")

                .worldRestart()
                .define("UpdateCheckerServerside", true);

        RecruitCurrency = BUILDER.comment("""
                        
                        Currency
                        \t(takes effect after restart)
                        \tThe Item defined here, will be used to hire recruits. For example: ["minecraft:diamond"]\tdefault: ["minecraft:emerald"]""")
                .worldRestart()
                .define("RecruitCurrency", "minecraft:emerald");

        RecruitsMaxXpForLevelUp = BUILDER.comment("""
                        
                        Max XP a Recruit needs to Level Up.
                        \t(takes effect after restart)
                        \tdefault: 250""")
                .worldRestart()
                .defineInRange("RecruitsMaxXpForLevelUp", 250, 50, 14530);

        RecruitsMaxXpLevel = BUILDER.comment("""
                        
                        The max. Level a recruit can get.-
                        \t(takes effect after restart)
                        \tdefault: 20""")
                .worldRestart()
                .defineInRange("RecruitsMaxXpLevel", 20, 10, 1453);

        RecruitTrainingPlayerXpCost = BUILDER.comment("""
                        
                        Experience points (not levels) a player pays to train one of his recruits once ("More" menu of the recruit).
                        \t(takes effect after restart)
                        \tdefault: 20""")
                .worldRestart()
                .defineInRange("RecruitTrainingPlayerXpCost", 20, 1, 14530);

        RecruitTrainingRecruitXp = BUILDER.comment("""
                        
                        Recruit XP gained per training ("More" menu of the recruit).
                        \t(takes effect after restart)
                        \tdefault: 20""")
                .worldRestart()
                .defineInRange("RecruitTrainingRecruitXp", 20, 1, 14530);

        MaxRecruitsForPlayer = BUILDER.comment("""
                        
                        Max amount a normal player can recruit (Faction Leaders are limited to a different setting)
                        \t(takes effect after restart)
                        \tdefault: 100""")
                .worldRestart()
                .defineInRange("MaxRecruitsForPlayer", 100, 1, 1453);

        TargetBlackList = BUILDER.comment("""
                        
                        Target Blacklist
                        \t(takes effect after restart)
                        \tEntities in this list won't be targeted at all, for example: ["minecraft:creeper", "minecraft:sheep", ...]""")
                .worldRestart()
                .define("TargetBlackList", TARGET_BLACKLIST);

        FoodBlackList = BUILDER.comment("""
                        
                        List of foods that recruits should not eat. 
                        \t(takes effect after restart)
                        \tFood items in this list will not be eaten by recruits and also not be picked up from upkeep.""")
                .worldRestart()
                .define("FoodBlackList", FOOD_BLACKLIST);

        MountWhiteList = BUILDER.comment("""
                        
                        Mount Whitelist
                        \t(takes effect after restart)
                        \tONLY Entities in this list can be mounted by a recruit, for example: ["minecraft:boat", "smallships:cog", ...]""")
                .worldRestart()
                .define("MountWhitelist", MOUNTS);

        RecruitClimbableBlocks = BUILDER.comment("""
                        
                        Climbable Blocks
                        \t(takes effect after restart)
                        \tBlocks recruits can climb up and down when pathfinding. Block ids or block tags starting with #, for example: ["minecraft:ladder", "minecraft:vine", "minecraft:twisting_vines", "#minecraft:climbable"]
                        \tOpen or wooden trapdoors directly on top of a ladder (same facing) are climbable too, recruits open and close wooden ones.""")
                .worldRestart()
                .define("ClimbableBlocks", CLIMBABLE_BLOCKS);

        RecruitCost = BUILDER.comment("""
                        
                        The amount of currency required to hire a recruit.
                        \t(takes effect after restart)
                        \tdefault: 4""")
                .worldRestart()
                .defineInRange("RecruitCost", 4, 0, 1453);

        BowmanCost = BUILDER.comment("""
                        
                        The amount of currency required to hire a bowman.
                        \t(takes effect after restart)
                        \tdefault: 6""")
                .worldRestart()
                .defineInRange("BowmanCost", 6, 0, 1453);

        CrossbowmanCost = BUILDER.comment("""
                        
                        The amount of currency required to hire a crossbowman.
                        \t(takes effect after restart)
                        \tdefault: 8""")
                .worldRestart()
                .defineInRange("CrossbowmanCost", 8, 0, 1453);

        ShieldmanCost = BUILDER.comment("""
                        
                        The amount of currency required to hire a shieldman.
                        \t(takes effect after restart)
                        \tdefault: 10""")
                .worldRestart()
                .defineInRange("ShieldmanCost", 10, 0, 1453);

        HorsemanCost = BUILDER.comment("""
                        
                        The amount of currency required to hire a horseman.
                        \t(takes effect after restart)
                        \tdefault: 20""")
                .worldRestart()
                .defineInRange("HorsemanCost", 20, 0, 1453);

        NomadCost = BUILDER.comment("""
                        
                        The amount of currency required to hire a nomad.
                        \t(takes effect after restart)
                        \tdefault: 19""")
                .worldRestart()
                .defineInRange("NomadCost", 19, 0, 1453);

        RecruitsPayment = BUILDER.comment("""
                        
                        RecruitsPayment
                        \t(takes effect after restart)
                        \t
                        Should recruits need to be payed in intervals?
                        default: false""")

                .worldRestart()
                .define("RecruitsPayment", false);

        RecruitsPaymentInterval = BUILDER.comment("""
                        
                        RecruitsPaymentInterval
                        \t(takes effect after restart)
                        \t
                        The interval in minutes recruits need to be payed?
                        default: 15""")

                .worldRestart()
                .defineInRange("RecruitsPaymentInterval", 15,1,1453);
        RecruitsPaymentAmount = BUILDER.comment("""
                        
                        RecruitsPaymentAmount
                        \t(takes effect after restart)
                        \t
                        The amount of currency recruits need to be payed?
                        default: 1""")

                .worldRestart()
                .defineInRange("RecruitsPaymentAmount", 1,1,1453);

        RecruitsNoPaymentAction = BUILDER.comment("""
                        
                        RecruitsNoPaymentAction
                        \t(takes effect after restart)
                        \t
                        The action the recruits will do when they don't get payed.
                        default: MORALE_LOSS""")

                .worldRestart()
                .defineEnum("RecruitsNoPaymentAction", AbstractRecruitEntity.NoPaymentAction.MORALE_LOSS);

        RecruitHorseUnitsHorse = BUILDER.comment("""
                        
                        RecruitHorseUnitsHorse
                        \t(takes effect after restart)
                        \t
                        Should the Horse units spawn with a horse?""
                        default: true""")

                .worldRestart()
                .define("RecruitHorseUnitsHorse", true);

        RangedRecruitsNeedArrowsToShoot = BUILDER.comment("""
                        
                        RangedRecruitsNeedArrowsToShoot
                        \t(takes effect after restart)
                        \t
                        Should ranged units need arrows to shoot?
                        If enabled ranged units will resupply arrows from upkeep chest and spawn with arrows.
                        ""
                        default: false""")

                .worldRestart()
                .define("RangedRecruitsNeedArrowsToShoot", false);

        RecruitsFieldLooting = BUILDER.comment("""

                        RecruitsFieldLooting
                        \t(takes effect after restart)
                        \t
                        Should recruits loot nearby corpses (Corpse mod or RpgZ, player corpses included) when no enemies are around?
                        They take food first, then better equipment, then everything else that fits into their inventory.
                        default: true""")

                .worldRestart()
                .define("RecruitsFieldLooting", true);

        RecruitsChunkLoading = BUILDER.comment("""
                        RecruitsChunkLoading
                        \t(takes effect after restart)
                        \t
                        Should recruit-companions load chunks? Disabling would make patrolling in to unloaded chunk impossible.
                        default: true""")

                .worldRestart()
                .define("RecruitsChunkLoading", true);

        RecruitsStarving = BUILDER.comment("""
                        RecruitsStarving
                        \t(takes effect after restart)
                        \t
                        Should recruit-starve to death if their hunger drops to 0 ?
                        default: false""")

                .worldRestart()
                .define("RecruitsStarving", false);

        RecruitsUpdateHungerAndMorale = BUILDER.comment("""
                        RecruitsStarving
                        \t(takes effect after restart)
                        \t
                        Should recruits update hunger and morale state?
                        default: false""")

                .worldRestart()
                .define("RecruitsUpdateHungerAndMorale", true);
        /*
        Village Config
         */
        BUILDER.pop();
        BUILDER.comment("Recruit Village Config:").push("Villages");

        RecruitTablesPOIReleasing = BUILDER.comment("""
                        
                        Should Villager Recruits that were created with Tables release the POI for other Villagers?
                        True -> allows multiple villagers to become a recruit with one table.
                        False -> only one villager can become a recruit with one table.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("RecruitTablesPOIReleasing", true);
        NobleVillagerSpawn = BUILDER.comment("""
                        
                        Do villages elect Noble Villagers? Once per day at the villager meeting time (bell),
                        a villager of the village becomes noble (unemployed ones first, then nitwits, then the least
                        experienced), if the village has fewer nobles than its inhabitants allow (see NobleMinInhabitants).
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("NobleVillagerSpawns", true);

        NobleMinInhabitants = BUILDER.comment("""
                        
                        The first Noble Villager comes with the inhabitant after this many (villagers with a bed in the
                        village + nobles): with 7 the 8th inhabitant becomes noble.
                        \t(takes effect after restart)
                        \tdefault: 7""")
                .worldRestart()
                .defineInRange("NobleMinInhabitants", 7, 1, 1000);

        NobleInhabitantsPerAdditional = BUILDER.comment("""
                        
                        Every this many further inhabitants one more Noble Villager: with 7 / 7 the 8th, 15th, 22nd ...
                        inhabitant becomes noble.
                        \t(takes effect after restart)
                        \tdefault: 7""")
                .worldRestart()
                .defineInRange("NobleInhabitantsPerAdditional", 7, 1, 1000);

        NobleMaxPerVillage = BUILDER.comment("""
                        
                        Maximum Noble Villagers a village elects.
                        \t(takes effect after restart)
                        \tdefault: 3""")
                .worldRestart()
                .defineInRange("NobleMaxPerVillage", 3, 1, 20);

        NobleReputationEnabled = BUILDER.comment("""
                        
                        Do villages track reputation of players and factions? Reputation changes recruit prices,
                        how fast the Noble Villager rises and how many jobless villagers a hire needs. Only a hostile
                        village refuses to trade.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("NobleReputationEnabled", true);

        NobleCompanionTradeGrowth = BUILDER.comment("""
                        
                        How many companions (captain, commander, messenger, scout, siege engineer) a Noble Villager
                        offers compared to recruits: their uses at the start, the new uses on every trader level and
                        what comes back while he sleeps. 0.25 = a quarter of it.
                        \t(takes effect after restart)
                        \tdefault: 0.25""")
                .worldRestart()
                .defineInRange("NobleCompanionTradeGrowth", 0.25D, 0D, 1D);

        NobleQuestsEnabled = BUILDER.comment("""
                        
                        Do Noble Villagers offer simple daily quests (delivery, monster hunt, bounty)?
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("NobleQuestsEnabled", true);

        NobleVillagerNeedsVillagers = BUILDER.comment("""
                        
                        Does the Noble Villager need Villagers in the area to spawn a Recruit?
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("NobleVillagerNeedsVillagers", true);

        ShouldProfessionBlocksTrade = BUILDER.comment("""
                        
                        Should Recruits Profession Blocks be traded by Villagers?
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("ShouldProfessionBlocksTrade", false);

        OverrideIronGolemSpawn = BUILDER.comment("""
                        
                        Should Recruits instead of Iron Golems spawn in Villages 
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("OverrideIronGolemSpawn", true);

        MaxSpawnRecruitsInVillage = BUILDER.comment("""
                        
                        Max Recruits in a Village Chunk to Spawn
                        \t(takes effect after restart)
                        \tdefault: 1""")
                .worldRestart()
                .defineInRange("MaxSpawnRecruitsInVillage", 1, 1, 1453);

         /*
        Equipment Config
         */
        BUILDER.pop();
        BUILDER.comment("Recruits Equipment Config:").push("Equipments");
        BUILDER.comment("""
                
                Following lists will be used to generate starting armor for different recruit types. Each recruit will be equipped according to a random equipment-set defined below.
                
                To create a equipment-set note the following order: ["main-hand", "off-hand", "feet", "legs", "chest", "head"]
                Each set has ONLY 6 entries. Each set is separated with square brackets: RecruitStartEquipments=[[1], [2], [3], ...].
                For example, the following configuration will randomize newly spawned recruits either 1 or 2:
                    1. full leather armor set with wooden sword and shield.
                    2. only gold sword.
                
                    RecruitStartEquipments=[["minecraft:wooden_sword", "minecraft:shield","minecraft:leather_boots","minecraft:leather_leggings","minecraft:leather_chestplate", "minecraft:leather_helmet"], ["minecraft:gold_sword", "", "", "", "", ""]]
                
                There is no limit of armor-sets and modded armor / weapons are also compatible. The mod item-id can be accessed with /give-command.    
                """);
        RecruitStartEquipments = BUILDER.comment("""   
                        
                        Recruit Start Equipments
                        Default:  [["minecraft:wooden_sword", "", "", "", "", ""], ["minecraft:stone_sword", "", "", "", "", ""]]
                        """)
                .worldRestart()
                .define("RecruitStartEquipments", START_EQUIPMENT_RECRUIT);

        ShieldmanStartEquipments = BUILDER.comment("""
                        
                        Shieldman Start Equipments
                        Default: [["minecraft:stone_sword", "minecraft:shield", "", "", "", ""], ["minecraft:wooden_axe", "minecraft:shield", "", "", "", ""]]
                        """)
                .worldRestart()
                .define("ShieldmanStartEquipments", START_EQUIPMENT_SHIELDMAN);

        BowmanStartEquipments = BUILDER.comment("""
                        
                        Bowman Start Equipments
                        Default: [["minecraft:bow", "", "", "", "", ""]]
                        """)
                .worldRestart()
                .define("BowmanStartEquipments", START_EQUIPMENT_BOWMAN);

        CrossbowmanStartEquipments = BUILDER.comment("""
                        
                        Crossbowman Start Equipments
                        Default: [["minecraft:crossbow", "", "", "", "", ""]]
                        """)
                .worldRestart()
                .define("CrossbowmanStartEquipments", START_EQUIPMENT_CROSSBOWMAN);

        HorsemanStartEquipments = BUILDER.comment("""
                        
                        Horseman Start Equipments
                        Default: [["minecraft:stone_sword", "minecraft:shield", "", "", "", ""], ["minecraft:iron_sword", "minecraft:shield", "", "", "", ""]]
                        """)
                .worldRestart()
                .define("HorsemanStartEquipments", START_EQUIPMENT_HORSEMAN);

        NomadStartEquipments = BUILDER.comment("""
                        
                        Nomad Start Equipments
                        Default: [["minecraft:bow", "", "", "", "", ""]]
                        """)
                .worldRestart()
                .define("NomadStartEquipments", START_EQUIPMENT_NOMAD);

        /*
        Pillager Config
         */

        BUILDER.pop();
        BUILDER.comment("Monster and Pillager Config:").push("Hostiles");

        PillagerFriendlyFire = BUILDER.comment("""
                        
                        Should Pillagers do friendly fire
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("PillagerFriendlyFire", true);

        PillagerSpawn = BUILDER.comment("""
                        
                        Should Pillagers spawn naturally
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("PillagerSpawn", false);

        PillagerAttackMonsters = BUILDER.comment("""
                        
                        Should Pillagers attack Monsters
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("PillagerAttackMonsters", false);

        MonstersAttackPillagers = BUILDER.comment("""
                        
                        Should Monsters attack Pillagers
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("MonstersAttackPillagers", false);

        ShouldPillagersRaidNaturally = BUILDER.comment("""
                        
                        Should Pillagers attack all Living
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("ShouldPillagersRaidNaturally", false);

        PillagerIncreasedCombatRange = BUILDER.comment("""
                        
                        Should Pillagers have increased Combat Range, so they can shoot from far away.
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("PillagerIncreasedCombatRange", false);

        VindicatorSpawnItems = BUILDER.comment("""
                        
                        Should Vindicators can spawn with shield and sword and AI to use these.
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("VindicatorSpawnItems", false);

        PillagerSpawnItems = BUILDER.comment("""
                        
                        Should Pillagers can spawn with shield and sword and AI to use these.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("PillagerSpawnItems", false);

        QuickStartPillagerRaid = BUILDER.comment("""
                        
                        Should the player that burns a ominous banner item get the "Bad Omen" effect?
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("QuickStartPillagerRaid", true);

        /*
        Patrol Config
         */

        BUILDER.pop();
        BUILDER.comment("Recruit Patrols Config:").push("Patrols");

        ShouldRecruitPatrolsSpawn = BUILDER.comment("""
                        
                        Should Recruits spawn as Patrols in the world?
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("ShouldRecruitPatrolsSpawn", true);

        RecruitPatrolsSpawnChance = BUILDER.comment("""
                        
                        Chance that a Recruit Patrol can spawn. (higher values = higher chance to spawn)
                        \t(takes effect after restart)
                        \tdefault: 15.0""")
                .worldRestart()
                .defineInRange("RecruitPatrolsSpawnChance", 15.0D, 0.0D, 100.0D);

        RecruitPatrolSpawnInterval = BUILDER.comment("""
                        
                        The interval in minutes a Recruit Patrol and Caravan can spawn.
                        \t(takes effect after restart)
                        \tdefault: 30""")
                .worldRestart()
                .defineInRange("RecruitPatrolSpawnInterval", 30, 1, 60);

        RecruitPatrolDespawnTime = BUILDER.comment("""
                        
                        The time in minutes a Recruit Patrol and Caravan will despawn.
                        \t(takes effect after restart)
                        \tdefault: 45""")
                .worldRestart()
                .defineInRange("RecruitPatrolDespawnTime", 45, 1, 1453);


        ShouldPillagerPatrolsSpawn = BUILDER.comment("""
                        
                        Should modded Pillager Patrols spawn in the world?
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("ShouldPillagerPatrolsSpawn", false);

        PillagerPatrolsSpawnChance = BUILDER.comment("""
                        
                        Chance that a modded Pillager Patrol can spawn. (higher values = higher chance to spawn)
                        \t(takes effect after restart)
                        \tdefault: 25.0""")
                .worldRestart()
                .defineInRange("PillagerPatrolsSpawnChance", 25.0D, 0.0D, 100.0D);

        PillagerPatrolSpawnInterval = BUILDER.comment("""
                        
                        The interval in minutes a Pillager Patrol can spawn.
                        \t(takes effect after restart)
                        \tdefault: 45""")
                .worldRestart()
                .defineInRange("PillagerPatrolSpawnInterval", 45, 1, 60);


        /*
        MaxAssassinCount = BUILDER.comment("\n" +"WIP: Max Assassins to buy from the Assassin Leader" + "\n" +
                        "\t" + "(takes effect after restart)" + "\n" +
                        "\t" + "default: 16")
                .worldRestart()
                .defineInRange("MaxAssassinCount", 16, 1, 64);

         */

        BUILDER.pop();
        BUILDER.comment("Captain Config:").push("Captain");

        CaptainChaseLeash = BUILDER.comment("""

                        Blocks a captain chases a ship away from the spot where the fight began before he lets it go.
                        \tdefault: 160""")
                .defineInRange("CaptainChaseLeash", 160, 16, 1000);

        CaptainAmmoReserveVolleys = BUILDER.comment("""

                        Broadsides per side a captain keeps in the hold for his retreat.
                        \tdefault: 1""")
                .defineInRange("CaptainAmmoReserveVolleys", 1, 0, 10);

        BUILDER.pop();
        BUILDER.comment("General Damage Config:").push("Damage");

        NoDamageImmunity = BUILDER.comment("""
                        No damage Immunity
                        \tShould Immunity between hits be disabled?
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("NoDamageImmunity", false);

        AcceptedDamagesourceImmunity = BUILDER.comment("""
                        List of damagesource that accept immunity 
                        \t(takes effect after restart)
                        \tDamagesource in this list will apply a immunity of 0.5s to the entity like normal.""")
                .worldRestart()
                .define("AcceptedDamagesourceImmunity", DAMAGESOURCE);
       /*
        Teams Config
        */

        BUILDER.pop();
        BUILDER.comment("Recruit Faction Config:").push("Factions");

        FactionCreationCost = BUILDER.comment("""
                        
                        The amount of currency needed to create a faction. Set 0 to disable.
                        \t(takes effect after restart)
                        \tdefault: 10""")
                .worldRestart()
                .defineInRange("FactionCreationCost", 10, 0, 1453);

        MaxPlayersInFaction = BUILDER.comment("""

                        The amount of players allowed in a faction. Set 0 for infinite.
                        \t(takes effect after restart)
                        \tdefault: 5""")
                .worldRestart()
                .defineInRange("MaxPlayersInFaction", 5, 0, 1453);

        MaxNPCsInFaction = BUILDER.comment("""

                        The amount of recruits allowed in a faction. Set 0 for infinite.
                        \t(takes effect after restart)
                        \tdefault: 500""")
                .worldRestart()
                .defineInRange("MaxNPCsInFaction", 500, 0, 1453);

        ShouldFactionEditingBeAllowed = BUILDER.comment("""

                        Should editing the faction be allowed by their leaders. (Editing Faction Colors, Name ,...)
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("ShouldFactionEditingBeAllowed", true);

        ShouldFactionManagingBeAllowed = BUILDER.comment("""

                        Should managing the faction be allowed by their leaders. (Add/Remove Players...)
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("ShouldFactionManagingBeAllowed", true);


        BUILDER.comment("Global Faction/Team Settings")

                .push("Global Faction/Team Settings");

        GlobalTeamSetting = BUILDER.comment("""
                        
                        Should Recruits override following team settings on world start for all factions?
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("GlobalTeamSetting", true);

        GlobalTeamFriendlyFireSetting = BUILDER.comment("""
                        Override Friendly fire true/false for all factions on world start
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("GlobalTeamFriendlyFireSetting", false);

        GlobalTeamSeeFriendlyInvisibleSetting = BUILDER.comment("""
                        Override SeeFriendlyInvisible true/false for all factions on world start.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("GlobalTeamSeeFriendlyInvisibleSetting", true);

        BUILDER.pop();
        BUILDER.pop();
        BUILDER.comment("Recruit Mod compatibility Config:").push("Compat");

        CompatCorpseMod = BUILDER.comment("""
                        This feature is only possible when corpse-mod is installed. Not possible when rpgz-mod is loaded.
                        Should recruits spawn corpse of corpse-mod when dead?.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("CompatCorpseMod", true);

        BUILDER.pop();
        BUILDER.comment("Recruit Mod performance Config:").push("Performance");

        AllowArrowCleaning = BUILDER.comment("""
                        This feature is cleans up unnecessary Arrows from ground that are eating client and server performance.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("AllowArrowCleaning", true);

        /*
         Async things config
         */

        BUILDER.comment("Async Settings").push("Async");

        UseAsyncPathfinding = BUILDER.comment("""
                        Use asynchronous pathfinding run on multithread executor.
                        Improves TPS on huge numbers of recruits (and somehow FPS) a lot,
                            but useless if machine has only one physical core available.
                        Can lead to some small delays in path finding.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("UseAsyncPathfinding", true);

        AsyncPathfindingThreadsCount = BUILDER.comment("""
                        How much threads to use for pathfinding.
                        Needs to be calibrated manually.
                        Usually good value is n/4, where n is amount of logical cores (threads) you have on CPU.
                        \t(takes effect after restart)
                        \tdefault: 1""")
                .worldRestart()
                .defineInRange("AsyncPathfindingThreadsCount", 1, 1, Runtime.getRuntime().availableProcessors());

        BUILDER.pop();
        BUILDER.pop();
        BUILDER.comment("Claiming Config:").push("Claiming");

        AllowClaiming = BUILDER.comment("""
                        Should the claiming feature be allowed?
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("AllowClaiming", true);

        ClaimingCost = BUILDER.comment("""
                        The amount of currency that claiming a 5x5 area of chunk should cost.
                        \t(takes effect after restart)
                        \tdefault: 64""")
                .worldRestart()
                .defineInRange("ClaimingCost", 64, 0, 1453);

        ChunkCost = BUILDER.comment("""
                        The amount of currency that increasing the claim by a chunk should cost.
                        \t(takes effect after restart)
                        \tdefault: 20""")
                .worldRestart()
                .defineInRange("ChunkCost", 15, 0, 1453);

        ChunkRefundPercent = BUILDER.comment("""
                        How many percent of the chunk price (ChunkCost) are paid back when a chunk is removed from a claim on the world map.
                        \t(takes effect after restart)
                        \tdefault: 50""")
                .worldRestart()
                .defineInRange("ChunkRefundPercent", 50, 0, 100);

        MaxClaimChunks = BUILDER.comment("""
                        The maximum amount of chunks a single claim territory can contain.
                        The default claim area is 5x5 chunks, so values below 25 are not allowed.
                        \t(takes effect after restart)
                        \tdefault: 50""")
                .worldRestart()
                .defineInRange("MaxClaimChunks", 50, 25, 4096);

        CascadeThePriceOfClaims = BUILDER.comment("""
                        Should the price of claiming an area increase by the specified amount?
                        Example: 1 Faction has already one Claim, the second would cost 2 x 64 = 128.
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("CascadeThePriceOfClaims", false);

        BlockPlacingBreakingOnlyWhenClaimed = BUILDER.comment("""
                        Should block breaking and placing for players only be possible when the chunk is claimed by the faction.
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("BlockPlacingBreakingOnlyWhenClaimed", false);

        ExplosionProtectionInClaims = BUILDER.comment("""
                        Should claims be protected from explosions.
                        \t(takes effect after restart)
                        \tdefault: false""")
                .worldRestart()
                .define("ExplosionBreaksBlocksInClaims", false);

        SiegeRequiresOwnerOnline = BUILDER.comment("""
                        Should a siege only be allowed to start when the claim owner (player) is currently online?
                        If enabled and the owner is offline, attackers cannot initiate a siege.
                        \\t(takes effect after restart)
                        \\tdefault: false""")
                .worldRestart()
                .define("SiegeRequiresOwnerOnline", false);

        SiegeClaimsRecruitsAmount = BUILDER.comment("""
                        The amount of man power that is required to start a siege on a Claim.
                        \t(takes effect after restart)
                        \tdefault: 10""")
                .worldRestart()
                .defineInRange("SiegeClaimsRecruitsAmount", 10, 0, 1453);

        SiegeClaimsConquerTime = BUILDER.comment("""
                        The time in minutes that is required to conquer a Claim.
                        \t(takes effect after restart)
                        \tdefault: 10""")
                .worldRestart()
                .defineInRange("SiegeClaimsConquerTime", 10, 0, 1453);

        FogOfWarEnabled = BUILDER.comment("""
                        Should claims inside unexplored (fog-of-war) chunks be hidden on the world map?
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("FogOfWarEnabled", true);

        BUILDER.comment("Governor Config:").push("Governor");

        GovernorRecruitsPerChunk = BUILDER.comment("""
                        How many garrison recruits a Governor may command per claimed chunk.
                        \t(takes effect after restart)
                        \tdefault: 2""")
                .worldRestart()
                .defineInRange("GovernorRecruitsPerChunk", 2, 0, 64);

        GovernorGarrisonBonusFromLevel = BUILDER.comment("""
                        From this level on, every level of the Governor adds extra garrison places (see GovernorGarrisonBonusPerLevel).
                        With the defaults a Governor of level 7 has 10 extra places, level 8 has 20, and so on.
                        \t(takes effect after restart)
                        \tdefault: 7""")
                .worldRestart()
                .defineInRange("GovernorGarrisonBonusFromLevel", 7, 1, 1453);

        GovernorGarrisonBonusPerLevel = BUILDER.comment("""
                        Extra garrison places per Governor level, counted from GovernorGarrisonBonusFromLevel on.
                        \t(takes effect after restart)
                        \tdefault: 10""")
                .worldRestart()
                .defineInRange("GovernorGarrisonBonusPerLevel", 10, 0, 1453);

        GovernorTickInterval = BUILDER.comment("""
                        Interval in ticks in which the Governor distributes his garrison, checks chests and recruits.
                        \t(takes effect after restart)
                        \tdefault: 40""")
                .worldRestart()
                .defineInRange("GovernorTickInterval", 40, 20, 1200);

        GovernorPatrolInterval = BUILDER.comment("""
                        Interval in ticks in which the Governor may send a few recruits of the reserve on a patrol through all patrol points.
                        \t(takes effect after restart)
                        \tdefault: 600""")
                .worldRestart()
                .defineInRange("GovernorPatrolInterval", 600, 40, 72000);

        GovernorMaxPatrols = BUILDER.comment("""
                        Maximum number of patrols a Governor sends out at the same time.
                        \t(takes effect after restart)
                        \tdefault: 2""")
                .worldRestart()
                .defineInRange("GovernorMaxPatrols", 2, 0, 16);

        GovernorDayLoading = BUILDER.comment("""
                        Should the claim of a Governor be loaded once a day when no player is near?
                        One claim after the other, spread over the day, never two at the same time, at most 600 ticks each.
                        Then taxes, the inhabitants, the noble election and the production of the Workers addon go on without the owner.
                        \t(takes effect after restart)
                        \tdefault: true""")
                .worldRestart()
                .define("GovernorDayLoading", true);

        GovernorDayMaxChunks = BUILDER.comment("""
                        Maximum number of chunks of a claim that is loaded for the daily term of its Governor.
                        Larger claims are not loaded; their owner gets a message.
                        \t(takes effect after restart)
                        \tdefault: 1000""")
                .worldRestart()
                .defineInRange("GovernorDayMaxChunks", 1000, 0, 100000);

        GovernorDayLog = BUILDER.comment("""
                        Write the daily terms of the Governors into the server log (for tests): which claim is loaded when, how long and why it is released.
                        \tdefault: false""")
                .define("GovernorDayLog", false);

        GovernorPatrolDwellTicks = BUILDER.comment("""
                        How long in ticks a patrol stays at each patrol point before walking on to the next one.
                        \t(takes effect after restart)
                        \tdefault: 100""")
                .worldRestart()
                .defineInRange("GovernorPatrolDwellTicks", 100, 0, 72000);

        GovernorTaxPer10Inhabitants = BUILDER.comment("""
                        Currency per day and per 10 villagers for tax level 1. Level 2 doubles it, level 3 triples it.
                        \t(takes effect after restart)
                        \tdefault: 1""")
                .worldRestart()
                .defineInRange("GovernorTaxPer10Inhabitants", 1, 0, 1453);

        GovernorTaxReputationPenaltyLow = BUILDER.comment("""
                        Daily reputation loss of the claim owner in every village of the claim at tax level 1.
                        \t(takes effect after restart)
                        \tdefault: 0""")
                .worldRestart()
                .defineInRange("GovernorTaxReputationPenaltyLow", 0, 0, 100);

        GovernorTaxReputationPenaltyMedium = BUILDER.comment("""
                        Daily reputation loss of the claim owner in every village of the claim at tax level 2.
                        \t(takes effect after restart)
                        \tdefault: 1""")
                .worldRestart()
                .defineInRange("GovernorTaxReputationPenaltyMedium", 1, 0, 100);

        GovernorTaxReputationPenaltyHigh = BUILDER.comment("""
                        Daily reputation loss of the claim owner in every village of the claim at tax level 3.
                        \t(takes effect after restart)
                        \tdefault: 3""")
                .worldRestart()
                .defineInRange("GovernorTaxReputationPenaltyHigh", 3, 0, 100);

        BUILDER.pop();

        BUILDER.comment("Simulated Travel Config (messengers and other companions on a long journey):").push("Travel");

        TravelSpeedFactor = BUILDER.comment("""
                        A travelling group that no player can see is taken out of the world and only its position moves on.
                        Its speed there is the speed of its slowest member (see below), multiplied by this factor.
                        The factor makes up for the detours of a real way; above 1.0 a journey is faster when nobody watches.
                        \t(takes effect after restart)
                        \tdefault: 0.8""")
                .worldRestart()
                .defineInRange("TravelSpeedFactor", 0.8D, 0.1D, 4.0D);

        TravelSpeedOnFoot = BUILDER.comment("""
                        Speed in blocks per second of a group on foot out of the world.
                        \t(takes effect after restart)
                        \tdefault: 4.0""")
                .worldRestart()
                .defineInRange("TravelSpeedOnFoot", 4.0D, 0.5D, 40.0D);

        TravelSpeedMounted = BUILDER.comment("""
                        Speed in blocks per second of a mounted group out of the world.
                        \t(takes effect after restart)
                        \tdefault: 8.0""")
                .worldRestart()
                .defineInRange("TravelSpeedMounted", 8.0D, 0.5D, 40.0D);

        TravelSpeedSiegeEngine = BUILDER.comment("""
                        Speed in blocks per second out of the world of a group with a siege weapon or a ground cannon
                        driven by a siege engineer.
                        \t(takes effect after restart)
                        \tdefault: 2.0""")
                .worldRestart()
                .defineInRange("TravelSpeedSiegeEngine", 2.0D, 0.5D, 40.0D);

        BUILDER.pop();

        BUILDER.comment("Commander Config (the army of a commander and its morale):").push("Commander");

        CommanderMissingTimeout = BUILDER.comment("""
                        Ticks after which the owner is told that soldiers of a commander's army are missing.
                        Missing soldiers stay in the army and join again as soon as they show up.
                        \t(takes effect after restart)
                        \tdefault: 6000""")
                .worldRestart()
                .defineInRange("CommanderMissingTimeout", 6000, 200, 72000);

        CommanderDefaultRisk = BUILDER.comment("""
                        How bold commanders are in a field battle, by the ratio R of their strength to the enemy's:
                        CAUTIOUS attacks from R 1.5 and withdraws below 0.9, NORMAL 1.2 / 0.7, RISKY 0.9 / 0.5.
                        In between a commander holds his line instead of attacking.
                        \t(takes effect after restart)
                        \tdefault: NORMAL""")
                .worldRestart()
                .defineEnum("CommanderDefaultRisk", CommanderRisk.NORMAL);

        CommanderCampDistance = BUILDER.comment("""
                        How far before the border of a besieged claim the commander sets up his camp, in blocks.
                        \t(takes effect after restart)
                        \tdefault: 56""")
                .worldRestart()
                .defineInRange("CommanderCampDistance", 56, 16, 128);

        CommanderIntelNoise = BUILDER.comment("""
                        A commander knows the number of defenders of a claim only roughly: up to this share too many or too few.
                        0.25 = 20 defenders are estimated as 15 to 25. The error stays the same until he scouts again.
                        \t(takes effect after restart)
                        \tdefault: 0.25""")
                .worldRestart()
                .defineInRange("CommanderIntelNoise", 0.25D, 0.0D, 1.0D);

        BUILDER.pop();

        SERVER = BUILDER.build();
    }

    public static void loadConfig(ForgeConfigSpec spec, Path path) {
        CommentedFileConfig configData = CommentedFileConfig.builder(path)
                .sync()
                .autosave()
                .writingMode(WritingMode.REPLACE)
                .build();
        configData.load();
        spec.setConfig(configData);
    }
}

