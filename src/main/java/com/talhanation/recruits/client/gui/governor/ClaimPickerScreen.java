package com.talhanation.recruits.client.gui.governor;

import com.mojang.blaze3d.systems.RenderSystem;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.client.gui.widgets.ListScreenBase;
import com.talhanation.recruits.client.gui.widgets.ListScreenListBase;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.gui.widget.ExtendedButton;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Choosing a claim, the same look as the claim list of the Governor ({@link SelectClaimScreen}): a search
 * field, the list, [choose] and [back]. Which claims are listed and what their status line says, the
 * {@link Source} decides - the defend and siege orders of the commander, the home harbour of the captain.
 */
@OnlyIn(Dist.CLIENT)
public class ClaimPickerScreen extends ListScreenBase implements IClaimSelection {

    /** What the list shows. A claim can be chosen if its status is FREE or CURRENT. */
    public interface Source {
        boolean showsClaim(RecruitsClaim claim, Player player);

        ClaimStatus getStatus(RecruitsClaim claim);

        @Nullable
        Component getStatusText(RecruitsClaim claim, ClaimStatus status);

        /** Tooltip of the choose button when the chosen claim cannot be taken. */
        default Component blockedTooltip() {
            return Component.translatableWithFallback("gui.recruits.claim_picker.blocked", "This claim cannot be chosen.");
        }
    }

    private static final ResourceLocation TEXTURE = new ResourceLocation(Main.MOD_ID, "textures/gui/select_player.png");
    private static final Component BUTTON_BACK = Component.translatable("gui.recruits.button.back");
    private static final Component EMPTY = Component.translatableWithFallback("gui.recruits.claim_picker.empty", "No claims to choose from.");
    private static final int HEADER_SIZE = 16;
    private static final int FOOTER_SIZE = 32;
    private static final int SEARCH_HEIGHT = 16;
    private static final int UNIT_SIZE = 18;
    private static final int CELL_HEIGHT = 36;

    private final Screen parent;
    private final Player player;
    private final Component title;
    private final Component chooseLabel;
    private final Component chooseTooltip;
    private final Source source;
    private final Consumer<RecruitsClaim> onChoose;

    private ClaimsList claimList;
    private EditBox searchBox;
    private String lastSearch;
    private int units;
    @Nullable
    private RecruitsClaim selected;
    private Button chooseButton;

    /**
     * @param onChoose called with the chosen claim; the parent screen is shown again right after
     */
    public ClaimPickerScreen(Screen parent, Player player, Component title, Component chooseLabel, Component chooseTooltip,
                             Source source, @Nullable RecruitsClaim selected, Consumer<RecruitsClaim> onChoose) {
        super(title, 236, 0);
        this.parent = parent;
        this.player = player;
        this.title = title;
        this.chooseLabel = chooseLabel;
        this.chooseTooltip = chooseTooltip;
        this.source = source;
        this.selected = selected;
        this.onChoose = onChoose;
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
        chooseButton = new ExtendedButton(guiLeft + 7, buttonY, 100, 20, chooseLabel, button -> {
            if (selected == null || !canChoose(selected)) return;
            onChoose.accept(selected);
            minecraft.setScreen(parent);
        });
        Button backButton = new ExtendedButton(guiLeft + 129, buttonY, 100, 20, BUTTON_BACK, button -> minecraft.setScreen(parent));
        updateChooseButton();
        addRenderableWidget(chooseButton);
        addRenderableWidget(backButton);
    }

    private boolean canChoose(RecruitsClaim claim) {
        ClaimStatus status = source.getStatus(claim);
        return status == ClaimStatus.FREE || status == ClaimStatus.CURRENT;
    }

    private void updateChooseButton() {
        if (chooseButton == null) return;
        chooseButton.active = selected != null && canChoose(selected);
        chooseButton.setTooltip(Tooltip.create(selected != null && !canChoose(selected) ? source.blockedTooltip() : chooseTooltip));
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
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
            updateChooseButton();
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
            guiGraphics.drawCenteredString(font, EMPTY, width / 2, guiTop + HEADER_SIZE + (units * UNIT_SIZE) / 2 - font.lineHeight / 2, -1);
        }
        searchBox.render(guiGraphics, mouseX, mouseY, delta);
    }

    // ------------------------------------------------------------------ IClaimSelection

    @Nullable
    @Override
    public RecruitsClaim getSelected() {
        return selected;
    }

    @Override
    public ListScreenListBase<RecruitsClaimEntry> getClaimList() {
        return claimList;
    }

    @Override
    public boolean showsClaim(RecruitsClaim claim, Player player) {
        return source.showsClaim(claim, player);
    }

    @Override
    public ClaimStatus getStatus(RecruitsClaim claim) {
        return source.getStatus(claim);
    }

    @Nullable
    @Override
    public Component getStatusText(RecruitsClaim claim, ClaimStatus status) {
        return source.getStatusText(claim, status);
    }

    @Override
    public String getGovernorName(RecruitsClaim claim) {
        return "";
    }
}
