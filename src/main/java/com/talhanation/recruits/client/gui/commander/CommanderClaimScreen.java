package com.talhanation.recruits.client.gui.commander;

import com.mojang.blaze3d.systems.RenderSystem;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.client.ClientManager;
import com.talhanation.recruits.client.gui.CompanionListScreen;
import com.talhanation.recruits.client.gui.governor.ClaimsList;
import com.talhanation.recruits.client.gui.governor.IClaimSelection;
import com.talhanation.recruits.client.gui.governor.RecruitsClaimEntry;
import com.talhanation.recruits.client.gui.widgets.ListScreenBase;
import com.talhanation.recruits.client.gui.widgets.ListScreenListBase;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.network.MessageCommanderSetMission;
import com.talhanation.recruits.world.RecruitsClaim;
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.scores.Team;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.gui.widget.ExtendedButton;

import javax.annotation.Nullable;
import java.util.Locale;

/**
 * The order tab of the commander: which claim to defend or to besiege, from the same claim list the Governor uses.
 * <p>
 * The list shows what the client knows (claims, factions, diplomacy); whether the order can be carried out the
 * server checks again.
 */
@OnlyIn(Dist.CLIENT)
public class CommanderClaimScreen extends ListScreenBase implements IClaimSelection {
    public enum Mode { DEFEND, SIEGE }

    private static final ResourceLocation TEXTURE = new ResourceLocation(Main.MOD_ID, "textures/gui/select_player.png");
    private static final Component TITLE_DEFEND = Component.translatableWithFallback("gui.recruits.commander.claim_list.title_defend", "Defend which claim?");
    private static final Component TITLE_SIEGE = Component.translatableWithFallback("gui.recruits.commander.claim_list.title_siege", "Besiege which claim?");
    private static final Component BUTTON_DEFEND = Component.translatableWithFallback("gui.recruits.commander.claim_list.start_defend", "Start defence");
    private static final Component BUTTON_SIEGE = Component.translatableWithFallback("gui.recruits.commander.claim_list.start_siege", "Start siege");
    private static final Component TOOLTIP_SELECT = Component.translatableWithFallback("gui.recruits.commander.claim_list.tooltip_select",
            "Select a claim in the list first.");
    private static final Component BUTTON_BACK = Component.translatable("gui.recruits.button.back");
    private static final Component EMPTY_DEFEND = Component.translatableWithFallback("gui.recruits.commander.claim_list.empty_defend",
            "No claims of your faction or of an ally.");
    private static final Component EMPTY_SIEGE = Component.translatableWithFallback("gui.recruits.commander.claim_list.empty_siege",
            "No claims of other factions.");
    private static final Component TOOLTIP_NOT_AT_WAR = Component.translatableWithFallback("gui.recruits.commander.claim_list.tooltip_not_at_war",
            "We are not at war with this faction. The commander never declares war himself.");
    private static final int HEADER_SIZE = 16;
    private static final int FOOTER_SIZE = 32;
    private static final int SEARCH_HEIGHT = 16;
    private static final int UNIT_SIZE = 18;
    private static final int CELL_HEIGHT = 36;

    private final Screen parent;
    private final Player player;
    private final CommanderEntity commander;
    private final Mode mode;

    private ClaimsList claimList;
    private EditBox searchBox;
    private String lastSearch;
    private int units;
    @Nullable
    private RecruitsClaim selected;
    private Button orderButton;
    private CommanderRisk risk;

    public CommanderClaimScreen(Screen parent, Player player, CommanderEntity commander, Mode mode) {
        super(mode == Mode.SIEGE ? TITLE_SIEGE : TITLE_DEFEND, 236, 0);
        this.parent = parent;
        this.player = player;
        this.commander = commander;
        this.mode = mode;
        this.risk = CommanderRisk.fromIndex(commander.getRisk());
    }

    @Override
    protected void init() {
        super.init();

        int gapTop = (int) (this.height * 0.1);
        int gapBottom = (int) (this.height * 0.1);
        guiLeft = guiLeft + 2;
        guiTop = gapTop;

        int minUnits = Mth.ceil((float) (CELL_HEIGHT + SEARCH_HEIGHT + 4) / (float) UNIT_SIZE);
        units = Math.max(minUnits, (height - HEADER_SIZE - FOOTER_SIZE - gapTop - gapBottom - SEARCH_HEIGHT) / UNIT_SIZE);
        ySize = HEADER_SIZE + units * UNIT_SIZE + FOOTER_SIZE;

        if (claimList != null) {
            claimList.updateSize(width, height, guiTop + HEADER_SIZE + SEARCH_HEIGHT, guiTop + HEADER_SIZE + units * UNIT_SIZE);
        } else {
            claimList = new ClaimsList(width, height, guiTop + HEADER_SIZE + SEARCH_HEIGHT, guiTop + HEADER_SIZE + units * UNIT_SIZE, CELL_HEIGHT, this, player);
        }

        String search = searchBox != null ? searchBox.getValue() : "";
        searchBox = new EditBox(font, guiLeft + 8, guiTop + HEADER_SIZE, 220, SEARCH_HEIGHT, Component.literal(""));
        searchBox.setMaxLength(32);
        searchBox.setTextColor(0xFFFFFF);
        searchBox.setValue(search);
        searchBox.setResponder(this::checkSearchStringUpdate);
        addWidget(searchBox);
        addWidget(claimList);
        setInitialFocus(searchBox);

        int buttonY = guiTop + HEADER_SIZE + 5 + units * UNIT_SIZE;
        boolean siege = mode == Mode.SIEGE;
        int buttonW = siege ? 70 : 100;

        orderButton = new ExtendedButton(guiLeft + 7, buttonY, buttonW, 20, siege ? BUTTON_SIEGE : BUTTON_DEFEND, button -> {
            if (selected == null) return;
            byte type = siege ? MessageCommanderSetMission.SIEGE : MessageCommanderSetMission.DEFEND;
            Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderSetMission(commander.getUUID(), type, selected.getUUID(), risk.ordinal()));
            // orders for the Messenger: back to the commander's screen, the Messenger is sent from there
            if (CompanionListScreen.isRemoteOrders(parent)) minecraft.setScreen(parent);
            else onClose();
        });
        addRenderableWidget(orderButton);

        if (siege) {
            Button riskButton = new ExtendedButton(guiLeft + 83, buttonY, 70, 20, riskLabel(risk), button -> {
                risk = CommanderRisk.values()[(risk.ordinal() + 1) % CommanderRisk.values().length];
                button.setMessage(riskLabel(risk));
                button.setTooltip(Tooltip.create(riskTooltip(risk)));
            });
            riskButton.setTooltip(Tooltip.create(riskTooltip(risk)));
            addRenderableWidget(riskButton);
        }
        int backX = siege ? guiLeft + 159 : guiLeft + 129;
        addRenderableWidget(new ExtendedButton(backX, buttonY, buttonW, 20, BUTTON_BACK, button -> minecraft.setScreen(parent)));
        updateOrderButton();
    }

    public static Component riskLabel(CommanderRisk risk) {
        return switch (risk) {
            case CAUTIOUS -> Component.translatableWithFallback("gui.recruits.commander.risk.cautious", "Cautious");
            case NORMAL -> Component.translatableWithFallback("gui.recruits.commander.risk.normal", "Normal");
            case RISKY -> Component.translatableWithFallback("gui.recruits.commander.risk.risky", "Risky");
        };
    }

    public static Component riskTooltip(CommanderRisk risk) {
        return Component.translatableWithFallback("gui.recruits.commander.tooltip.risk",
                "Attacks from a ratio of strength of %s, withdraws below %s. Also sets how high the chance of a siege must be to attack without asking.",
                String.format(Locale.ROOT, "%.1f", risk.attackFrom), String.format(Locale.ROOT, "%.1f", risk.withdrawBelow));
    }

    private void updateOrderButton() {
        if (orderButton == null) return;
        ClaimStatus status = selected == null ? null : getStatus(selected);
        orderButton.active = status == ClaimStatus.FREE;
        if (selected == null) orderButton.setTooltip(Tooltip.create(TOOLTIP_SELECT));
        else if (status == ClaimStatus.TAKEN) orderButton.setTooltip(Tooltip.create(TOOLTIP_NOT_AT_WAR));
        else orderButton.setTooltip(Tooltip.create(Component.translatableWithFallback(
                mode == Mode.SIEGE ? "gui.recruits.commander.claim_list.tooltip_start_siege" : "gui.recruits.commander.claim_list.tooltip_start_defend",
                mode == Mode.SIEGE ? "The commander besieges %s." : "The commander defends %s.", selected.getName())));
    }

    @Override
    public void tick() {
        super.tick();
        if (searchBox != null) searchBox.tick();
    }

    private void checkSearchStringUpdate(String string) {
        if (!(string = string.toLowerCase(Locale.ROOT)).equals(lastSearch)) {
            claimList.setFilter(string);
            lastSearch = string;
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (claimList != null) claimList.mouseClicked(x, y, button);
        boolean flag = super.mouseClicked(x, y, button);
        if (claimList != null && claimList.getFocused() != null) {
            selected = claimList.getFocused().getClaim();
            updateOrderButton();
        }
        return flag;
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        RenderSystem.setShaderTexture(0, TEXTURE);
        guiGraphics.blit(TEXTURE, guiLeft, guiTop, 0, 0, xSize, HEADER_SIZE);
        for (int i = 0; i < units; i++) {
            guiGraphics.blit(TEXTURE, guiLeft, guiTop + HEADER_SIZE + UNIT_SIZE * i, 0, HEADER_SIZE, xSize, UNIT_SIZE);
        }
        guiGraphics.blit(TEXTURE, guiLeft, guiTop + HEADER_SIZE + UNIT_SIZE * units, 0, HEADER_SIZE + UNIT_SIZE, xSize, FOOTER_SIZE);
        guiGraphics.blit(TEXTURE, guiLeft + 10, guiTop + HEADER_SIZE + 6 - 2, xSize, 0, 12, 12);
    }

    @Override
    public void renderForeground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        guiGraphics.drawString(font, title, width / 2 - font.width(title) / 2, guiTop + 5, 4210752, false);
        if (!claimList.isEmpty()) {
            claimList.render(guiGraphics, mouseX, mouseY, delta);
        } else {
            Component empty = mode == Mode.SIEGE ? EMPTY_SIEGE : EMPTY_DEFEND;
            guiGraphics.drawCenteredString(font, empty, width / 2, guiTop + HEADER_SIZE + (units * UNIT_SIZE) / 2 - font.lineHeight / 2, -1);
        }
        searchBox.render(guiGraphics, mouseX, mouseY, delta);
    }

    // ------------------------------------------------------------------ IClaimSelection

    @Nullable
    private String team() {
        Team team = commander.getTeam();
        return team == null ? null : team.getName();
    }

    @Nullable
    private RecruitsDiplomacyManager.DiplomacyStatus relation(RecruitsClaim claim) {
        String team = team();
        if (team == null) return null;
        return ClientManager.diplomacyMap.getOrDefault(team, java.util.Map.of()).get(claim.getOwnerFactionStringID());
    }

    @Override
    public boolean showsClaim(RecruitsClaim claim, Player player) {
        if (claim.isAdmin || claim.getOwnerFaction() == null) return false;
        String team = team();
        if (team == null) return false;
        boolean own = team.equals(claim.getOwnerFactionStringID());
        if (mode == Mode.DEFEND) return own || relation(claim) == RecruitsDiplomacyManager.DiplomacyStatus.ALLY;
        return !own;
    }

    @Override
    public ClaimStatus getStatus(RecruitsClaim claim) {
        if (mode == Mode.DEFEND) return ClaimStatus.FREE;
        return relation(claim) == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY ? ClaimStatus.FREE : ClaimStatus.TAKEN;
    }

    @Override
    public Component getStatusText(RecruitsClaim claim, ClaimStatus status) {
        int distance = distance(claim);
        if (mode == Mode.DEFEND) {
            return Component.translatableWithFallback("gui.recruits.commander.claim_list.distance", "%s blocks away", distance);
        }
        return status == ClaimStatus.FREE
                ? Component.translatableWithFallback("gui.recruits.commander.claim_list.at_war", "At war - %s blocks away", distance)
                : Component.translatableWithFallback("gui.recruits.commander.claim_list.not_at_war", "Not at war - %s blocks away", distance);
    }

    /** From the commander to the nearest chunk of the claim, in blocks. */
    private int distance(RecruitsClaim claim) {
        double best = Double.MAX_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            double dx = chunk.getMiddleBlockX() - commander.getX();
            double dz = chunk.getMiddleBlockZ() - commander.getZ();
            best = Math.min(best, dx * dx + dz * dz);
        }
        return best == Double.MAX_VALUE ? 0 : (int) Math.sqrt(best);
    }

    @Override
    public String getGovernorName(RecruitsClaim claim) {
        return "";
    }

    @Nullable
    @Override
    public RecruitsClaim getSelected() {
        return selected;
    }

    @Override
    public ListScreenListBase<RecruitsClaimEntry> getClaimList() {
        return claimList;
    }
}
