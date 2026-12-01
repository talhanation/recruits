package com.talhanation.recruits.network;

import com.talhanation.recruits.CommandEvents;
import com.talhanation.recruits.entities.CaptainEntity;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import javax.annotation.Nullable;

/**
 * Home harbour orders from the captain screen: a claim of his faction becomes his home harbour,
 * or he sails back to it. The player is the sender, not a uuid from the packet.
 */
public class MessageCaptainHarbour implements Message<MessageCaptainHarbour>, CompanionOrder<CaptainEntity> {

    private UUID captain;
    private boolean returnHome;
    /** The new home harbour (a claim), when not returnHome. */
    @Nullable
    private UUID claim;

    public MessageCaptainHarbour() {
    }

    /** Sail back to the home harbour. */
    public MessageCaptainHarbour(UUID captain) {
        this.captain = captain;
        this.returnHome = true;
    }

    /** This claim becomes his home harbour. */
    public MessageCaptainHarbour(UUID captain, UUID claim) {
        this.captain = captain;
        this.returnHome = false;
        this.claim = claim;
    }

    public Dist getExecutingSide() {
        return Dist.DEDICATED_SERVER;
    }

    public void executeServerSide(NetworkEvent.Context context) {
        CompanionOrders.handle(context.getSender(), this);
    }

    @Override
    public UUID getCompanion() {
        return this.captain;
    }

    @Override
    public Class<CaptainEntity> getCompanionType() {
        return CaptainEntity.class;
    }

    @Override
    public boolean needsWorld() {
        return true;
    }

    @Override
    public void applyTo(CaptainEntity captain, @Nullable ServerPlayer sender) {
        ServerPlayer player = CompanionOrders.playerFor(captain, sender);
        if (this.returnHome) CommandEvents.onReturnHarbourCommand(player, captain);
        else if (this.claim != null) CommandEvents.onHarbourCommand(player, captain, this.claim);
    }

    public MessageCaptainHarbour fromBytes(FriendlyByteBuf buf) {
        this.captain = buf.readUUID();
        this.returnHome = buf.readBoolean();
        this.claim = buf.readBoolean() ? buf.readUUID() : null;
        return this;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(this.captain);
        buf.writeBoolean(this.returnHome);
        buf.writeBoolean(this.claim != null);
        if (this.claim != null) buf.writeUUID(this.claim);
    }
}
