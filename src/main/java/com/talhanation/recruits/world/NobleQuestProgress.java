package com.talhanation.recruits.world;

import net.minecraft.nbt.CompoundTag;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Eine angenommene Mission eines Spielers. Ein Spieler kann mehrere haben (höchstens
 * {@link NobleQuestRegistry#MAX_ACTIVE}), jede Mission aber nur einmal.
 */
public class NobleQuestProgress {

    /** Gilt einen Ingame-Tag ab Annahme. */
    public static final long DURATION_TICKS = 24000L;
    /** Bote und Wache: zwei Tage (Weg zum anderen Dorf, die nächste Nacht). */
    public static final long LONG_DURATION_TICKS = 48000L;

    public final NobleQuest quest;
    public final UUID villageId;
    /** Der Noble, der die Mission vergeben hat; null bei alten Spielständen (dann zählt jeder Noble des Dorfes). */
    @Nullable
    public final UUID nobleId;
    public int progress;
    public boolean completed;
    public long expiresAt;

    public NobleQuestProgress(NobleQuest quest, UUID villageId, @Nullable UUID nobleId, long expiresAt) {
        this.quest = quest;
        this.villageId = villageId;
        this.nobleId = nobleId;
        this.expiresAt = expiresAt;
    }

    public NobleQuestProgress(NobleQuest quest, UUID villageId, long expiresAt) {
        this(quest, villageId, null, expiresAt);
    }

    public static long durationOf(NobleQuest quest) {
        return quest.type == NobleQuest.Type.MESSENGER || quest.type == NobleQuest.Type.GUARD ? LONG_DURATION_TICKS : DURATION_TICKS;
    }

    public boolean isExpired(long gameTime) {
        return gameTime >= expiresAt;
    }

    /** Von diesem Noble vergeben (alte Spielstände: von einem Noble dieses Dorfes). */
    public boolean isFrom(UUID noble, UUID village) {
        return nobleId != null ? nobleId.equals(noble) : villageId.equals(village);
    }

    public void addProgress(int amount) {
        if (completed) return;
        this.progress = Math.min(quest.count, progress + amount);
        if (progress >= quest.count) completed = true;
    }

    public CompoundTag toNBT() {
        CompoundTag tag = new CompoundTag();
        tag.put("quest", quest.toNBT());
        tag.putUUID("village", villageId);
        if (nobleId != null) tag.putUUID("noble", nobleId);
        tag.putInt("progress", progress);
        tag.putBoolean("completed", completed);
        tag.putLong("expiresAt", expiresAt);
        return tag;
    }

    public static NobleQuestProgress fromNBT(CompoundTag tag) {
        if (!tag.hasUUID("village")) return null;
        NobleQuestProgress progress = new NobleQuestProgress(
                NobleQuest.fromNBT(tag.getCompound("quest")),
                tag.getUUID("village"),
                tag.hasUUID("noble") ? tag.getUUID("noble") : null,
                tag.getLong("expiresAt"));
        progress.progress = tag.getInt("progress");
        progress.completed = tag.getBoolean("completed");
        return progress;
    }
}
