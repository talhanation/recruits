package com.talhanation.recruits.network;

import com.talhanation.recruits.entities.MessengerEntity;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkEvent;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class MessageAnswerMessenger implements Message<MessageAnswerMessenger> {

    /** The target player sends the messenger back, with his answer if he wrote one. */
    public static final byte ANSWER = 0;
    /** The owner read the answer the messenger brought back. */
    public static final byte READ_REPLY = 1;
    private static final int MAX_REPLY_LENGTH = 512;

    private UUID recruit;
    private byte action = ANSWER;
    private String reply = "";
    public MessageAnswerMessenger() {
    }
    public MessageAnswerMessenger(UUID recruit) {
        this(recruit, ANSWER, "");
    }
    public MessageAnswerMessenger(UUID recruit, byte action, String reply) {
        this.recruit = recruit;
        this.action = action;
        this.reply = reply == null ? "" : reply;
    }

    public Dist getExecutingSide() {
        return Dist.DEDICATED_SERVER;
    }

    public void executeServerSide(NetworkEvent.Context context){
        ServerPlayer player = context.getSender();
        List<MessengerEntity> list = Objects.requireNonNull(context.getSender()).getCommandSenderWorld().getEntitiesOfClass(
                MessengerEntity.class,
                context.getSender().getBoundingBox().inflate(16D)
        );
        for (MessengerEntity messenger : list){
            if (!messenger.getUUID().equals(this.recruit)) continue;

            if (this.action == READ_REPLY) {
                if (NetworkSecurity.canControl(player, messenger)) messenger.clearReply();
                continue;
            }

            if (NetworkSecurity.canAnswerMessenger(player, messenger)){
                String answer = NetworkSecurity.cleanText(this.reply, MAX_REPLY_LENGTH);
                if (answer != null && !answer.isEmpty()) messenger.setReply(answer, player.getName().getString());

                messenger.teleportWaitTimer = 100;
                context.getSender().sendSystemMessage(messenger.MESSENGER_INFO_ON_MY_WAY());
                messenger.giveDeliverItem(player);

                messenger.setMessengerState(MessengerEntity.MessengerState.TELEPORT_BACK);
            }
        }

    }
    public MessageAnswerMessenger fromBytes(FriendlyByteBuf buf) {
        this.recruit = buf.readUUID();
        this.action = buf.readByte();
        this.reply = buf.readUtf(MAX_REPLY_LENGTH * 4);
        return this;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(recruit);
        buf.writeByte(action);
        buf.writeUtf(reply, MAX_REPLY_LENGTH * 4);
    }
}
