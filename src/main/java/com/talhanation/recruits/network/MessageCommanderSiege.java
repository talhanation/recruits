package com.talhanation.recruits.network;

import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.claim.SiegeMission;
import com.talhanation.recruits.world.RecruitsClaim;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Orders to a commander about a siege: start it against the nearest claim at war with his faction, attack after
 * all, look again, or call it off.
 */
public class MessageCommanderSiege implements Message<MessageCommanderSiege>, CompanionOrder<CommanderEntity> {
    public static final byte START = 0;
    public static final byte ATTACK = 1;
    public static final byte REEVALUATE = 2;
    public static final byte CANCEL = 3;

    private UUID commander;
    private byte action;

    public MessageCommanderSiege() {
    }

    public MessageCommanderSiege(UUID commander, byte action) {
        this.commander = commander;
        this.action = action;
    }

    public Dist getExecutingSide() {
        return Dist.DEDICATED_SERVER;
    }

    public void executeServerSide(NetworkEvent.Context context) {
        CompanionOrders.handle(context.getSender(), this);
    }

    @Override
    public UUID getCompanion() {
        return this.commander;
    }

    @Override
    public Class<CommanderEntity> getCompanionType() {
        return CommanderEntity.class;
    }

    /** The commander has to be in the world: the claims around him and his army decide. */
    @Override
    public boolean needsWorld() {
        return true;
    }

    @Override
    public void applyTo(CommanderEntity commander, @Nullable ServerPlayer sender) {
        CommanderBrain brain = commander.getCommanderBrain();
        if (brain == null) return;

        switch (this.action) {
            case START -> {
                RecruitsClaim claim = SiegeMission.findTarget(commander);
                if (claim == null) {
                    if (sender != null) {
                        sender.sendSystemMessage(Component.translatableWithFallback("chat.recruits.text.commander_siege_no_target",
                                "%s: There is no claim of a faction at war with us.", commander.getName().getString()));
                    }
                    return;
                }
                brain.startSiege(claim);
            }
            case ATTACK -> brain.siege.decide(SiegeMission.Order.ATTACK);
            case REEVALUATE -> brain.siege.decide(SiegeMission.Order.REEVALUATE);
            case CANCEL -> brain.siege.decide(SiegeMission.Order.CANCEL);
        }
    }

    public MessageCommanderSiege fromBytes(FriendlyByteBuf buf) {
        this.commander = buf.readUUID();
        this.action = buf.readByte();
        return this;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(this.commander);
        buf.writeByte(this.action);
    }
}
