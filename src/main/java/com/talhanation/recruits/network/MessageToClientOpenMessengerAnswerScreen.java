package com.talhanation.recruits.network;

import com.talhanation.recruits.client.gui.MessengerAnswerScreen;
import com.talhanation.recruits.entities.MessengerEntity;
import com.talhanation.recruits.world.RecruitsPlayerInfo;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;

public class MessageToClientOpenMessengerAnswerScreen implements Message<MessageToClientOpenMessengerAnswerScreen> {

    public String message;
    public CompoundTag nbt;
    public UUID recruitUUID;
    /** Empty: the target player reads the message. Else the owner reads the answer this player wrote. */
    public String replyFrom = "";

    public MessageToClientOpenMessengerAnswerScreen() {
    }

    /** For the owner: the answer the messenger brought back, see {@link MessengerAnswerScreen}. */
    public MessageToClientOpenMessengerAnswerScreen(MessengerEntity messenger, String reply, RecruitsPlayerInfo from, String fromName) {
        this(messenger, reply, from);
        this.replyFrom = fromName == null || fromName.isEmpty() ? from.getName() : fromName;
    }

    public MessageToClientOpenMessengerAnswerScreen(MessengerEntity messenger, String message, RecruitsPlayerInfo playerInfo) {
        this.message = message;
        this.nbt = playerInfo.toNBT();
        this.recruitUUID = messenger.getUUID();
    }

    @Override
    public Dist getExecutingSide() {
        return Dist.CLIENT;
    }

    @Override
    @OnlyIn(Dist.CLIENT)
    public void executeClientSide(NetworkEvent.Context context) {
        Player player = Minecraft.getInstance().player;
        player.getCommandSenderWorld().getEntitiesOfClass(MessengerEntity.class, player.getBoundingBox()
                        .inflate(16.0D), v -> v
                        .getUUID()
                        .equals(this.recruitUUID))
                .stream()
                .filter(Entity::isAlive)
                .findAny()
                .ifPresent(recruit -> Minecraft.getInstance().setScreen(replyFrom.isEmpty()
                        ? new MessengerAnswerScreen(recruit, player, message, RecruitsPlayerInfo.getFromNBT(nbt))
                        : MessengerAnswerScreen.reply(recruit, player, message, RecruitsPlayerInfo.getFromNBT(nbt), replyFrom)));
    }

    @Override
    public MessageToClientOpenMessengerAnswerScreen fromBytes(FriendlyByteBuf buf) {
        this.message = buf.readUtf();
        this.nbt = buf.readNbt();
        this.recruitUUID = buf.readUUID();
        this.replyFrom = buf.readUtf();
        return this;
    }

    @Override
    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUtf(message);
        buf.writeNbt(nbt);
        buf.writeUUID(recruitUUID);
        buf.writeUtf(replyFrom);
    }
}