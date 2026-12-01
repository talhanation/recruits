package com.talhanation.recruits.network;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.entities.ai.commander.claim.ClaimScout;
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
 * From the order tab of a commander: set his risk, or send him to defend or to besiege a chosen claim.
 * The claim list on the client is only a choice; the rules are checked here.
 */
public class MessageCommanderSetMission implements Message<MessageCommanderSetMission>, CompanionOrder<CommanderEntity> {
    public static final byte RISK = 0;
    public static final byte DEFEND = 1;
    public static final byte SIEGE = 2;

    private UUID commander;
    private byte type;
    @Nullable
    private UUID claim;
    private int risk;

    public MessageCommanderSetMission() {
    }

    public MessageCommanderSetMission(UUID commander, byte type, @Nullable UUID claim, int risk) {
        this.commander = commander;
        this.type = type;
        this.claim = claim;
        this.risk = risk;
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
        brain.setRisk(CommanderRisk.fromIndex(this.risk));
        if (this.type == RISK) return;

        RecruitsClaim claim = this.claim == null || ClaimEvents.recruitsClaimManager == null ? null
                : ClaimEvents.recruitsClaimManager.getClaim(this.claim);
        if (claim == null || claim.isRemoved) {
            this.tell(sender, commander, Component.translatableWithFallback("chat.recruits.text.commander_siege_rule_claim",
                    "this claim cannot be besieged"));
            return;
        }

        if (this.type == DEFEND) {
            if (claim.isAdmin || !ClaimScout.mayDefend(commander.getTeam(), claim)) {
                this.tell(sender, commander, Component.translatableWithFallback("chat.recruits.text.commander_defend_rule",
                        "it is not a claim of my faction or of an ally"));
                return;
            }
            brain.startDefend(claim);
            return;
        }

        if (this.type == SIEGE) {
            Component reason = SiegeMission.checkRules(commander, claim);
            if (reason != null) {
                this.tell(sender, commander, reason);
                return;
            }
            brain.startSiege(claim);
        }
    }

    private void tell(@Nullable ServerPlayer sender, CommanderEntity commander, Component reason) {
        if (sender == null) return;
        sender.sendSystemMessage(Component.translatableWithFallback("chat.recruits.text.commander_order_refused",
                "%s: I cannot do that: %s.", commander.getName().getString(), reason));
    }

    public MessageCommanderSetMission fromBytes(FriendlyByteBuf buf) {
        this.commander = buf.readUUID();
        this.type = buf.readByte();
        this.claim = buf.readBoolean() ? buf.readUUID() : null;
        this.risk = buf.readVarInt();
        return this;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(this.commander);
        buf.writeByte(this.type);
        buf.writeBoolean(this.claim != null);
        if (this.claim != null) buf.writeUUID(this.claim);
        buf.writeVarInt(this.risk);
    }
}
