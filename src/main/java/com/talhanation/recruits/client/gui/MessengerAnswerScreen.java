package com.talhanation.recruits.client.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.client.gui.component.RecruitsMultiLineEditBox;
import com.talhanation.recruits.entities.MessengerEntity;
import com.talhanation.recruits.network.MessageAnswerMessenger;
import com.talhanation.recruits.world.RecruitsPlayerInfo;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.client.gui.widget.ExtendedButton;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;

/**
 * The letter the messenger brought.
 * <p>
 * The target player reads the message and can write an answer: a button switches the one big text box between the
 * message and the answer, so neither has to be made smaller. "Send back" takes the answer along if he wrote one.
 * <p>
 * Back at the owner the same screen shows the answer ({@link #reply}): read only, "Read" or "Write back".
 */
public class MessengerAnswerScreen extends RecruitsScreenBase {

    private static final ResourceLocation TEXTURE = new ResourceLocation(Main.MOD_ID, "textures/gui/professions/blank_gui.png");
    private static final MutableComponent BUTTON_OK = Component.translatable("gui.recruits.inv.text.ok_messenger");
    private static final Component BUTTON_WRITE_REPLY = Component.translatableWithFallback("gui.recruits.messenger.answer.write_reply", "Write answer");
    private static final Component BUTTON_SHOW_MESSAGE = Component.translatableWithFallback("gui.recruits.messenger.answer.show_message", "Show message");
    private static final Component BUTTON_SEND_REPLY = Component.translatableWithFallback("gui.recruits.messenger.answer.send_reply", "Send answer");
    private static final Component BUTTON_READ = Component.translatableWithFallback("gui.recruits.messenger.answer.read", "Read");
    private static final Component BUTTON_WRITE_BACK = Component.translatableWithFallback("gui.recruits.messenger.answer.write_back", "Write back");
    private static final int MAX_REPLY_LENGTH = 512;
    private static final int FONT_COLOR = 4210752;

    private final Player player;
    private final MessengerEntity messenger;
    private final String message;
    /** The target player (reading the message) or who answered (the owner reading the answer). */
    private final RecruitsPlayerInfo playerInfo;
    /** Not null: the owner reads the answer this player wrote. */
    @Nullable
    private final String replyFrom;

    private RecruitsMultiLineEditBox textFieldMessage;
    private RecruitsMultiLineEditBox textFieldReply;
    /** Kept over a resize of the window. */
    private String replyText = "";
    private boolean showReply;
    private Button sendButton;

    public MessengerAnswerScreen(MessengerEntity messenger, Player player, String message, RecruitsPlayerInfo playerInfo) {
        this(messenger, player, message, playerInfo, null);
    }

    private MessengerAnswerScreen(MessengerEntity messenger, Player player, String message, RecruitsPlayerInfo playerInfo, @Nullable String replyFrom) {
        super(Component.literal(""), 197,250);
        this.player = player;
        this.messenger = messenger;
        this.message = message;
        this.playerInfo = playerInfo;
        this.replyFrom = replyFrom;
    }

    /** The owner reads the answer the messenger brought back. */
    public static MessengerAnswerScreen reply(MessengerEntity messenger, Player player, String reply, RecruitsPlayerInfo from, String fromName) {
        return new MessengerAnswerScreen(messenger, player, reply, from, fromName);
    }

    private boolean isReadingReply() {
        return this.replyFrom != null;
    }

    @Override
    protected void init() {
        super.init();
        if (this.textFieldReply != null) this.replyText = this.textFieldReply.getValue();

        this.textFieldMessage = new RecruitsMultiLineEditBox(font, guiLeft + 3, guiTop + ySize - 215, 186, 165, Component.empty(), Component.empty());
        this.textFieldMessage.setValue(message);
        this.textFieldMessage.setEnableEditing(false);
        addRenderableWidget(textFieldMessage);

        if (this.isReadingReply()) {
            addRenderableWidget(new ExtendedButton(guiLeft + 33, guiTop + ySize - 48, 128, 20, BUTTON_READ, button -> {
                Main.SIMPLE_CHANNEL.sendToServer(new MessageAnswerMessenger(messenger.getUUID(), MessageAnswerMessenger.READ_REPLY, ""));
                onClose();
            }));
            addRenderableWidget(new ExtendedButton(guiLeft + 33, guiTop + ySize - 26, 128, 20, BUTTON_WRITE_BACK, button -> {
                Main.SIMPLE_CHANNEL.sendToServer(new MessageAnswerMessenger(messenger.getUUID(), MessageAnswerMessenger.READ_REPLY, ""));
                minecraft.setScreen(new MessengerScreen(messenger, player, playerInfo));
            }));
            return;
        }

        this.textFieldReply = new RecruitsMultiLineEditBox(font, guiLeft + 3, guiTop + ySize - 215, 186, 165, Component.empty(), Component.empty());
        this.textFieldReply.setCharacterLimit(MAX_REPLY_LENGTH);
        this.textFieldReply.setValue(replyText);
        this.textFieldReply.setEnableEditing(true);
        this.textFieldReply.setValueListener(text -> this.updateSendButton());
        addRenderableWidget(textFieldReply);

        // the box stays big: this switches it between the message and the answer
        addRenderableWidget(new ExtendedButton(guiLeft + 33, guiTop + ySize - 48, 128, 20, toggleLabel(), button -> {
            this.showReply = !this.showReply;
            button.setMessage(toggleLabel());
            this.updateBoxes();
        }));

        this.sendButton = addRenderableWidget(new ExtendedButton(guiLeft + 33, guiTop + ySize - 26, 128, 20, BUTTON_OK, button -> {
            Main.SIMPLE_CHANNEL.sendToServer(new MessageAnswerMessenger(messenger.getUUID(), MessageAnswerMessenger.ANSWER, textFieldReply.getValue()));
            onClose();
        }));
        this.updateBoxes();
    }

    private Component toggleLabel() {
        return this.showReply ? BUTTON_SHOW_MESSAGE : BUTTON_WRITE_REPLY;
    }

    /** One box at a time: the message or the answer. */
    private void updateBoxes() {
        this.textFieldMessage.visible = !this.showReply;
        this.textFieldReply.visible = this.showReply;
        this.textFieldReply.active = this.showReply;
        if (this.showReply) this.setFocused(this.textFieldReply);
        else if (this.getFocused() == this.textFieldReply) this.setFocused(null);
        this.updateSendButton();
    }

    /** "Send back" without an answer, "Send answer" with one. */
    private void updateSendButton() {
        if (this.sendButton == null || this.textFieldReply == null) return;
        this.sendButton.setMessage(this.textFieldReply.getValue().isBlank() ? BUTTON_OK : BUTTON_SEND_REPLY);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            this.onClose();
            return true;
        }
        // writing the answer: the keys go to its box, the inventory key must not close the screen
        if (this.showReply && this.textFieldReply != null) {
            this.setFocused(this.textFieldReply);
            this.textFieldReply.keyPressed(key, scanCode, modifiers);
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    public void tick() {
        super.tick();
        if(textFieldMessage != null) this.textFieldMessage.tick();
        if(textFieldReply != null) this.textFieldReply.tick();
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderColor(1F, 1F, 1F, 1F);
        RenderSystem.setShaderTexture(0, TEXTURE);
        guiGraphics.blit(TEXTURE, guiLeft, guiTop, 0, 0, xSize, ySize);
    }

    @Override
    public void renderForeground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        // reading the answer: from who answered to the owner
        String from = this.isReadingReply() ? this.replyFrom : this.messenger.getOwnerName();
        String to = this.isReadingReply() ? this.messenger.getOwnerName() : playerInfo.getName();

        guiGraphics.drawString(font, "From:", guiLeft + 9, guiTop + 9, FONT_COLOR, false);
        guiGraphics.drawString(font, "To:", guiLeft + 9,  guiTop + 20, FONT_COLOR, false);
        guiGraphics.drawString(font, "" + from, guiLeft + 50,  guiTop + 9, FONT_COLOR, false);
        guiGraphics.drawString(font, "" + to, guiLeft + 50,  guiTop + 20, FONT_COLOR, false);

        if (this.isReadingReply()) return;

        String unit = "min";
        int time = this.messenger.getWaitingTime() / 20;
        if (time <= 100) unit = "sec";
        else time = time / 60;
        guiGraphics.drawString(font, "Time: " + time + unit, guiLeft + 130, guiTop + 9, FONT_COLOR, false);

        // the item he brings, next to the button that hands it over
        if(!messenger.getMainHandItem().isEmpty()){
            guiGraphics.renderFakeItem(messenger.getMainHandItem(), guiLeft + 166, guiTop + ySize - 24);
            guiGraphics.renderItemDecorations(font, messenger.getMainHandItem(),guiLeft + 166, guiTop + ySize - 24);
        }
    }
}
