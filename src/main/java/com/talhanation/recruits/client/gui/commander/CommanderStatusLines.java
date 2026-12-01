package com.talhanation.recruits.client.gui.commander;

import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the commander screen shows of his status, from what the server sends (see CommanderBrain#status): the
 * mission and its state, the battle, the army, and on a siege the chance, the way in and the time left.
 */
@OnlyIn(Dist.CLIENT)
public final class CommanderStatusLines {
    private CommanderStatusLines() {
    }

    public static List<Component> lines(CompoundTag status) {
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
        if (!status.getString("Phase").isEmpty()) {
            lines.add(label("gui.recruits.commander.status.state", "State: %s", phase(status.getString("Phase"))));
        }
        if ("patrol".equals(mission) && status.getInt("Waypoints") > 0) {
            lines.add(label("gui.recruits.commander.status.waypoint", "Waypoint %s of %s",
                    status.getInt("Waypoint") + 1, status.getInt("Waypoints")));
        }
        if (status.getBoolean("Fighting")) {
            lines.add(label("gui.recruits.commander.status.battle", "Battle: %s, ratio %s",
                    phase(status.getString("Battle")), format(status.getDouble("Ratio"))));
        }

        lines.add(label("gui.recruits.commander.status.army", "Army: %s of %s here", status.getInt("Present"), status.getInt("Size")));
        lines.add(label("gui.recruits.commander.status.morale", "Morale: average %s, %s%% below 20",
                status.getInt("Morale"), status.getInt("LowMorale")));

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
