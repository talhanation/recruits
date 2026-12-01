package com.talhanation.recruits;

import com.talhanation.recruits.compat.musketmod.IWeapon;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.*;
import com.talhanation.recruits.pathfinding.AsyncPathProcessor;
import com.talhanation.recruits.util.DelayedExecutor;
import com.talhanation.recruits.governor.GovernorOffice;
import com.talhanation.recruits.entities.ai.horse.HorseRiddenByRecruitGoal;
import com.talhanation.recruits.init.ModEntityTypes;
import com.talhanation.recruits.inventory.PromoteContainer;
import com.talhanation.recruits.network.CompanionOrders;
import com.talhanation.recruits.network.MessageOpenPromoteScreen;
import com.talhanation.recruits.world.*;
import com.talhanation.recruits.RecruitEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.horse.AbstractChestedHorse;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.scores.Team;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraftforge.event.VanillaGameEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.EntityTeleportEvent;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.NetworkHooks;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public class RecruitEvents {
    private static final Map<ServerLevel, RecruitsPatrolSpawn> RECRUIT_PATROL = new HashMap<>();
    private static final Map<ServerLevel, PillagerPatrolSpawn> PILLAGER_PATROL = new HashMap<>();
    public static RecruitsPlayerUnitManager recruitsPlayerUnitManager;
    public static RecruitsGroupsManager recruitsGroupsManager;
    public static RecruitsCompanionManager recruitsCompanionManager;
    public static SimulatedTravelManager simulatedTravelManager;

    public static MinecraftServer server;
    public static HashMap<Integer, EntityType<? extends AbstractRecruitEntity>> entitiesByProfession = new HashMap<>() {
        {
            put(0, ModEntityTypes.MESSENGER.get());
            put(1, ModEntityTypes.SCOUT.get());
            put(2, ModEntityTypes.SIEGE_ENGINEER.get());
            put(3, ModEntityTypes.CAPTAIN.get());
            put(4, ModEntityTypes.PATROL_LEADER.get());
            put(6, ModEntityTypes.GOVERNOR.get());
        }
    };

    /** Level a recruit needs to be promoted to this profession (same index as {@link #entitiesByProfession}), -1 = not promotable. */
    public static int getPromotionLevel(int profession) {
        return switch (profession) {
            case 0, 1 -> 2; // messenger, scout
            case 2 -> 3;    // siege engineer
            case 3, 4 -> 5; // captain, patrol leader
            case 6 -> 7;    // governor
            default -> -1;
        };
    }

    /** Promotion level of a companion type, -1 if the type is no companion. */
    public static int getPromotionLevel(EntityType<?> type) {
        for (Map.Entry<Integer, EntityType<? extends AbstractRecruitEntity>> entry : entitiesByProfession.entrySet()) {
            if (entry.getValue() == type) return getPromotionLevel(entry.getKey());
        }
        return -1;
    }

    public static void promoteRecruit(AbstractRecruitEntity recruit, int profession, String name, ServerPlayer player) {
        RecruitEvent.Promoted promoteEvent = new RecruitEvent.Promoted(recruit, profession, name, player);
        MinecraftForge.EVENT_BUS.post(promoteEvent);
        if (promoteEvent.isCanceled()) return;

        EntityType<? extends AbstractRecruitEntity> companionType = entitiesByProfession.get(profession);
        if (companionType == null) return;

        // Governor: any own recruit; the claim is chosen in the Governor screen (or taken right away
        // if he stands in an own claim without Governor)
        if (profession == 6 && !GovernorOffice.canPromote(recruit, player)) return;

        // empty name field: keep the name of the recruit
        if (name == null || name.isBlank()) name = recruit.getName().getString();

        AbstractRecruitEntity abstractRecruit = companionType.create(recruit.getCommandSenderWorld());
        if (abstractRecruit instanceof GovernorEntity governor) {
            governor.setCustomName(Component.literal(name));
            governor.copyPosition(recruit);
            governor.applyRecruitValues(recruit);
            governor.setOwnerName(player.getName().getString());
            GovernorOffice.setupPromoted(governor, recruit, player);
            return;
        }
        if (abstractRecruit instanceof ICompanion companion) {
            abstractRecruit.setCustomName(Component.literal(name));
            abstractRecruit.copyPosition(recruit);
            companion.applyRecruitValues(recruit);
            companion.setOwnerName(player.getName().getString());

            UUID groupUUID = recruit.getGroup();

            recruit.discard();
            abstractRecruit.getCommandSenderWorld().addFreshEntity(abstractRecruit);

            if (groupUUID != null && !recruit.getCommandSenderWorld().isClientSide()) {
                ServerLevel serverLevel = (ServerLevel) abstractRecruit.getCommandSenderWorld();
                recruitsGroupsManager.addMember(groupUUID, abstractRecruit.getUUID(), serverLevel);
                recruitsGroupsManager.removeMember(groupUUID, recruit.getUUID(), serverLevel);

                recruitsGroupsManager.broadCastGroupsToPlayer(player);
            }

        }
    }

    public static void openPromoteScreen(Player player, AbstractRecruitEntity recruit) {
        if (player instanceof ServerPlayer) {
            NetworkHooks.openScreen((ServerPlayer) player, new MenuProvider() {
                @Override
                public @NotNull Component getDisplayName()  {
                    return recruit.getName();
                }

                @Override
                public AbstractContainerMenu createMenu(int i, @NotNull Inventory playerInventory, @NotNull Player playerEntity) {
                    return new PromoteContainer(i, playerEntity, recruit);
                }
            }, packetBuffer -> {
                packetBuffer.writeUUID(recruit.getUUID());
            });
        } else {
            Main.SIMPLE_CHANNEL.sendToServer(new MessageOpenPromoteScreen(player, recruit.getUUID()));
        }
    }

    public static void handleGroupBackwardCompatibility(AbstractRecruitEntity recruit, int oldGroupNumber) {
        if(recruit.getCommandSenderWorld().isClientSide()) return;
        if(recruit.getOwner() != null){
            ServerPlayer serverPlayer = (ServerPlayer) recruit.getOwner();
            String name = "Group " + oldGroupNumber;
            RecruitsGroup group = recruitsGroupsManager.getPlayersGroupByName(serverPlayer, name);
            if(group == null){
                group = new RecruitsGroup(name, serverPlayer, 0);
            }
            recruit.setGroupUUID(group.getUUID());
            group.addMember(recruit.getUUID());
            recruitsGroupsManager.addOrUpdateGroup(server.overworld(), serverPlayer, group);

            recruitsGroupsManager.broadCastGroupsToPlayer(serverPlayer);
        }
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        server = event.getServer();

        recruitsPlayerUnitManager = new RecruitsPlayerUnitManager();
        recruitsPlayerUnitManager.load(server.overworld());

        recruitsGroupsManager = new RecruitsGroupsManager();
        recruitsGroupsManager.load(server.overworld());

        recruitsCompanionManager = new RecruitsCompanionManager();
        recruitsCompanionManager.load(server.overworld());
        CompanionOrders.clearDrafts();

        simulatedTravelManager = new SimulatedTravelManager();
        simulatedTravelManager.load(server.overworld());
    }

    /** A leader on a mission whose chunk is about to go is taken out of the world before he is saved into it. */
    @SubscribeEvent
    public void onChunkTicketLevel(net.minecraftforge.event.level.ChunkTicketLevelUpdatedEvent event) {
        if (simulatedTravelManager == null) return;
        simulatedTravelManager.onChunkLevelChanged(event.getLevel(), event.getChunkPos(), event.getOldTicketLevel(), event.getNewTicketLevel());
    }

    /** Simulated journeys run on the server tick, not the level tick: they go on while no dimension ticks. */
    @SubscribeEvent
    public void onServerTickTravel(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || simulatedTravelManager == null) return;
        simulatedTravelManager.tick(event.getServer());
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        // start() hier und nicht in ServerStartingEvent:
        // ServerStartingEvent feuert bevor die Levels initialisiert sind — server.overworld()
        // kann dort eine NPE werfen und würde start() nie erreichen lassen.
        // ServerStartedEvent garantiert dass alle Levels geladen sind und der Executor
        // vor dem ersten Entity-Tick bereit ist.
        AsyncPathProcessor.start();
    }


    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        recruitsPlayerUnitManager.save(server.overworld());

        recruitsGroupsManager.save(server.overworld());

        // Fix: Async-Executor sauber herunterfahren damit der Server nicht hängt
        AsyncPathProcessor.shutdown();
    }

    @SubscribeEvent
    public void onWorldSave(LevelEvent.Save event){
        recruitsPlayerUnitManager.save(server.overworld());
        recruitsGroupsManager.save(server.overworld());
    }

    @SubscribeEvent
    public void onPlayerJoin(EntityJoinLevelEvent event){
        if(event.getLevel().isClientSide()) return;

        if(event.getEntity() instanceof Player player){
            recruitsPlayerUnitManager.broadCastUnitInfoToPlayer(player);

            recruitsGroupsManager.broadCastGroupsToPlayer(player);
        }
        else if(event.getEntity() instanceof AbstractRecruitEntity recruit && RecruitsCompanionManager.isCompanion(recruit) && recruitsCompanionManager != null){
            recruitsCompanionManager.update(recruit, true);
        }
    }

    @SubscribeEvent
    public void onTeleportEvent(EntityTeleportEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && !(event instanceof EntityTeleportEvent.EnderPearl) && !(event instanceof EntityTeleportEvent.ChorusFruit) && !(event instanceof EntityTeleportEvent.EnderEntity)) {
            double targetX = event.getTargetX();
            double targetY = event.getTargetY();
            double targetZ = event.getTargetZ();
            UUID player_uuid = player.getUUID();

            List<AbstractRecruitEntity> recruits = player.getCommandSenderWorld().getEntitiesOfClass(
                    AbstractRecruitEntity.class,
                    player.getBoundingBox()
                            .inflate(64, 32, 64),
                    recruit -> recruit.isAlive() && recruit.getFollowState() == 1 && recruit.getOwnerUUID().equals(player_uuid)
            );

            recruits.forEach(recruit -> recruit.teleportTo(targetX, targetY, targetZ));
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.LevelTickEvent event) {
        if (!event.level.isClientSide && event.level instanceof ServerLevel serverWorld) {
            if (RecruitsServerConfig.ShouldRecruitPatrolsSpawn.get()) {
                RECRUIT_PATROL.computeIfAbsent(serverWorld,
                        serverLevel -> new RecruitsPatrolSpawn(serverWorld));
                RecruitsPatrolSpawn spawner = RECRUIT_PATROL.get(serverWorld);
                spawner.tick();
            }

            if (RecruitsServerConfig.ShouldPillagerPatrolsSpawn.get()) {
                PILLAGER_PATROL.computeIfAbsent(serverWorld,
                        serverLevel -> new PillagerPatrolSpawn(serverWorld));
                PillagerPatrolSpawn pillagerSpawner = PILLAGER_PATROL.get(serverWorld);
                pillagerSpawner.tick();
            }

            // Treaty expiry check (every 20 ticks = 1 second)
            if (serverWorld.getGameTime() % 20 == 0 && FactionEvents.recruitsTreatyManager != null) {
                FactionEvents.recruitsTreatyManager.tick(serverWorld);
            }
        }
    }

    public static void serverSideRecruitGroup(ServerLevel level){
        List<AbstractRecruitEntity> recruitList = new ArrayList<>();
        for(Entity entity : level.getEntities().getAll()){
            if(entity instanceof AbstractRecruitEntity recruit)
                recruitList.add(recruit);
        }
        for(AbstractRecruitEntity recruit : recruitList){
            recruit.needsGroupUpdate = true;
        }

        recruitsGroupsManager.save(level);
    }

    private static final Set<Projectile> canceledProjectiles = new HashSet<>();

    @SubscribeEvent
    public void onProjectileImpact(ProjectileImpactEvent event) {
        Entity entity = event.getEntity();
        HitResult rayTrace = event.getRayTraceResult();

        if (canceledProjectiles.contains(entity)) {
            return;
        }

        if (!(entity instanceof Projectile projectile)) {
            return;
        }
        Entity owner = projectile.getOwner();

        if(owner == null) return;

        if (rayTrace.getType() != HitResult.Type.ENTITY) {
            return;
        }

        Entity impactEntity = ((EntityHitResult) rayTrace).getEntity();
        String encode = impactEntity.getEncodeId();
        if (encode != null && encode.contains("corpse:corpse")) {
            event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
            return;
        }

        if (!(impactEntity instanceof LivingEntity impactLiving)) {
            return;
        }

        if (projectile instanceof AbstractArrow arrow && arrow.getPierceLevel() > 0) {

            if (owner instanceof LivingEntity livingOwner && !canAttack(livingOwner, impactLiving)) {
                event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
                canceledProjectiles.add(projectile);
                return;
            }
        }

        if (owner instanceof AbstractRecruitEntity recruit) {

            if (impactLiving instanceof Animal animal) {
                Entity passenger = animal.getFirstPassenger();
                if (passenger instanceof AbstractRecruitEntity passengerRecruit) {
                    if (!canAttack(recruit, passengerRecruit)) {

                        event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
                        return;
                    }
                }
                else if (passenger instanceof Player player) {
                    if (!canAttack(recruit, player)) {

                        event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
                        return;
                    }
                }
            }

            if (!canAttack(recruit, impactLiving)) {
                event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
                return;
            }
            else {
                recruit.addXp(2);
                recruit.checkLevel();
            }
        }

        if (owner instanceof AbstractIllager illager && !RecruitsServerConfig.PillagerFriendlyFire.get()) {
            if (illager.isAlliedTo(impactLiving)) {
                event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
                canceledProjectiles.add(projectile);
                return;
            }
        }

        if (owner instanceof Player player) {
            if (!canHarmTeam(player, impactLiving)) {
                event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
                return;
            }
        }
    }

    @SubscribeEvent
    public void onEntityLeaveWorld(EntityLeaveLevelEvent event) {
        if(event.getLevel().isClientSide()) return;

        Entity entity = event.getEntity();
        if (entity instanceof AbstractTravelEntity traveller && simulatedTravelManager != null) {
            // died or was discarded on the way: nobody has to look for him. Out of the world he leaves as CHANGED_DIMENSION.
            Entity.RemovalReason reason = traveller.getRemovalReason();
            if (reason != null && reason.shouldDestroy()) simulatedTravelManager.untrack(traveller.getUUID());
        }

        if (entity instanceof Projectile projectile) {
            canceledProjectiles.remove(projectile);
        }
        else if (entity instanceof AbstractRecruitEntity recruit && RecruitsCompanionManager.isCompanion(recruit) && recruitsCompanionManager != null) {
            Entity.RemovalReason reason = recruit.getRemovalReason();
            // killed or discarded: gone for good. Unloaded: keep the record. Changed dimension: the copy joins there.
            if (reason != null && reason.shouldDestroy()) recruitsCompanionManager.remove(recruit.getUUID());
            else if (reason != Entity.RemovalReason.CHANGED_DIMENSION) recruitsCompanionManager.update(recruit, false);
        }
    }

    @SubscribeEvent
    public void onPlayerInteractWithCaravan(PlayerInteractEvent.EntityInteract entityInteract) {
        if(entityInteract.getLevel().isClientSide()) return;

        Player player = entityInteract.getEntity();
        Entity interacting = entityInteract.getTarget();

        if (interacting instanceof AbstractChestedHorse chestedHorse) {
            CompoundTag nbt = chestedHorse.getPersistentData();
            if (!nbt.contains("Caravan") || !chestedHorse.hasChest()) {
                return;
            }

            player.getCommandSenderWorld().getEntitiesOfClass(
                    AbstractRecruitEntity.class,
                    player.getBoundingBox().inflate(64F),
                    (recruit) -> !recruit.isOwned() &&
                            (recruit.getName().getString().equals("Caravan Leader") ||
                                    recruit.getName().getString().equals("Caravan Guard"))
            ).forEach((recruit) -> recruit.setTarget(player));
        }
    }

    @SubscribeEvent
    public void onLivingHurt(LivingHurtEvent event) {
        if(event.getEntity().getCommandSenderWorld().isClientSide()) return;

        if (Main.isMusketModLoaded) {
            Entity sourceEntity = event.getSource().getEntity();
            if (sourceEntity instanceof AbstractRecruitEntity owner && IWeapon.isMusketModWeapon(owner.getMainHandItem())) {
                Entity target = event.getEntity();
                if (target instanceof LivingEntity impactEntity) {

                    if (!canAttack(owner, impactEntity)) {
                        event.setCanceled(true);
                    } else {
                        owner.addXp(2);
                        owner.checkLevel();
                    }
                }
            }
        }

        Entity target = event.getEntity();
        Entity source = event.getSource().getEntity();
        if (source instanceof LivingEntity sourceEntity) {
            alertTeam(target, sourceEntity);
        }
    }

    /** Recruits of the hit one's team within 32 blocks, that have nothing to fight yet, turn on the attacker. */
    public static void alertTeam(Entity target, LivingEntity attacker) {
        if (target.getTeam() == null) return;

        target.getCommandSenderWorld().getEntitiesOfClass(
                AbstractRecruitEntity.class,
                target.getBoundingBox().inflate(32D),
                (recruit) -> recruit.getTarget() == null &&
                        recruit.getTeam() != null &&
                        recruit.getTeam().equals(target.getTeam())
        ).forEach((recruit) -> recruit.setTarget(attacker));
    }

    /**
     * A captained ship taking a hit: Small Ships books a hull hit with GameEvent.ENTITY_DAMAGE at the ship
     * (cause: the attacker), every projectile hit - rigging and masts too - with PROJECTILE_LAND at the point
     * it struck (cause: the projectile). Ships are no LivingEntity, so no LivingHurtEvent fires for them.
     */
    @SubscribeEvent
    public void onVanillaGameEvent(VanillaGameEvent event) {
        GameEvent gameEvent = event.getVanillaEvent();
        if (gameEvent != GameEvent.ENTITY_DAMAGE && gameEvent != GameEvent.PROJECTILE_LAND) return;
        if (event.getLevel().isClientSide()) return;
        CaptainEntity.onShipGameEvent(event.getLevel(), event.getEventPosition(), event.getCause(), gameEvent == GameEvent.PROJECTILE_LAND);
    }

    private static final double DAMAGE_THRESHOLD_PERCENTAGE = 0.75;

    @SubscribeEvent
    public void onLivingAttack(LivingAttackEvent event) {
        if(event.getEntity().getCommandSenderWorld().isClientSide()) return;

        Entity target = event.getEntity();
        Entity source = event.getSource().getEntity();

        // the mount of a messenger on his way is as untouchable as he is
        for (Entity passenger : target.getPassengers()) {
            if (passenger instanceof MessengerEntity messenger && messenger.isUntouchable()) {
                event.setCanceled(true);
                return;
            }
        }

        if (!target.getCommandSenderWorld().isClientSide() && target instanceof LivingEntity livingTarget && source instanceof LivingEntity livingSource) {
            if (!canAttack(livingSource, livingTarget)){
                event.setCanceled(true);
            }
            else{
                handleSignificantDamage(livingSource, livingTarget, event.getAmount(), (ServerLevel) livingTarget.getCommandSenderWorld());
            }
        }
    }

    private void handleSignificantDamage(LivingEntity attacker, LivingEntity target, double damage, ServerLevel level) {
        Team attackerTeam = attacker.getTeam();
        Team targetTeam = target.getTeam();

        if (attackerTeam == null || targetTeam == null) return;


        double newHealth = target.getHealth() - damage;
        double damageThreshold = target.getMaxHealth() * DAMAGE_THRESHOLD_PERCENTAGE;


        if (newHealth < damageThreshold) {
            setTeamsAsEnemies(attackerTeam, targetTeam, level);
        }
    }

    private void setTeamsAsEnemies(Team attackerTeam, Team targetTeam, ServerLevel level) {
        String attackerTeamName = attackerTeam.getName();
        String targetTeamName = targetTeam.getName();

        if (FactionEvents.recruitsDiplomacyManager != null) {
            FactionEvents.recruitsDiplomacyManager.setRelation(attackerTeamName, targetTeamName,
                    RecruitsDiplomacyManager.DiplomacyStatus.ENEMY, level);
            FactionEvents.recruitsDiplomacyManager.setRelation(targetTeamName, attackerTeamName,
                    RecruitsDiplomacyManager.DiplomacyStatus.ENEMY, level);
        }
    }

    @SubscribeEvent
    public void onHorseJoinWorld(EntityJoinLevelEvent event) {
        Entity entity = event.getEntity();

        if (entity instanceof AbstractHorse horse) {
            horse.goalSelector.addGoal(0, new HorseRiddenByRecruitGoal(horse));
        }
    }

    public static boolean canAttack(LivingEntity attacker, LivingEntity target) {
        if (target == null || !target.isAlive()) return false;

        if (target instanceof Player player) {
            return canAttackPlayer(attacker, player);
        } else if (target instanceof AbstractRecruitEntity targetRecruit) {
            return canAttackRecruit(attacker, targetRecruit);
        } else if (target instanceof Animal animal) {
            return canAttackAnimal(attacker, animal);
        } else {
            return canHarmTeam(attacker, target);
        }
    }

    public static boolean canAttackAnimal(LivingEntity attacker, Animal animal) {
        if (attacker instanceof AbstractRecruitEntity recruit ){
            if(recruit.getVehicle() != null && recruit.getVehicle().getUUID().equals(animal.getUUID())) return false;

            if (recruit.getProtectUUID() != null && recruit.getProtectUUID().equals(recruit.getProtectUUID())) return false;

            if(animal.isVehicle()){
                if(animal.getFirstPassenger() instanceof AbstractRecruitEntity targetRecruit) return canAttackRecruit(attacker, targetRecruit);
                if(animal.getFirstPassenger() instanceof Player playerTarget) return canAttackPlayer(attacker, playerTarget);
            }
        }
        return canHarmTeam(attacker, animal);
    }

    public static boolean canAttackPlayer(LivingEntity attacker, Player player) {
        if (attacker instanceof AbstractRecruitEntity recruit) {
            if(player.getUUID().equals(recruit.getOwnerUUID())
                    || player.getUUID().equals(recruit.getProtectUUID())
                    || player.isCreative()
                    || player.isSpectator()
            )
                return false;
        }
        return canHarmTeam(attacker, player);
    }

    public static boolean canAttackRecruit(LivingEntity attacker, AbstractRecruitEntity targetRecruit) {
        if (attacker.equals(targetRecruit)) return false;

        if (attacker instanceof AbstractRecruitEntity attackerRecruit) {
            // Same player owner → never attack
            if (attackerRecruit.isOwned() && targetRecruit.isOwned() &&
                    attackerRecruit.getOwnerUUID().equals(targetRecruit.getOwnerUUID())) {
                return false;
            }

            // Same scoreboards team with friendly fire off → never attack
            if (attackerRecruit.getTeam() != null && targetRecruit.getTeam() != null &&
                    attackerRecruit.getTeam().equals(targetRecruit.getTeam()) &&
                    !attackerRecruit.getTeam().isAllowFriendlyFire()) {
                return false;
            }

            // Same patrol group (protectUUID points to same leader) → never attack
            if (attackerRecruit.getProtectUUID() != null &&
                    attackerRecruit.getProtectUUID().equals(targetRecruit.getProtectUUID())) {
                return false;
            }

            // Same RecruitsGroup UUID → never attack (covers NPC patrol units with no owner/team)
            if (attackerRecruit.getGroup() != null &&
                    attackerRecruit.getGroup().equals(targetRecruit.getGroup())) {
                return false;
            }

            if(targetRecruit instanceof MessengerEntity messenger && messenger.isAtMission()) return false;
        }

        return canHarmTeam(attacker, targetRecruit);
    }

    public static boolean isAlly(Team team1, Team team2) {
        if (team1 == null || team2 == null || FactionEvents.recruitsDiplomacyManager == null) {
            return false;
        }
        return FactionEvents.recruitsDiplomacyManager.getRelation(team1.getName(), team2.getName()) ==
                RecruitsDiplomacyManager.DiplomacyStatus.ALLY;
    }

    public static boolean isEnemy(Team team1, Team team2) {
        if (team1 == null || team2 == null || FactionEvents.recruitsDiplomacyManager == null) {
            return false;
        }
        return FactionEvents.recruitsDiplomacyManager.getRelation(team1.getName(), team2.getName()) ==
                RecruitsDiplomacyManager.DiplomacyStatus.ENEMY;
    }

    public static boolean isNeutral(Team team1, Team team2) {
        if (team1 == null || team2 == null || FactionEvents.recruitsDiplomacyManager == null) {
            return true;
        }
        return FactionEvents.recruitsDiplomacyManager.getRelation(team1.getName(), team2.getName()) ==
                RecruitsDiplomacyManager.DiplomacyStatus.NEUTRAL;
    }

    public static boolean canHarmTeam(LivingEntity attacker, LivingEntity target) {
        Team attackerTeam = attacker.getTeam();
        Team targetTeam = target.getTeam();

        if (attackerTeam == null || targetTeam == null) return true;

        if (attackerTeam.equals(targetTeam) && !attackerTeam.isAllowFriendlyFire()) return false;

        if (isAlly(attackerTeam, targetTeam)) return false;

        if (FactionEvents.recruitsTreatyManager != null && FactionEvents.recruitsTreatyManager.hasTreaty(attackerTeam.getName(), targetTeam.getName())) {
            return false;
        }

        return true;
    }

    public static boolean canHarmTeamNoFriendlyFire(LivingEntity attacker, LivingEntity target) {
        Team team = attacker.getTeam();
        Team team1 = target.getTeam();

        if (team == null) {
            return true;
        } else if (team1 == null) {
            return true;
        } else if (team == team1) {
            return false;
        } else {
            RecruitsDiplomacyManager.DiplomacyStatus relation = FactionEvents.recruitsDiplomacyManager.getRelation(team.getName(), team1.getName());
            if (relation == RecruitsDiplomacyManager.DiplomacyStatus.ALLY) return false;

            if (FactionEvents.recruitsTreatyManager != null && FactionEvents.recruitsTreatyManager.hasTreaty(team.getName(), team1.getName())) {
                return false;
            }

            return true;
        }
    }

    @SubscribeEvent
    public void onRecruitDeath(LivingDeathEvent event) {
        Entity target = event.getEntity();

        if (target instanceof AbstractRecruitEntity recruit) {
            if (!recruit.getIsOwned() || server == null) return;

            //Morale loss when recruits teammate die
            UUID owner = recruit.getOwnerUUID();
            recruit.getCommandSenderWorld().getEntitiesOfClass(
                    AbstractRecruitEntity.class,
                    recruit.getBoundingBox().inflate(64.0D),
                    (entity) -> entity.getOwnerUUID() != null && entity.getOwnerUUID().equals(owner)
            ).forEach((entity) -> {
                float currentMoral = entity.getMorale();
                float newMorale = currentMoral - 0.1F;
                entity.setMoral(Math.max(newMorale, 0F));
            });
        }
    }

    private final List<AbstractArrow> trackedArrows = new ArrayList<>();
    private int tickCounter = 0;

    @SubscribeEvent
    public void onWorldTickArrowCleaner(TickEvent.LevelTickEvent event) {//for 1.18 and 1.19 use TickEvent.WorldTickEvent
        if (event.level.isClientSide()) return;
        if (!RecruitsServerConfig.AllowArrowCleaning.get()) return;
        if (event.phase != TickEvent.Phase.END) return;
        if (server == null) return;


        if (++tickCounter < 100) return; // Alle 5 Sekunden
        tickCounter = 0;


        List<AbstractArrow> arrows = event.level.getEntitiesOfClass(AbstractArrow.class, event.level.getWorldBorder().getCollisionShape().bounds());
        trackedArrows.addAll(arrows);


        Iterator<AbstractArrow> iterator = trackedArrows.iterator();
        while (iterator.hasNext()) {
            AbstractArrow arrow = iterator.next();
            if (arrow.pickup == AbstractArrow.Pickup.DISALLOWED && arrow.inGroundTime > 300) {
                arrow.discard();
                iterator.remove();
            }
        }
    }
}
