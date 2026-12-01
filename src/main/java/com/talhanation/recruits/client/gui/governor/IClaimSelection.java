package com.talhanation.recruits.client.gui.governor;

import com.talhanation.recruits.client.gui.widgets.ListScreenListBase;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

import javax.annotation.Nullable;

public interface IClaimSelection {
    @Nullable
    RecruitsClaim getSelected();

    ListScreenListBase<RecruitsClaimEntry> getClaimList();

    /** Status line of a claim in the list (free, governed by …, this Governor). */
    ClaimStatus getStatus(RecruitsClaim claim);

    /** Name of the Governor in office in this claim, "" if none. */
    String getGovernorName(RecruitsClaim claim);

    /** Whether the claim belongs in the list. Default: the player's own claims, as the Governor needs them. */
    default boolean showsClaim(RecruitsClaim claim, Player player) {
        return claim.getPlayerInfo() != null && player.getUUID().equals(claim.getPlayerInfo().getUUID());
    }

    /** The status line of a claim. Null: the line of the Governor's list. */
    @Nullable
    default Component getStatusText(RecruitsClaim claim, ClaimStatus status) {
        return null;
    }

    enum ClaimStatus {
        FREE,
        CURRENT,
        TAKEN
    }
}
