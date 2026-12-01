package com.talhanation.recruits.client.gui.commander;

import com.mojang.blaze3d.systems.RenderSystem;
import com.talhanation.recruits.Main;
import com.talhanation.recruits.client.gui.RecruitsScreenBase;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.network.MessageCommanderRequestStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.gui.widget.ExtendedButton;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The status tab of the commander: what he is doing on every level, his army, and on a siege the chance, the
 * defenders, the wall and the time left. Asks the server once a second while it is open.
 */
@OnlyIn(Dist.CLIENT)
public class CommanderStatusScreen extends RecruitsScreenBase {
    private static final ResourceLocation TEXTURE = new ResourceLocation(Main.MOD_ID, "textures/gui/professions/blank_gui.png");
    private static final int TEXTURE_W = 195;
    private static final int TEXTURE_H = 160;
    private static final int LINE = 11;
    private static final int LABEL_COLOR = 4210752;
    private static final Component TITLE = Component.translatableWithFallback("gui.recruits.commander.status.title", "Status");
    private static final Component WAITING = Component.translatableWithFallback("gui.recruits.commander.status.waiting", "Asking the commander...");
    private static final Component BUTTON_BACK = Component.translatable("gui.recruits.button.back");

    private final Screen parent;
    private final CommanderEntity commander;
    @Nullable
    private CompoundTag status;
    private int leftPos;
    private int topPos;
    private int requestTicks;

    public CommanderStatusScreen(Screen parent, CommanderEntity commander) {
        super(TITLE, TEXTURE_W, TEXTURE_H);
        this.parent = parent;
        this.commander = commander;
    }

    @Override
    protected void init() {
        super.init();
        this.leftPos = (this.width - TEXTURE_W) / 2;
        this.topPos = (this.height - TEXTURE_H) / 2;
        addRenderableWidget(new ExtendedButton(leftPos + TEXTURE_W - 58, topPos + TEXTURE_H - 24, 50, 18, BUTTON_BACK,
                button -> minecraft.setScreen(parent)));
        request();
    }

    @Override
    public void tick() {
        super.tick();
        if (++requestTicks >= 20) request();
    }

    private void request() {
        requestTicks = 0;
        Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderRequestStatus(commander.getUUID()));
    }

    /** New status from the server. */
    public void update(java.util.UUID commander, CompoundTag status) {
        if (this.commander.getUUID().equals(commander)) this.status = status;
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        super.renderBackground(guiGraphics, mouseX, mouseY, delta);
        RenderSystem.setShaderTexture(0, TEXTURE);
        guiGraphics.blit(TEXTURE, leftPos, topPos, 0, 0, TEXTURE_W, TEXTURE_H);
    }

    @Override
    public void renderForeground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        int x = leftPos + 8;
        int y = topPos + 7;
        guiGraphics.drawString(font, commander.getName().copy().append(" - ").append(TITLE), x, y, LABEL_COLOR, false);
        y += LINE + 3;

        if (status == null) {
            guiGraphics.drawString(font, WAITING, x, y, LABEL_COLOR, false);
            return;
        }
        int maxWidth = TEXTURE_W - 16;
        for (Component line : lines(status)) {
            for (var part : font.split(line, maxWidth)) {
                if (y > topPos + TEXTURE_H - 30) return;
                guiGraphics.drawString(font, part, x, y, LABEL_COLOR, false);
                y += LINE;
            }
        }
    }

    /** The lines to show, from the status the server sent. */
    private static List<Component> lines(CompoundTag status) {
        List<Component> lines = new ArrayList<>();
        String mission = status.getString("Mission");
        String claim = status.getString("Claim");

        MutableComponent missionName = switch (mission) {
            case "defend" -> Component.translatableWithFallback("gui.recruits.commander.status.mission_defend", "Defending %s", claim);
            case "siege" -> Component.translatableWithFallback("gui.recruits.commander.status.mission_siege", "Besieging %s", claim);
            case "patrol" -> Component.translatableWithFallback("gui.recruits.commander.status.mission_patrol", "Patrol");
            default -> Component.translatableWithFallback("gui.recruits.commander.status.mission_none", "No order");
        };
        lines.add(label("gui.recruits.commander.status.mission", "Mission: %s", missionName));
        lines.add(label("gui.recruits.commander.status.state", "State: %s", phase(status.getString("Phase"))));
        if (status.getBoolean("Fighting")) {
            lines.add(label("gui.recruits.commander.status.battle", "Battle: %s, ratio %s",
                    phase(status.getString("Battle")), format(status.getDouble("Ratio"))));
        }

        int present = status.getInt("Present");
        int size = status.getInt("Size");
        lines.add(label("gui.recruits.commander.status.army", "Army: %s of %s here", present, size));
        lines.add(label("gui.recruits.commander.status.morale", "Morale: average %s, %s%% below 20",
                status.getInt("Morale"), status.getInt("LowMorale")));
        lines.add(label("gui.recruits.commander.status.risk", "Risk: %s",
                CommanderClaimScreen.riskLabel(CommanderRisk.fromIndex(status.getInt("Risk")))));

        if ("defend".equals(mission) && status.getBoolean("UnderSiege")) {
            lines.add(Component.translatableWithFallback("gui.recruits.commander.status.besieged", "The claim is under siege!")
                    .withStyle(ChatFormatting.DARK_RED));
        }

        if ("siege".equals(mission)) {
            if (status.contains("Chance")) {
                lines.add(label("gui.recruits.commander.status.chance", "Chance: %s%% - \u2248 %s defenders",
                        status.getInt("Chance"), status.getInt("Defenders")));
            }
            if (status.contains("Reason")) {
                Component reason = Component.Serializer.fromJson(status.getString("Reason"));
                if (reason != null) lines.add(reason.copy().withStyle(ChatFormatting.DARK_GRAY));
            }
            String access = status.getString("Access");
            Component way = switch (access) {
                case "OPEN" -> Component.translatableWithFallback("gui.recruits.commander.status.access_open", "open");
                case "BREACH" -> status.getBoolean("BreachOpen")
                        ? Component.translatableWithFallback("gui.recruits.commander.status.access_broken", "wall broken")
                        : Component.translatableWithFallback("gui.recruits.commander.status.access_breach", "wall, %s blocks thick", status.getInt("Thickness"));
                case "CLOSED" -> Component.translatableWithFallback("gui.recruits.commander.status.access_closed", "no way in");
                default -> Component.literal("-");
            };
            lines.add(label("gui.recruits.commander.status.access", "Way in: %s - %s explosion pots", way, status.getInt("Ammo")));
            lines.add(label("gui.recruits.commander.status.inside", "In the claim: %s of %s needed",
                    status.getInt("Inside"), status.getInt("Needed")));
            if (status.getBoolean("UnderSiege")) {
                int seconds = status.getInt("Health") / 3 * 5; // 3 per siege tick, a siege tick every 100 ticks
                lines.add(label("gui.recruits.commander.status.time_left", "Siege running, about %s:%s left",
                        seconds / 60, String.format(Locale.ROOT, "%02d", seconds % 60)));
            }
        }
        return lines;
    }

    private static Component label(String key, String fallback, Object... args) {
        return Component.translatableWithFallback(key, fallback, args);
    }

    /** An enum name of a state machine, e.g. COUNTER_SIEGE, readable and translatable. */
    private static Component phase(String name) {
        if (name == null || name.isEmpty()) return Component.literal("-");
        String lower = name.toLowerCase(Locale.ROOT);
        String readable = Character.toUpperCase(lower.charAt(0)) + lower.substring(1).replace('_', ' ');
        return Component.translatableWithFallback("gui.recruits.commander.phase." + lower, readable);
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
