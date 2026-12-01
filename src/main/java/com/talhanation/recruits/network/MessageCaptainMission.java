package com.talhanation.recruits.network;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.entities.CaptainEntity;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.entities.ai.controller.ship.CaptainMission;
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
 * From the Defend and Siege tabs of the captain screen: defend or blockade a claim, stop, the risk, and whether he
 * may hand over his soldiers. The claim list on the client is only a choice; the rules are checked in CaptainMission.
 */
public class MessageCaptainMission implements Message<MessageCaptainMission>, CompanionOrder<CaptainEntity> {
    public static final byte DEFEND = 1;
    public static final byte SIEGE = 2;
    public static final byte STOP = 3;
    public static final byte RISK = 4;
    public static final byte HAND_OVER = 5;

    private UUID captain;
    private byte action;
    @Nullable
    private UUID claim;
    private int value;

    public MessageCaptainMission() {
    }

    public MessageCaptainMission(UUID captain, byte action, @Nullable UUID claim, int value) {
        this.captain = captain;
        this.action = action;
        this.claim = claim;
        this.value = value;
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

    /** The claims around him and his ship decide. */
    @Override
    public boolean needsWorld() {
        return true;
    }

    @Override
    public void applyTo(CaptainEntity captain, @Nullable ServerPlayer sender) {
        CaptainMission mission = captain.mission;
        switch (this.action) {
            case STOP -> mission.stop();
            case RISK -> mission.setRisk(CommanderRisk.fromIndex(this.value));
            case HAND_OVER -> mission.setHandOver(this.value != 0);
            case DEFEND, SIEGE -> {
                RecruitsClaim claim = this.claim == null || ClaimEvents.recruitsClaimManager == null ? null
                        : ClaimEvents.recruitsClaimManager.getClaim(this.claim);
                if (claim == null) {
                    if (sender != null) sender.sendSystemMessage(Component.translatableWithFallback("chat.recruits.text.captain_mission_refused",
                            "%s: I cannot do that: %s.", captain.getName().getString(),
                            Component.translatableWithFallback("chat.recruits.text.captain_mission_rule_claim", "this claim cannot be chosen")));
                    return;
                }
                mission.start(this.action == SIEGE ? CaptainMission.Type.SIEGE : CaptainMission.Type.DEFEND, claim, sender);
            }
            default -> {
            }
        }
    }

    public MessageCaptainMission fromBytes(FriendlyByteBuf buf) {
        this.captain = buf.readUUID();
        this.action = buf.readByte();
        this.claim = buf.readBoolean() ? buf.readUUID() : null;
        this.value = buf.readVarInt();
        return this;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(this.captain);
        buf.writeByte(this.action);
        buf.writeBoolean(this.claim != null);
        if (this.claim != null) buf.writeUUID(this.claim);
        buf.writeVarInt(this.value);
    }
}
