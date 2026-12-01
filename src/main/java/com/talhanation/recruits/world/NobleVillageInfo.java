package com.talhanation.recruits.world;

import net.minecraft.network.FriendlyByteBuf;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Was der Client über einen Noble, sein Dorf und den eigenen Ruf wissen muss.
 * Wird beim Öffnen des Hauptscreens und nach jeder Auftragsaktion geschickt.
 */
public class NobleVillageInfo {

    public UUID nobleId;
    public boolean hasVillage;
    public int inhabitants;
    /** Jobless villagers of the village (without village: around the noble) that can be hired. */
    public int joblessVillagers;

    /** Ruf ist aktiv: Config an und der Noble gehört zu einem Dorf. */
    public boolean reputationActive;
    public int playerReputation;
    public int factionReputation;
    public boolean hasFaction;
    public boolean isLeader;
    public int effectiveReputation;

    public boolean questsActive;
    /** Die Missionen dieses Nobles. */
    public final List<NobleQuest> offers = new ArrayList<>();
    /** Schon angenommen und erledigt (oder abgebrochen): heute nicht mehr. */
    public final List<Boolean> offerTaken = new ArrayList<>();

    /** Aktive Missionen des Spielers bei diesem Noble (und Boten, die hier abgeben). */
    public final List<Active> active = new ArrayList<>();
    /** Aktive Missionen des Spielers insgesamt. */
    public int activeTotal;

    public record Active(NobleQuest quest, int progress, boolean completed, boolean turnInHere, long ticksLeft) {
    }

    public void addOffer(NobleQuest offer, boolean taken) {
        offers.add(offer);
        offerTaken.add(taken);
    }

    public void addActive(NobleQuest quest, int progress, boolean completed, boolean turnInHere, long ticksLeft) {
        active.add(new Active(quest, progress, completed, turnInHere, ticksLeft));
    }

    @Nullable
    public Active getActive(UUID questId) {
        for (Active entry : active) if (entry.quest().id.equals(questId)) return entry;
        return null;
    }

    public NobleReputation.Tier getTier() {
        return reputationActive ? NobleReputation.getTier(effectiveReputation) : NobleReputation.Tier.NEUTRAL;
    }

    public boolean isHostile() {
        return reputationActive && getTier() == NobleReputation.Tier.HOSTILE;
    }

    public int getPrice(int basePrice) {
        return reputationActive ? NobleReputation.getPrice(basePrice, effectiveReputation) : basePrice;
    }

    public boolean isTradeLevelUnlocked(int tradeLevel) {
        return !reputationActive || NobleReputation.isTradeLevelUnlocked(effectiveReputation, tradeLevel);
    }

    /** Arbeitslose, die das Dorf für ein Anheuern dieses Spielers braucht. */
    public int getMinJobless() {
        return reputationActive && hasVillage ? NobleReputation.getMinJobless(effectiveReputation) : NobleReputation.DEFAULT_MIN_JOBLESS;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(nobleId);
        buf.writeBoolean(hasVillage);
        buf.writeVarInt(inhabitants);
        buf.writeVarInt(joblessVillagers);

        buf.writeBoolean(reputationActive);
        buf.writeInt(playerReputation);
        buf.writeInt(factionReputation);
        buf.writeBoolean(hasFaction);
        buf.writeBoolean(isLeader);
        buf.writeInt(effectiveReputation);

        buf.writeBoolean(questsActive);
        buf.writeVarInt(offers.size());
        for (int i = 0; i < offers.size(); i++) {
            offers.get(i).toBytes(buf);
            buf.writeBoolean(i < offerTaken.size() && offerTaken.get(i));
        }

        buf.writeVarInt(active.size());
        for (Active entry : active) {
            entry.quest().toBytes(buf);
            buf.writeVarInt(entry.progress());
            buf.writeBoolean(entry.completed());
            buf.writeBoolean(entry.turnInHere());
            buf.writeLong(entry.ticksLeft());
        }
        buf.writeVarInt(activeTotal);
    }

    public static NobleVillageInfo fromBytes(FriendlyByteBuf buf) {
        NobleVillageInfo info = new NobleVillageInfo();
        info.nobleId = buf.readUUID();
        info.hasVillage = buf.readBoolean();
        info.inhabitants = buf.readVarInt();
        info.joblessVillagers = buf.readVarInt();

        info.reputationActive = buf.readBoolean();
        info.playerReputation = buf.readInt();
        info.factionReputation = buf.readInt();
        info.hasFaction = buf.readBoolean();
        info.isLeader = buf.readBoolean();
        info.effectiveReputation = buf.readInt();

        info.questsActive = buf.readBoolean();
        int offerCount = buf.readVarInt();
        for (int i = 0; i < offerCount; i++) {
            info.offers.add(NobleQuest.fromBytes(buf));
            info.offerTaken.add(buf.readBoolean());
        }

        int activeCount = buf.readVarInt();
        for (int i = 0; i < activeCount; i++) {
            NobleQuest quest = NobleQuest.fromBytes(buf);
            int progress = buf.readVarInt();
            boolean completed = buf.readBoolean();
            boolean here = buf.readBoolean();
            long ticksLeft = buf.readLong();
            info.addActive(quest, progress, completed, here, ticksLeft);
        }
        info.activeTotal = buf.readVarInt();
        return info;
    }
}
