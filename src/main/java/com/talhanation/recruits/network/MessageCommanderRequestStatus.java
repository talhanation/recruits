package com.talhanation.recruits.network;

import com.talhanation.recruits.Main;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.UUID;

/**
 * Client asks for the status of his commander, once a second while the status tab is open.
 * Only the owner gets an answer, and only while the commander is in the world.
 */
public class MessageCommanderRequestStatus implements Message<MessageCommanderRequestStatus> {
    private UUID commander;

    public MessageCommanderRequestStatus() {
    }

    public MessageCommanderRequestStatus(UUID commander) {
        this.commander = commander;
    }

    public Dist getExecutingSide() {
        return Dist.DEDICATED_SERVER;
    }

    public void executeServerSide(NetworkEvent.Context context) {
        ServerPlayer player = context.getSender();
        if (player == null || this.commander == null) return;
        Entity entity = player.serverLevel().getEntity(this.commander);
        if (!(entity instanceof CommanderEntity commander) || !commander.isAlive()) return;
        if (!player.getUUID().equals(commander.getOwnerUUID())) return;
        CommanderBrain brain = commander.getCommanderBrain();
        if (brain == null) return;
        Main.SIMPLE_CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new MessageToClientCommanderStatus(this.commander, brain.status()));
    }

    public MessageCommanderRequestStatus fromBytes(FriendlyByteBuf buf) {
        this.commander = buf.readUUID();
        return this;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(this.commander);
    }
}
