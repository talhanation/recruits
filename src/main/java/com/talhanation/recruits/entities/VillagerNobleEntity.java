package com.talhanation.recruits.entities;

import com.talhanation.recruits.FactionEvents;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.RecruitEvents;
import com.talhanation.recruits.VillageEvents;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.world.NobleReputation;
import com.talhanation.recruits.world.RecruitsVillage;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import com.talhanation.recruits.entities.ai.UseShield;
import com.talhanation.recruits.network.MessageToClientOpenNobleTradeScreen;
import com.talhanation.recruits.network.MessageToClientUpdateHireState;
import com.talhanation.recruits.pathfinding.AsyncGroundPathNavigation;
import com.talhanation.recruits.world.RecruitsHireTrade;
import com.talhanation.recruits.world.RecruitsHireTradesRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.network.PacketDistributor;

import javax.annotation.Nullable;
import java.util.*;
import java.util.function.Predicate;

public class VillagerNobleEntity extends AbstractRecruitEntity implements ICanTradeEmbargo {
    private static final EntityDataAccessor<CompoundTag> TRADES = SynchedEntityData.defineId(VillagerNobleEntity.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Integer> TRADER_PROGRESS = SynchedEntityData.defineId(VillagerNobleEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> TRADER_LEVEL = SynchedEntityData.defineId(VillagerNobleEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> TYPE = SynchedEntityData.defineId(VillagerNobleEntity.class, EntityDataSerializers.STRING);
    private final Predicate<ItemEntity> ALLOWED_ITEMS = (item) ->
            (!item.hasPickUpDelay() && item.isAlive() && getInventory().canAddItem(item.getItem()) && this.wantsToPickUp(item.getItem()));
    private int restoreTimer;
    public boolean isTrading;
    public boolean needsNewTrades;
    public int restoreTimeLongTime;
    /** Fallback, falls das Schließen-Paket nie ankommt (z. B. Disconnect im Trade-Screen). */
    private int tradingTimer;

    /** Altes Default-Custom-Name aus initSpawn; wird bei bestehenden Nobles entfernt. */
    private static final String LEGACY_DEFAULT_NAME = "Noble Villager";
    private static final String BROKEN_DEFAULT_NAME = "Name";
    private static final int VILLAGE_CHECK_INTERVAL = 200;

    @Nullable
    private UUID villageId;
    private int villageSlot = -1;
    @Nullable
    private BlockPos homeBed;

    public VillagerNobleEntity(EntityType<? extends AbstractRecruitEntity> entityType, Level world) {
        super(entityType, world);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(TRADES, new CompoundTag());
        this.entityData.define(TRADER_PROGRESS, 0);
        this.entityData.define(TRADER_LEVEL, 1);
        this.entityData.define(TYPE, "");
    }

    @Override
    public void tick() {
        super.tick();

        if(needsNewTrades){
            this.addParticlesAroundSelf(ParticleTypes.HAPPY_VILLAGER);
        }

        if(level().isClientSide()) return;

        if(tickCount % 20 == 0){
            if(this.getTarget() == null){
                this.switchMainHandItem(ItemStack::isEmpty);
                this.switchOffHandItem(ItemStack::isEmpty);
            }
        }

        if(restoreTimer > 0) restoreTimer--;
        if(++restoreTimeLongTime > 12000) this.restoreTradesLongTime();

        if(isTrading && --tradingTimer <= 0){
            isTrading = false;
        }

        if(needsNewTrades && !isTrading){
            this.updateUsesOfTrades();
            this.setupTrades();
            needsNewTrades = false;
        }

        if(Math.floorMod(level().getGameTime() + this.getId(), VILLAGE_CHECK_INTERVAL) == 0){
            this.updateVillage();
        }
    }

    /** Alle 200 Ticks: im Dorf eintragen und tagsüber an der Mitte halten. */
    private void updateVillage(){
        if(!(this.level() instanceof ServerLevel serverLevel) || VillageEvents.villageManager == null) return;

        RecruitsVillage village = VillageEvents.villageManager.ensureNoble(serverLevel, this);
        if(village == null) return;

        if(this.level().isNight() || this.isSleeping() || this.getTarget() != null) return;

        Vec3 anchor = VillageEvents.villageManager.getAnchor(this);
        if(anchor == null) return;

        Vec3 holdPos = this.getHoldPos();
        if(this.getFollowState() != 3 || holdPos == null || holdPos.distanceToSqr(anchor) > 1D){
            this.goToAnchor(anchor);
        }
    }

    /** Halteposition an der Dorfmitte (followState 3 = an bestehender Halteposition halten). */
    public void goToAnchor(Vec3 anchor){
        this.setHoldPos(anchor);
        this.setFollowState(3);
    }

    /** Nach dem Aufstehen (RestGoal): zurück zur Mitte, ohne Dorf wie bisher an Ort und Stelle. */
    public void returnToAnchor(){
        Vec3 anchor = VillageEvents.villageManager != null ? VillageEvents.villageManager.getAnchor(this) : null;
        if(anchor != null) this.goToAnchor(anchor);
        else this.setFollowState(2);
    }

    @Override
    protected void registerGoals() {
        super.registerGoals();
        this.goalSelector.addGoal(2, new UseShield(this));
        //TODO buy from villager / swords, food, armor
        //TODO breed with villager?
        //TODO Supply Bread to villagers
        //TODO gossip?
    }

    @Override
    public void addAdditionalSaveData(CompoundTag nbt) {
        super.addAdditionalSaveData(nbt);
        nbt.put("Trades", RecruitsHireTrade.listToNbt(getTrades()));
        nbt.putInt("TraderProgress", this.getTraderProgress());
        nbt.putInt("TraderLevel", this.getTraderLevel());
        nbt.putString("Type", this.getTraderType());

        if(villageId != null){
            nbt.putUUID("VillageId", villageId);
            nbt.putInt("VillageSlot", villageSlot);
        }
        if(homeBed != null){
            nbt.put("HomeBed", NbtUtils.writeBlockPos(homeBed));
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag nbt) {
        super.readAdditionalSaveData(nbt);
        this.setTrades(RecruitsHireTrade.listFromNbt(nbt.getCompound("Trades")));
        this.setTraderProgress(nbt.getInt("TraderProgress"));
        this.setTraderLevel(nbt.getInt("TraderLevel"));
        this.setTraderType(nbt.getString("Type"));

        this.villageId = nbt.hasUUID("VillageId") ? nbt.getUUID("VillageId") : null;
        this.villageSlot = nbt.contains("VillageSlot") ? nbt.getInt("VillageSlot") : -1;
        this.homeBed = nbt.contains("HomeBed") ? NbtUtils.readBlockPos(nbt.getCompound("HomeBed")) : null;

        // Früher bekam jeder Noble den festen englischen Custom-Name. Jetzt kommt der Name aus der Übersetzung.
        // "Name" came from the empty name field of the debug / promote screen
        if(this.getCustomName() != null && (LEGACY_DEFAULT_NAME.equals(this.getCustomName().getString())
                || BROKEN_DEFAULT_NAME.equals(this.getCustomName().getString()) || this.getCustomName().getString().isBlank())){
            this.setCustomName(null);
        }
    }

    /* ===================== Dorf ===================== */

    @Nullable
    public UUID getVillageId() {
        return villageId;
    }

    public int getVillageSlot() {
        return villageSlot;
    }

    public void setVillage(@Nullable UUID villageId, int slot) {
        this.villageId = villageId;
        this.villageSlot = villageId == null ? -1 : slot;
    }

    @Nullable
    public BlockPos getHomeBed() {
        return homeBed;
    }

    public void setHomeBed(@Nullable BlockPos homeBed) {
        this.homeBed = homeBed == null ? null : homeBed.immutable();
    }

    @Nullable
    public RecruitsHireTrade findTrade(ResourceLocation resourceLocation) {
        if(resourceLocation == null) return null;
        for(RecruitsHireTrade trade : this.getTrades()){
            if(trade != null && resourceLocation.equals(trade.resourceLocation)) return trade;
        }
        return null;
    }

    /** Rechtsklick: Hauptscreen mit Ruf, „Anheuern“ und „Aufträge“. */
    public void openNobleScreen(ServerPlayer player){
        if(VillageEvents.villageManager == null) return;
        VillageEvents.villageManager.sendInfo(player, this, true);
    }

        //ATTRIBUTES
    public static AttributeSupplier.Builder setAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 50.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.3D)
                .add(ForgeMod.SWIM_SPEED.get(), 0.3D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.1D)
                .add(Attributes.ATTACK_DAMAGE, 0.5D)
                .add(Attributes.FOLLOW_RANGE, 32.0D)
                .add(ForgeMod.ENTITY_REACH.get(), 0D)
                .add(Attributes.ATTACK_SPEED);

    }
    @Nullable
    public SpawnGroupData finalizeSpawn(ServerLevelAccessor world, DifficultyInstance difficultyInstance, MobSpawnType reason, @Nullable SpawnGroupData data, @Nullable CompoundTag nbt) {
        RandomSource randomsource = world.getRandom();
        SpawnGroupData ilivingentitydata = super.finalizeSpawn(world, difficultyInstance, reason, data, nbt);
        ((AsyncGroundPathNavigation)this.getNavigation()).setCanOpenDoors(true);
        this.populateDefaultEquipmentEnchantments(randomsource, difficultyInstance);

        this.initSpawn();

        return ilivingentitydata;
    }

    @Override
    public boolean canBeHired() {
        return false;
    }

    @Override
    public void initSpawn() {
        this.setCost(64);

        this.setEquipment();

        this.setRandomSpawnBonus();
        this.setPersistenceRequired();

        AbstractRecruitEntity.applySpawnValues(this);

        this.needsNewTrades = true;

        this.setupTraderType();
    }

    @Override
    public boolean wantsToPickUp(ItemStack itemStack) {
        if((itemStack.getItem() instanceof SwordItem && this.getMainHandItem().isEmpty()) ||
          (itemStack.getItem() instanceof ShieldItem) && this.getOffhandItem().isEmpty())
            return !hasSameTypeOfItem(itemStack);

        else return super.wantsToPickUp(itemStack);
    }

    public Predicate<ItemEntity> getAllowedItems(){
        return ALLOWED_ITEMS;
    }

    @Override
    public boolean canHoldItem(ItemStack itemStack){
        return !(itemStack.getItem() instanceof CrossbowItem || itemStack.getItem() instanceof BowItem);
    }

    public List<List<String>> getEquipment(){
        return RecruitsServerConfig.ShieldmanStartEquipments.get();
    }

    public void openTradeGUI(Player player){
        this.isTrading(true);
        this.tradingTimer = 6000;
        String stringID = player.getTeam() != null ? player.getTeam().getName() : "";

        boolean canHire = RecruitEvents.recruitsPlayerUnitManager.canPlayerRecruit(stringID, player.getUUID());
        Main.SIMPLE_CHANNEL.send(PacketDistributor.PLAYER.with(()-> (ServerPlayer) player), new MessageToClientUpdateHireState(canHire));
        Main.SIMPLE_CHANNEL.send(PacketDistributor.PLAYER.with(() -> (ServerPlayer) player), new MessageToClientOpenNobleTradeScreen(this.getUUID()));
    }
    public void addXpLevel(int level){
        super.addXpLevel(level);

        this.addTraderProgress(20);
    }
    public void setupTrades() {
        if(this.getCommandSenderWorld().isClientSide()) return;
        List<RecruitsHireTrade> possibleTrades = RecruitsHireTradesRegistry.getTrades(this.getTraderType(), this.getTraderLevel());
        if (possibleTrades == null || possibleTrades.isEmpty()) return;

        List<RecruitsHireTrade> current = this.getTrades();
        if (current == null) current = new ArrayList<>();

        Random rnd = new Random();

        for (RecruitsHireTrade trade : possibleTrades) {
            // Kopie erstellen, falls Trades als Templates dienen
            RecruitsHireTrade copy = trade.copy();
            // companions and workers start with fewer uses than recruits, at least one
            copy.maxUses = Math.max(1, RecruitsHireTradesRegistry.scaleUses(copy.resourceLocation, 2 + rnd.nextInt(3), this.random));
            copy.uses = copy.maxUses;
            current.add(copy);
        }

        this.setTrades(current);
    }

    public int getTraderLevel(){
        return entityData.get(TRADER_LEVEL);
    }
    public int getTraderProgress() {
        return entityData.get(TRADER_PROGRESS);
    }

    public void setTraderProgress(int x) {
        this.entityData.set(TRADER_PROGRESS, x);
    }
    public void setTraderLevel(int x) {
        this.entityData.set(TRADER_LEVEL, x);
    }

    public String getTraderType() {
        return entityData.get(TYPE);
    }

    public void setupTraderType(){
        int i = this.random.nextInt(RecruitsHireTradesRegistry.getAllTraderTypes().size());
        String type = RecruitsHireTradesRegistry.getAllTraderTypes().get(i);
        this.setTraderType(type);
    }

    public void setTraderType(String x) {
        this.entityData.set(TYPE, x);
    }
    public void startSleeping(BlockPos pos) {
        super.startSleeping(pos);

        if(restoreTimer <= 0 ) this.restoreTradesSleeping();
    }
    private void restoreTradesSleeping() {
        this.restoreTimer = 1200;
        List<RecruitsHireTrade> list = this.getTrades();

        for (RecruitsHireTrade trade : list) {
            trade.uses += RecruitsHireTradesRegistry.scaleUses(trade.resourceLocation, random.nextInt(1,4), random);
            if(trade.uses > trade.maxUses) trade.uses = trade.maxUses;
        }

        this.setTrades(list);
    }

    private void restoreTradesLongTime() {
        this.restoreTimer = 1200;
        this.restoreTimeLongTime = 0;
        List<RecruitsHireTrade> list = this.getTrades();

        for (RecruitsHireTrade trade : list) {
            trade.uses += RecruitsHireTradesRegistry.scaleUses(trade.resourceLocation, 1, random);
            if(trade.uses > trade.maxUses) trade.uses = trade.maxUses;
        }

        this.setTrades(list);
    }

    public void addTraderProgress(int x) {
        int current = this.getTraderProgress();
        if (x == 0) return;
        if(getTraderLevel() == 5){
            this.setTraderProgress(100);
            return;
        }


        int newProgress = current + x;
        //LevelUp
        if(newProgress >= 100){
            newProgress -= 100;

            this.setTraderLevel(getTraderLevel() + 1);
            this.needsNewTrades = true;
        }

        this.setTraderProgress(newProgress);
    }

    public void updateUsesOfTrades() {
        Random random = new Random();
        List<RecruitsHireTrade> list = this.getTrades();

        for (RecruitsHireTrade trade : list) {
            // a new trader level: more uses, for companions and workers fewer (see RecruitsHireTradesRegistry#getGrowth)
            trade.maxUses += RecruitsHireTradesRegistry.scaleUses(trade.resourceLocation, Math.min(7 , 2 + random.nextInt(3)), this.random);
        }
        setTrades(list);
    }

    public List<RecruitsHireTrade> getTrades() {
        return RecruitsHireTrade.listFromNbt(this.entityData.get(TRADES));
    }

    public void setTrades(List<RecruitsHireTrade> list) {
        this.entityData.set(TRADES, RecruitsHireTrade.listToNbt(list));
    }

    public void doTrade(ResourceLocation resourceLocation){
        doTrade(resourceLocation, 0);
    }

    /**
     * Ein Anheuern bei diesem Noble. Der Ruf des Käufers im Dorf wirkt: der Noble steigt schneller auf
     * ({@link NobleReputation#getLevelFactor}) und manchmal bleibt die Nutzung übrig ({@link NobleReputation#getSpareChance}).
     */
    public void doTrade(ResourceLocation resourceLocation, int reputation){
        RecruitsHireTrade trade = null;
        List<RecruitsHireTrade> list = this.getTrades();
        for(RecruitsHireTrade canditade : list){
            if(canditade.resourceLocation.equals(resourceLocation)){
                trade = canditade;
                break;
            }
        }

        if(trade == null) return;

        if (this.random.nextDouble() >= NobleReputation.getSpareChance(reputation)) trade.uses -= 1;

        // reputation of the buyer and the unit type (workers bring more, see RecruitsHireTradesRegistry#getExperience)
        addTraderProgress((int) Math.round(15 * NobleReputation.getLevelFactor(reputation) * RecruitsHireTradesRegistry.getExperience(resourceLocation)));

        this.setTrades(list);
    }

    public void addTrade(RecruitsHireTrade trade) {
        if (trade == null) return;
        List<RecruitsHireTrade> current = getTrades();
        boolean exists = current.stream().anyMatch(t -> Objects.equals(t.resourceLocation, trade.resourceLocation));
        if (exists) return;
        current.add(trade);
        setTrades(current);
    }

    public void removeTrade(ResourceLocation recruitType) {
        if (recruitType == null) return;
        List<RecruitsHireTrade> current = getTrades();
        boolean removed = current.removeIf(t -> Objects.equals(t.resourceLocation, recruitType));
        if (removed) setTrades(current);
    }
    public boolean hasTrade(ResourceLocation recruitType) {
        if (recruitType == null) return false;

        List<RecruitsHireTrade> trades = this.getTrades();
        if (trades == null || trades.isEmpty()) return false;

        for (RecruitsHireTrade trade : trades) {
            if (trade != null && recruitType.equals(trade.resourceLocation)) {
                return true;
            }
        }
        return false;
    }

    public void isTrading(boolean trading) {
        this.isTrading = trading;
    }

    protected void addParticlesAroundSelf(ParticleOptions p_35288_) {
        for(int i = 0; i < 5; ++i) {
            double d0 = this.random.nextGaussian() * 0.02D;
            double d1 = this.random.nextGaussian() * 0.02D;
            double d2 = this.random.nextGaussian() * 0.02D;
            this.level().addParticle(p_35288_, this.getRandomX(1.0D), this.getRandomY() + 1.0D, this.getRandomZ(1.0D), d0, d1, d2);
        }

    }
    @Override
    public String getEmbargoTeamID() {
        return this.getTeam() != null ? this.getTeam().getName() : "";
    }
}










