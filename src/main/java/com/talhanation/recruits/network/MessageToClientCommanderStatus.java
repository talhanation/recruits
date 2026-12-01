package com.talhanation.recruits.network;

import com.talhanation.recruits.client.gui.commander.CommanderStatusScreen;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;

/** Server to client: the status of a commander, for his status tab. */
public class MessageToClientCommanderStatus implements Message<MessageToClientCommanderStatus> {
    private UUID commander;
    private CompoundTag status;

    public MessageToClientCommanderStatus() {
    }

    public MessageToClientCommanderStatus(UUID commander, CompoundTag status) {
        this.commander = commander;
        this.status = status;
    }

    @Override
    public Dist getExecutingSide() {
        return Dist.CLIENT;
    }

    @Override
    @OnlyIn(Dist.CLIENT)
    public void executeClientSide(NetworkEvent.Context context) {
        if (Minecraft.getInstance().screen instanceof com.talhanation.recruits.client.gui.PatrolLeaderScreen screen) {
            screen.updateStatus(this.commander, this.status);
        } else if (Minecraft.getInstance().screen instanceof CommanderStatusScreen screen) {
            screen.update(this.commander, this.status);
        }
    }

    @Override
    public MessageToClientCommanderStatus fromBytes(FriendlyByteBuf buf) {
        this.commander = buf.readUUID();
        this.status = buf.readNbt();
        if (this.status == null) this.status = new CompoundTag();
        return this;
    }

    @Override
    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(this.commander);
        buf.writeNbt(this.status);
    }
}
