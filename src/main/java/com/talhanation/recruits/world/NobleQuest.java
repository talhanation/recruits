package com.talhanation.recruits.world;

import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Ein Angebot eines Nobles (eine Mission). Jeder Noble hat seine eigenen, siehe {@link NobleQuestRegistry}.
 */
public class NobleQuest {

    /** Neue Typen nur hinten anhängen: die Ordnungszahl steht im Spielstand. */
    public enum Type {
        /** Items bringen. */
        DELIVERY,
        /** Monster töten, überall. */
        MONSTER_HUNT,
        /** Einen Spieler (oder den Leader einer Fraktion) töten. */
        BOUNTY,
        /** Plünderer töten (Pillager, Vindicator, Evoker, Ravager, ...), überall. */
        RAIDER_HUNT,
        /** Truppen einer Fraktion töten, der die Fraktion des Dorfes vor kurzem den Krieg erklärt hat. */
        WAR_HUNT,
        /** Eine Nachricht oder Items zum Noble eines anderen Dorfes bringen. */
        MESSENGER,
        /** Eigene Rekruten eine Nacht im Dorf stehen lassen. */
        GUARD,
        /** Den Raid auf das Dorf abwehren. Nur während eines Raids. */
        RAID_DEFENSE,
        /** Tiere an der Leine zum Noble bringen. */
        ANIMALS,
        /** Währung spenden. */
        TRIBUTE;

        public static Type byId(int id) {
            Type[] values = values();
            return id >= 0 && id < values.length ? values[id] : DELIVERY;
        }

        public boolean isKill() {
            return this == MONSTER_HUNT || this == BOUNTY || this == RAIDER_HUNT || this == WAR_HUNT;
        }
    }

    public UUID id;
    public Type type;
    /**
     * Lieferung: Item-ID oder "#tag". Monsterjagd: EntityType-ID. Plünderer: "#raiders". Kopfgeld: UUID des Ziels.
     * Krieg: stringID der feindlichen Fraktion. Bote: UUID des Ziel-Nobles. Raid: ID des Raids. Tiere: EntityType-ID.
     * Wache und Abgabe: leer.
     */
    public String target;
    /** Kopfgeld: Name des Ziels. Krieg: Name der Fraktion. Bote: Name des Ziel-Dorfes / Nobles. Sonst leer. */
    public String targetName = "";
    /** Kopfgeld auf einen Fraktionsleader: stringID der Fraktion. Sonst leer. */
    public String targetFaction = "";
    /** Bote mit Lieferung: Item-ID oder "#tag", die zum Ziel gebracht werden. Sonst leer. */
    public String item = "";
    /** Bote: Dorf des Ziel-Nobles und wo es liegt (Hinweis für den Spieler). */
    public String targetVillage = "";
    public int targetX;
    public int targetZ;
    /** Anzahl (Items, Kills, Rekruten, Tiere, Währung); Wache: Prüfungen in der Nacht. */
    public int count;
    public int rewardReputation;
    public int rewardCurrency = NobleQuestRegistry.REWARD_CURRENCY;
    /** Dringend: bleibt länger als einen Tag (bis {@link #expiresDay}). */
    public boolean urgent;
    /** Letzter Tag, an dem das Angebot noch steht. */
    public long expiresDay;
    /** Spieler, die dieses Angebot schon angenommen haben. Nur serverseitig. */
    public final Set<UUID> takenBy = new HashSet<>();

    public NobleQuest(Type type, String target, int count, int rewardReputation) {
        this.id = UUID.randomUUID();
        this.type = type;
        this.target = target;
        this.count = count;
        this.rewardReputation = rewardReputation;
    }

    private NobleQuest() {
    }

    public NobleQuest copy() {
        NobleQuest quest = new NobleQuest();
        quest.id = this.id;
        quest.type = this.type;
        quest.target = this.target;
        quest.targetName = this.targetName;
        quest.targetFaction = this.targetFaction;
        quest.item = this.item;
        quest.targetVillage = this.targetVillage;
        quest.targetX = this.targetX;
        quest.targetZ = this.targetZ;
        quest.count = this.count;
        quest.rewardReputation = this.rewardReputation;
        quest.rewardCurrency = this.rewardCurrency;
        quest.urgent = this.urgent;
        quest.expiresDay = this.expiresDay;
        return quest;
    }

    /** Gleiche Mission (Typ und Ziel): ein Noble bietet keine zweimal an. */
    public String getKey() {
        return type.name() + "|" + target + "|" + item;
    }

    public boolean isFactionBounty() {
        return type == Type.BOUNTY && targetFaction != null && !targetFaction.isEmpty();
    }

    @Nullable
    public UUID getTargetUUID() {
        try {
            return UUID.fromString(target);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Diese Mission verlangt beim Abgeben Items aus dem Inventar. */
    public boolean needsItems() {
        return type == Type.DELIVERY || (type == Type.MESSENGER && !item.isEmpty());
    }

    /** Was beim Abgeben im Inventar sein muss: Item-ID oder "#tag". */
    public String getItemTarget() {
        return type == Type.MESSENGER ? item : target;
    }

    /* ===================== Lieferung ===================== */

    public boolean matchesDeliveryItem(ItemStack stack) {
        return matchesItem(getItemTarget(), stack);
    }

    public static boolean matchesItem(@Nullable String itemTarget, ItemStack stack) {
        if (stack.isEmpty() || itemTarget == null || itemTarget.isEmpty()) return false;
        if (itemTarget.startsWith("#")) {
            ResourceLocation tagId = ResourceLocation.tryParse(itemTarget.substring(1));
            if (tagId == null) return false;
            return stack.is(TagKey.create(Registries.ITEM, tagId));
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key != null && key.toString().equals(itemTarget);
    }

    /** Zählt passende Items im Hauptinventar (gleiche Menge prüft Client und Server). */
    public int countDeliveryItems(Player player) {
        int amount = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (matchesDeliveryItem(stack)) amount += stack.getCount();
        }
        return amount;
    }

    /** Nimmt {@link #count} passende Items aus dem Hauptinventar und gibt sie zurück. Vorher mit {@link #countDeliveryItems} prüfen. */
    public java.util.List<ItemStack> removeDeliveryItems(Player player) {
        java.util.List<ItemStack> taken = new java.util.ArrayList<>();
        int toRemove = count;
        for (ItemStack stack : player.getInventory().items) {
            if (toRemove <= 0) break;
            if (!matchesDeliveryItem(stack)) continue;
            int take = Math.min(toRemove, stack.getCount());
            taken.add(stack.split(take));
            toRemove -= take;
        }
        player.getInventory().setChanged();
        return taken;
    }

    /* ===================== Anzeige ===================== */

    /** Das Item zu einer Item-ID oder dem ersten Item eines Tags. */
    public static ItemStack getItemIcon(@Nullable String itemTarget) {
        if (itemTarget == null || itemTarget.isEmpty()) return new ItemStack(Items.PAPER);
        if (itemTarget.startsWith("#")) {
            ResourceLocation tagId = ResourceLocation.tryParse(itemTarget.substring(1));
            if (tagId != null && ForgeRegistries.ITEMS.tags() != null) {
                for (Item item : ForgeRegistries.ITEMS.tags().getTag(TagKey.create(Registries.ITEM, tagId))) {
                    return new ItemStack(item);
                }
            }
            return new ItemStack(Items.CHEST);
        }
        ResourceLocation id = ResourceLocation.tryParse(itemTarget);
        Item item = id != null ? ForgeRegistries.ITEMS.getValue(id) : null;
        return item == null || item == Items.AIR ? new ItemStack(Items.BARRIER) : new ItemStack(item);
    }

    /** Das Bild in der Liste: das Item einer Lieferung, ein Schwert für Kill-Aufgaben, ... */
    public ItemStack getIcon() {
        return switch (type) {
            case DELIVERY -> getItemIcon(target);
            case MONSTER_HUNT -> new ItemStack(Items.IRON_SWORD);
            case RAIDER_HUNT -> new ItemStack(Items.STONE_SWORD);
            case WAR_HUNT -> new ItemStack(Items.DIAMOND_SWORD);
            case BOUNTY -> new ItemStack(Items.GOLDEN_SWORD);
            case MESSENGER -> item.isEmpty() ? new ItemStack(Items.PAPER) : getItemIcon(item);
            case GUARD -> new ItemStack(Items.SHIELD);
            case RAID_DEFENSE -> new ItemStack(Items.BELL);
            case ANIMALS -> new ItemStack(Items.LEAD);
            case TRIBUTE -> new ItemStack(Items.EMERALD);
        };
    }

    public static Component getItemName(@Nullable String itemTarget) {
        if (itemTarget == null || itemTarget.isEmpty()) return Component.literal("?");
        if (itemTarget.startsWith("#")) {
            ResourceLocation tagId = ResourceLocation.tryParse(itemTarget.substring(1));
            String path = tagId != null ? tagId.getPath() : itemTarget;
            return Component.translatable("gui.recruits.noble.quest.tag." + path);
        }
        ResourceLocation id = ResourceLocation.tryParse(itemTarget);
        Item item = id != null ? ForgeRegistries.ITEMS.getValue(id) : null;
        return item != null && item != Items.AIR ? item.getDescription() : Component.literal(itemTarget);
    }

    public Component getTargetDisplayName() {
        return switch (type) {
            case DELIVERY -> getItemName(target);
            case MONSTER_HUNT, ANIMALS -> EntityType.byString(target)
                    .map(EntityType::getDescription)
                    .orElse(Component.literal(target));
            case RAIDER_HUNT -> Component.translatableWithFallback("gui.recruits.noble.quest.raiders", "Raiders");
            case MESSENGER -> item.isEmpty() ? Component.literal(targetName) : getItemName(item);
            default -> Component.literal(targetName == null || targetName.isEmpty() ? "?" : targetName);
        };
    }

    /** Kurz, für die Liste: „16 Brot“, „5 Zombies“, „Kopfgeld: Steve“. */
    public Component getTitle() {
        return switch (type) {
            case DELIVERY -> Component.translatableWithFallback("gui.recruits.noble.quest.title.delivery", "%s %s", count, getTargetDisplayName());
            case MONSTER_HUNT -> Component.translatableWithFallback("gui.recruits.noble.quest.title.monster_hunt", "Hunt %s %s", count, getTargetDisplayName());
            case RAIDER_HUNT -> Component.translatableWithFallback("gui.recruits.noble.quest.title.raider_hunt", "Hunt %s raiders", count);
            case WAR_HUNT -> Component.translatableWithFallback("gui.recruits.noble.quest.title.war_hunt", "War: %s", targetName);
            case BOUNTY -> Component.translatableWithFallback("gui.recruits.noble.quest.title.bounty", "Bounty: %s", getTargetDisplayName());
            case MESSENGER -> Component.translatableWithFallback("gui.recruits.noble.quest.title.messenger", "Messenger: %s", targetName);
            case GUARD -> Component.translatableWithFallback("gui.recruits.noble.quest.title.guard", "Guard the night");
            case RAID_DEFENSE -> Component.translatableWithFallback("gui.recruits.noble.quest.title.raid_defense", "Stop the raid");
            case ANIMALS -> Component.translatableWithFallback("gui.recruits.noble.quest.title.animals", "%s %s", count, getTargetDisplayName());
            case TRIBUTE -> Component.translatableWithFallback("gui.recruits.noble.quest.title.tribute", "Tribute");
        };
    }

    /** Ausführlich, für die Textbox. */
    public Component getDescription() {
        return switch (type) {
            case DELIVERY -> Component.translatable("gui.recruits.noble.quest.delivery", count, getTargetDisplayName());
            case MONSTER_HUNT -> Component.translatableWithFallback("gui.recruits.noble.quest.monster_hunt_anywhere",
                    "Monsters threaten the land. Kill %s %s, anywhere.", count, getTargetDisplayName());
            case BOUNTY -> isFactionBounty()
                    ? Component.translatable("gui.recruits.noble.quest.bounty_leader", getTargetDisplayName())
                    : Component.translatable("gui.recruits.noble.quest.bounty", getTargetDisplayName());
            case RAIDER_HUNT -> Component.translatableWithFallback("gui.recruits.noble.quest.raider_hunt",
                    "Raiders roam the land. Kill %s of them (pillagers, vindicators, evokers, ravagers ...), anywhere.", count);
            case WAR_HUNT -> Component.translatableWithFallback("gui.recruits.noble.quest.war_hunt",
                    "We are at war with %s. Kill %s of their troops or members.", targetName, count);
            case MESSENGER -> item.isEmpty()
                    ? Component.translatableWithFallback("gui.recruits.noble.quest.messenger",
                    "Bring my message to %s (village at %s, %s). Hand it in there.", targetName, targetX, targetZ)
                    : Component.translatableWithFallback("gui.recruits.noble.quest.messenger_items",
                    "Bring %s %s to %s (village at %s, %s). Hand them in there.", count, getItemName(item), targetName, targetX, targetZ);
            case GUARD -> Component.translatableWithFallback("gui.recruits.noble.quest.guard",
                    "Keep at least %s of your recruits in the village through the night.", NobleQuestRegistry.guardRecruits(this));
            case RAID_DEFENSE -> Component.translatableWithFallback("gui.recruits.noble.quest.raid_defense",
                    "Raiders attack the village! Help us win the raid.");
            case ANIMALS -> Component.translatableWithFallback("gui.recruits.noble.quest.animals",
                    "Bring %s %s to me on a lead.", count, getTargetDisplayName());
            case TRIBUTE -> Component.translatableWithFallback("gui.recruits.noble.quest.tribute",
                    "The village needs money for its bell and its well. Donate %s coins.", count);
        };
    }

    /* ===================== NBT ===================== */

    public CompoundTag toNBT() {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("id", id);
        tag.putInt("type", type.ordinal());
        tag.putString("target", target == null ? "" : target);
        tag.putString("targetName", targetName == null ? "" : targetName);
        tag.putString("targetFaction", targetFaction == null ? "" : targetFaction);
        tag.putString("item", item == null ? "" : item);
        tag.putString("targetVillage", targetVillage == null ? "" : targetVillage);
        tag.putInt("targetX", targetX);
        tag.putInt("targetZ", targetZ);
        tag.putInt("count", count);
        tag.putInt("reward", rewardReputation);
        tag.putInt("rewardCurrency", rewardCurrency);
        tag.putBoolean("urgent", urgent);
        tag.putLong("expiresDay", expiresDay);

        ListTag taken = new ListTag();
        for (UUID uuid : takenBy) {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("uuid", uuid);
            taken.add(entry);
        }
        tag.put("takenBy", taken);
        return tag;
    }

    public static NobleQuest fromNBT(CompoundTag tag) {
        NobleQuest quest = new NobleQuest();
        quest.id = tag.hasUUID("id") ? tag.getUUID("id") : UUID.randomUUID();
        quest.type = Type.byId(tag.getInt("type"));
        quest.target = tag.getString("target");
        quest.targetName = tag.getString("targetName");
        quest.targetFaction = tag.getString("targetFaction");
        quest.item = tag.getString("item");
        quest.targetVillage = tag.getString("targetVillage");
        quest.targetX = tag.getInt("targetX");
        quest.targetZ = tag.getInt("targetZ");
        quest.count = tag.getInt("count");
        quest.rewardReputation = tag.getInt("reward");
        quest.rewardCurrency = tag.contains("rewardCurrency") ? tag.getInt("rewardCurrency") : NobleQuestRegistry.REWARD_CURRENCY;
        quest.urgent = tag.getBoolean("urgent");
        quest.expiresDay = tag.getLong("expiresDay");

        ListTag taken = tag.getList("takenBy", Tag.TAG_COMPOUND);
        for (int i = 0; i < taken.size(); i++) {
            CompoundTag entry = taken.getCompound(i);
            if (entry.hasUUID("uuid")) quest.takenBy.add(entry.getUUID("uuid"));
        }
        return quest;
    }

    /* ===================== Netzwerk (ohne takenBy) ===================== */

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(id);
        buf.writeByte(type.ordinal());
        buf.writeUtf(target == null ? "" : target);
        buf.writeUtf(targetName == null ? "" : targetName);
        buf.writeUtf(targetFaction == null ? "" : targetFaction);
        buf.writeUtf(item == null ? "" : item);
        buf.writeVarInt(targetX);
        buf.writeVarInt(targetZ);
        buf.writeVarInt(count);
        buf.writeVarInt(rewardReputation);
        buf.writeVarInt(rewardCurrency);
        buf.writeBoolean(urgent);
    }

    public static NobleQuest fromBytes(FriendlyByteBuf buf) {
        NobleQuest quest = new NobleQuest();
        quest.id = buf.readUUID();
        quest.type = Type.byId(buf.readByte());
        quest.target = buf.readUtf();
        quest.targetName = buf.readUtf();
        quest.targetFaction = buf.readUtf();
        quest.item = buf.readUtf();
        quest.targetX = buf.readVarInt();
        quest.targetZ = buf.readVarInt();
        quest.count = buf.readVarInt();
        quest.rewardReputation = buf.readVarInt();
        quest.rewardCurrency = buf.readVarInt();
        quest.urgent = buf.readBoolean();
        return quest;
    }
}
