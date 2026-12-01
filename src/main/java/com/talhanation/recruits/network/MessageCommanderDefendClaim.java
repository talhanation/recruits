package com.talhanation.recruits.network;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.claim.ClaimScout;
import com.talhanation.recruits.world.RecruitsClaim;
import de.maxhenkel.corelib.net.Message;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Order to a commander: defend a claim, or stop defending.
 * <p>
 * Which claim: the one the player stands in, if the commander may defend it; else the one the commander stands in.
 * Sent through a Messenger there is no player on the spot, so it is the claim of the commander.
 * (The list of claims to choose from comes with the order tab of the commander screen.)
 */
public class MessageCommanderDefendClaim implements Message<MessageCommanderDefendClaim>, CompanionOrder<CommanderEntity> {
    private UUID commander;
    private boolean defend;

    public MessageCommanderDefendClaim() {
    }

    public MessageCommanderDefendClaim(UUID commander, boolean defend) {
        this.commander = commander;
        this.defend = defend;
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

    @Override
    public void applyTo(CommanderEntity commander, @Nullable ServerPlayer sender) {
        CommanderBrain brain = commander.getCommanderBrain();
        if (brain == null) return;

        if (!this.defend) {
            if (brain.defend.isActive()) brain.stopDefend();
            return;
        }

        RecruitsClaim claim = null;
        if (sender != null) claim = claimAt(new ChunkPos(sender.blockPosition()), commander);
        if (claim == null) claim = claimAt(new ChunkPos(commander.blockPosition()), commander);

        if (claim == null) {
            if (sender != null) {
                sender.sendSystemMessage(Component.translatableWithFallback("chat.recruits.text.commander_defend_no_claim",
                        "%s: Stand in a claim of your faction or of an ally, then give the order.", commander.getName().getString()));
            }
            return;
        }
        brain.startDefend(claim);
    }

    /** The commander has to be in the world: his brain and the claims around him decide. */
    @Override
    public boolean needsWorld() {
        return true;
    }

    @Nullable
    private static RecruitsClaim claimAt(ChunkPos pos, CommanderEntity commander) {
        if (ClaimEvents.recruitsClaimManager == null) return null;
        RecruitsClaim claim = ClaimEvents.recruitsClaimManager.getClaim(pos);
        if (claim == null || claim.isRemoved || claim.isAdmin) return null;
        return ClaimScout.mayDefend(commander.getTeam(), claim) ? claim : null;
    }

    public MessageCommanderDefendClaim fromBytes(FriendlyByteBuf buf) {
        this.commander = buf.readUUID();
        this.defend = buf.readBoolean();
        return this;
    }

    public void toBytes(FriendlyByteBuf buf) {
        buf.writeUUID(this.commander);
        buf.writeBoolean(this.defend);
    }
}
