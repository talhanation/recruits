package com.talhanation.recruits.network;

import com.talhanation.recruits.governor.ClaimGovernorData;
import com.talhanation.recruits.governor.GovernorPackets;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;

/** Order tab: the Governor sets and manages posts himself, or leaves them to the player. */
public class MessageGovernorSetAutoPosts implements Message<MessageGovernorSetAutoPosts> {

    private UUID claim;
    private boolean auto;

    public MessageGovernorSetAutoPosts() {
    }

    public MessageGovernorSetAutoPosts(UUID claim, boolean auto) {
        this.claim = claim;
        this.auto = auto;
    }

    @Override
    public Dist getExecutingSide() {
        return Dist.DEDICATED_SERVER;
    }

    @Override
    public void executeServerSide(NetworkEvent.Context context) {
        ServerPlayer player = context.getSender();
        if (player == null) return;
        ClaimGovernorData data = GovernorPackets.access(player, claim, true);
        if (data == null) return;

        data.setAutoPosts(auto);
        // switched off: his own posts go at once, the player's stay
        if (!auto) com.talhanation.recruits.governor.GovernorAutoPosts.removeAll(data);
        GovernorPackets.sendUpdate(player, claim);
    }

    @Override
    public MessageGovernorSetAutoPosts fromBytes(FriendlyByteBuf buf) {
        this.claim = buf.readUUID();
        this.auto = buf.readBoolean();
        return this;
    }

    @Override
    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(claim);
        buf.writeBoolean(auto);
    }
}
