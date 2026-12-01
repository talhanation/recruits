package com.talhanation.recruits.client.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.client.ClientManager;
import com.talhanation.recruits.client.gui.component.RecruitsMultiLineEditBox;
import com.talhanation.recruits.network.MessageNobleQuestAction;
import com.talhanation.recruits.world.NobleQuest;
import com.talhanation.recruits.world.NobleQuestRegistry;
import com.talhanation.recruits.world.NobleReputation;
import com.talhanation.recruits.world.NobleVillageInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.gui.widget.ExtendedButton;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Die Missionen eines Nobles als Liste, wie die Rekruten-Trades: links jede Mission mit Bild und Titel (aktive in
 * Gold, fertige in Grün, erledigte grau), rechts die Beschreibung und Annehmen / Abgeben / Ablehnen.
 */
@OnlyIn(Dist.CLIENT)
public class NobleQuestScreen extends RecruitsScreenBase {

    private static final ResourceLocation TEXTURE = new ResourceLocation(Main.MOD_ID, "textures/gui/noble_villager.png");
    private static final Component TITLE = Component.translatable("gui.recruits.noble.quests.title");
    private static final Component BUTTON_ACCEPT = Component.translatable("gui.recruits.noble.quest.accept");
    private static final Component BUTTON_TURN_IN = Component.translatable("gui.recruits.noble.quest.turn_in");
    private static final Component BUTTON_ABANDON = Component.translatable("gui.recruits.noble.quest.abandon");
    private static final Component BUTTON_BACK = Component.translatable("gui.recruits.noble.button.back");
    private static final Component TEXT_NO_OFFERS = Component.translatable("gui.recruits.noble.quest.no_offers");
    private static final Component TEXT_DONE = Component.translatable("gui.recruits.noble.quest.done");
    private static final Component TEXT_OTHER_VILLAGE = Component.translatable("gui.recruits.noble.quest.other_village");

    private static final int LIST_X = 5;
    private static final int LIST_Y = 18;
    private static final int LIST_W = 85;
    private static final int LIST_H = 170;
    private static final int ITEM_H = 32;
    private static final int RIGHT_X = 98;
    private static final int TITLE_Y = 78;

    private static final int COLOR_TEXT = 0xFFE0E0E0;
    private static final int COLOR_ACTIVE = 0xFFFFAA00;
    private static final int COLOR_READY = 0xFF55FF55;
    private static final int COLOR_URGENT = 0xFFFF5555;

    /** One row: an offer of the noble, or a mission of the player (both, if it is an offer he took). */
    private record Row(NobleQuest quest, @Nullable NobleVillageInfo.Active active, boolean done) {
        boolean isActive() {
            return active != null;
        }
    }

    @Nullable
    private NobleVillageInfo shownInfo;
    private QuestList questList;
    @Nullable
    private UUID selectedId;
    private Button primaryButton;
    private Button abandonButton;
    private RecruitsMultiLineEditBox descriptionBox;

    public NobleQuestScreen() {
        super(TITLE, 256, 200);
    }

    @Override
    protected void init() {
        super.init();
        NobleVillageInfo info = ClientManager.nobleInfo;
        this.shownInfo = info;
        if (info == null) {
            this.onClose();
            return;
        }

        this.questList = new QuestList(Minecraft.getInstance(), LIST_W, LIST_H, guiTop + LIST_Y, guiTop + LIST_Y + LIST_H, ITEM_H);
        this.questList.setRenderBackground(false);
        this.questList.setRenderTopAndBottom(false);
        this.questList.setLeftPos(guiLeft + LIST_X);
        this.questList.setRenderSelection(false);
        this.addRenderableWidget(this.questList);

        this.primaryButton = this.addRenderableWidget(new ExtendedButton(guiLeft + 97, guiTop + 53, 75, 20, BUTTON_ACCEPT,
                button -> onPrimary()));
        this.abandonButton = this.addRenderableWidget(new ExtendedButton(guiLeft + 174, guiTop + 53, 75, 20, BUTTON_ABANDON,
                button -> {
                    Row row = getSelected();
                    if (row != null && row.isActive()) {
                        Main.SIMPLE_CHANNEL.sendToServer(MessageNobleQuestAction.abandon(info.nobleId, row.quest().id));
                    }
                }));

        this.descriptionBox = new RecruitsMultiLineEditBox(font, guiLeft + RIGHT_X, guiTop + 91, 150, 97, Component.empty(), Component.empty());
        this.descriptionBox.setEnableEditing(false);
        this.addRenderableWidget(this.descriptionBox);

        this.addRenderableWidget(new ExtendedButton(guiLeft + 256, guiTop + 172, 75, 20, BUTTON_BACK,
                button -> {
                    if (this.minecraft != null) this.minecraft.setScreen(new NobleScreen());
                }));

        fillList(info);
        updateSelection();
    }

    /** The rows: the player's missions first, then the open offers, then the ones done today. */
    private List<Row> buildRows(NobleVillageInfo info) {
        List<Row> active = new ArrayList<>();
        List<Row> open = new ArrayList<>();
        List<Row> done = new ArrayList<>();
        for (int i = 0; i < info.offers.size(); i++) {
            NobleQuest offer = info.offers.get(i);
            NobleVillageInfo.Active mine = info.getActive(offer.id);
            boolean taken = i < info.offerTaken.size() && info.offerTaken.get(i);
            if (mine != null) active.add(new Row(mine.quest(), mine, false));
            else if (taken) done.add(new Row(offer, null, true));
            else open.add(new Row(offer, null, false));
        }
        // missions of this noble no longer offered, messengers who hand in here
        for (NobleVillageInfo.Active mine : info.active) {
            boolean listed = false;
            for (Row row : active) listed |= row.quest().id.equals(mine.quest().id);
            if (!listed) active.add(new Row(mine.quest(), mine, false));
        }
        List<Row> rows = new ArrayList<>(active);
        rows.addAll(open);
        rows.addAll(done);
        return rows;
    }

    private void fillList(NobleVillageInfo info) {
        questList.clearRows();
        QuestList.QuestEntry toSelect = null;
        for (Row row : buildRows(info)) {
            QuestList.QuestEntry entry = questList.new QuestEntry(row);
            questList.addRow(entry);
            if (row.quest().id.equals(selectedId)) toSelect = entry;
        }
        if (toSelect == null && !questList.children().isEmpty()) toSelect = questList.children().get(0);
        questList.setSelected(toSelect);
    }

    @Nullable
    private Row getSelected() {
        QuestList.QuestEntry entry = questList == null ? null : questList.getSelected();
        return entry == null ? null : entry.row;
    }

    private void onPrimary() {
        NobleVillageInfo info = shownInfo;
        Row row = getSelected();
        if (info == null || row == null || row.done()) return;
        if (row.isActive()) Main.SIMPLE_CHANNEL.sendToServer(MessageNobleQuestAction.turnIn(info.nobleId, row.quest().id));
        else Main.SIMPLE_CHANNEL.sendToServer(MessageNobleQuestAction.accept(info.nobleId, row.quest().id));
    }

    @Override
    public void tick() {
        super.tick();
        if (descriptionBox != null) descriptionBox.tick();
        // new info from the server (after accepting, turning in ...): rebuild, keep the selection
        if (ClientManager.nobleInfo != shownInfo) {
            shownInfo = ClientManager.nobleInfo;
            if (shownInfo == null) {
                this.onClose();
                return;
            }
            fillList(shownInfo);
        }
        updateButtons();
    }

    private void updateSelection() {
        Row row = getSelected();
        selectedId = row == null ? null : row.quest().id;
        if (descriptionBox != null) {
            descriptionBox.setValue(row == null ? "" : describe(row).getString());
            descriptionBox.setScrollAmount(0);
        }
        updateButtons();
    }

    private void updateButtons() {
        if (primaryButton == null || abandonButton == null) return;
        NobleVillageInfo info = shownInfo;
        Row row = getSelected();
        if (info == null || row == null || row.done()) {
            primaryButton.setMessage(BUTTON_ACCEPT);
            primaryButton.active = false;
            abandonButton.active = false;
            return;
        }
        if (row.isActive()) {
            primaryButton.setMessage(BUTTON_TURN_IN);
            primaryButton.active = !info.isHostile() && row.active().turnInHere() && isReady(row);
            abandonButton.active = true;
        } else {
            primaryButton.setMessage(BUTTON_ACCEPT);
            primaryButton.active = !info.isHostile() && info.activeTotal < NobleQuestRegistry.MAX_ACTIVE;
            abandonButton.active = false;
        }
    }

    /** Can be turned in now (what the client can see: items and coins; the server checks again). */
    private boolean isReady(Row row) {
        NobleVillageInfo.Active active = row.active();
        if (active == null) return false;
        if (active.completed()) return true;
        NobleQuest quest = row.quest();
        Player player = Minecraft.getInstance().player;
        if (player == null) return false;
        return switch (quest.type) {
            case DELIVERY, MESSENGER -> !quest.needsItems() || quest.countDeliveryItems(player) >= quest.count;
            case TRIBUTE -> countCurrency(player) >= quest.count;
            // the server counts the animals on the lead
            case ANIMALS -> true;
            default -> false;
        };
    }

    private static int countCurrency(Player player) {
        ItemStack currency = ClientManager.currency;
        if (currency == null) return 0;
        int count = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (!stack.isEmpty() && stack.is(currency.getItem())) count += stack.getCount();
        }
        return count;
    }

    /** Description, reward and state of a row, for the text box. */
    private Component describe(Row row) {
        NobleQuest quest = row.quest();
        MutableComponent text = Component.empty().append(quest.getDescription());
        text.append("\n\n").append(Component.translatable("gui.recruits.noble.quest.reward",
                NobleReputation.format(quest.rewardReputation), quest.rewardCurrency));
        if (quest.urgent && !row.isActive()) {
            text.append("\n").append(Component.translatableWithFallback("gui.recruits.noble.quest.urgent",
                    "Urgent: stays a few days."));
        }
        NobleVillageInfo.Active active = row.active();
        if (active != null) {
            text.append("\n\n").append(getStatus(row));
            long minutes = Math.max(0L, active.ticksLeft()) / 1200L;
            text.append("\n").append(Component.translatable("gui.recruits.noble.quest.time_left", minutes));
            if (!active.turnInHere()) text.append("\n").append(TEXT_OTHER_VILLAGE);
        } else if (row.done()) {
            text.append("\n\n").append(Component.translatableWithFallback("gui.recruits.noble.quest.taken", "Done today."));
        }
        return text;
    }

    /** Progress of a mission of the player. */
    private Component getStatus(Row row) {
        NobleVillageInfo.Active active = row.active();
        NobleQuest quest = row.quest();
        if (active == null) return Component.empty();
        if (active.completed()) return TEXT_DONE;
        Player player = Minecraft.getInstance().player;
        return switch (quest.type) {
            case DELIVERY, MESSENGER -> quest.needsItems()
                    ? Component.translatable("gui.recruits.noble.quest.inventory",
                    Math.min(player == null ? 0 : quest.countDeliveryItems(player), quest.count), quest.count)
                    : Component.translatableWithFallback("gui.recruits.noble.quest.go_there", "Go to %s.", quest.targetName);
            case TRIBUTE -> Component.translatable("gui.recruits.noble.quest.inventory",
                    Math.min(player == null ? 0 : countCurrency(player), quest.count), quest.count);
            case GUARD -> Component.translatableWithFallback("gui.recruits.noble.quest.guard_progress", "Night watch: %s %%",
                    active.progress() * 100 / Math.max(1, quest.count));
            case RAID_DEFENSE -> Component.translatableWithFallback("gui.recruits.noble.quest.raid_running", "The raid is still going on.");
            case ANIMALS -> Component.translatableWithFallback("gui.recruits.noble.quest.animals_hint", "Bring them here on a lead.");
            default -> Component.translatable("gui.recruits.noble.quest.progress", active.progress(), quest.count);
        };
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderColor(1F, 1F, 1F, 1F);
        RenderSystem.setShaderTexture(0, TEXTURE);
        guiGraphics.blit(TEXTURE, guiLeft, guiTop, 0, 0, xSize, ySize);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(guiGraphics, mouseX, mouseY, partialTick);
        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void renderForeground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        guiGraphics.drawString(font, TITLE, guiLeft + 10, guiTop + 7, FONT_COLOR, false);
        NobleVillageInfo info = shownInfo;
        if (info == null) return;

        Component count = Component.translatableWithFallback("gui.recruits.noble.quest.active_count", "Active: %s/%s",
                info.activeTotal, NobleQuestRegistry.MAX_ACTIVE);
        guiGraphics.drawString(font, count, guiLeft + RIGHT_X, guiTop + 7, FONT_COLOR, false);

        if (questList.children().isEmpty()) {
            guiGraphics.drawString(font, TEXT_NO_OFFERS, guiLeft + RIGHT_X, guiTop + 22, FONT_COLOR, false);
            return;
        }

        Row row = getSelected();
        if (row == null) return;
        // the selected mission: its picture and title, its state
        guiGraphics.renderFakeItem(row.quest().getIcon(), guiLeft + RIGHT_X, guiTop + 20);
        List<FormattedCharSequence> lines = font.split(row.quest().getTitle(), 130);
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            guiGraphics.drawString(font, lines.get(i), guiLeft + RIGHT_X + 20, guiTop + 20 + i * 10, FONT_COLOR, false);
        }
        if (row.isActive()) {
            String status = font.plainSubstrByWidth(getStatus(row).getString(), 150);
            guiGraphics.drawString(font, status, guiLeft + RIGHT_X, guiTop + 41, FONT_COLOR, false);
        }
        Component reward = Component.translatable("gui.recruits.noble.quest.reward",
                NobleReputation.format(row.quest().rewardReputation), row.quest().rewardCurrency);
        guiGraphics.drawString(font, font.plainSubstrByWidth(reward.getString(), 150), guiLeft + RIGHT_X, guiTop + TITLE_Y, FONT_COLOR, false);
    }

    /* ===================== Liste ===================== */

    private class QuestList extends ObjectSelectionList<QuestList.QuestEntry> {

        QuestList(Minecraft mc, int width, int height, int top, int bottom, int itemHeight) {
            super(mc, width, height, top, bottom, itemHeight);
        }

        void clearRows() {
            super.clearEntries();
        }

        void addRow(QuestEntry entry) {
            super.addEntry(entry);
        }

        @Override
        protected int getScrollbarPosition() {
            return this.getRowLeft() + this.getRowWidth() + 5;
        }

        @Override
        public int getRowLeft() {
            return super.getRowLeft() - 7;
        }

        @Override
        public int getRowWidth() {
            return LIST_W - 12;
        }

        @Override
        public void setSelected(@Nullable QuestEntry entry) {
            super.setSelected(entry);
            NobleQuestScreen.this.updateSelection();
        }

        class QuestEntry extends ObjectSelectionList.Entry<QuestEntry> {
            final Row row;

            QuestEntry(Row row) {
                this.row = row;
            }

            @Override
            public void render(GuiGraphics guiGraphics, int index, int top, int left, int entryWidth, int entryHeight,
                               int mouseX, int mouseY, boolean hovered, float partialTicks) {
                int rowLeft = QuestList.this.getRowLeft();
                int rowWidth = QuestList.this.getRowWidth();
                boolean selected = QuestList.this.getSelected() == this;

                int textureY = row.done() ? 46 : (selected || hovered) ? 86 : 66;
                guiGraphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                RenderSystem.enableBlend();
                RenderSystem.enableDepthTest();
                guiGraphics.blitNineSliced(AbstractButton.WIDGETS_LOCATION, rowLeft, top, rowWidth, entryHeight - 2, 20, 4, 200, 20, 0, textureY);

                NobleQuest quest = row.quest();
                guiGraphics.renderFakeItem(quest.getIcon(), rowLeft + 3, top + 3);

                int color = COLOR_TEXT;
                if (row.isActive()) color = row.active().completed() ? COLOR_READY : COLOR_ACTIVE;
                else if (row.done()) color = 0xFFA0A0A0;

                int textX = rowLeft + 22;
                int textWidth = rowWidth - 24;
                List<FormattedCharSequence> lines = font.split(quest.getTitle(), textWidth);
                for (int i = 0; i < Math.min(2, lines.size()); i++) {
                    guiGraphics.drawString(font, lines.get(i), textX, top + 4 + i * 9, color, false);
                }

                // below the picture: the state at a glance
                String mark;
                int markColor = color;
                if (row.isActive()) mark = row.active().completed() ? "✔" : row.active().progress() + "/" + quest.count;
                else if (row.done()) mark = "✔";
                else if (quest.urgent) {
                    mark = "!";
                    markColor = COLOR_URGENT;
                } else mark = NobleReputation.format(quest.rewardReputation);
                guiGraphics.drawString(font, font.plainSubstrByWidth(mark, 20), rowLeft + 4, top + 21, markColor, false);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                QuestList.this.setSelected(this);
                return true;
            }

            @Override
            public Component getNarration() {
                return row.quest().getTitle();
            }
        }
    }
}
