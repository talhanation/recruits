package com.talhanation.recruits.api.governor;

import com.talhanation.recruits.Main;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Gates that are not doors or fence gates, e.g. the gates of Siege Weapons: when a siege begins the Governor closes the
 * gates at the wall of his claim (doors and fence gates himself) and asks every registered hook to close its own gates
 * around each gateway he found. Register once during mod setup.
 */
public final class GateHooks {

    @FunctionalInterface
    public interface IGateHook {
        /**
         * Close the gates of this addon in the claim around the gateway.
         * @param gateway a door, fence gate or gateway the Governor found at the wall
         * @param radius  blocks around it that belong to the gateway
         * @return how many gates were closed
         */
        int close(ServerLevel level, RecruitsClaim claim, BlockPos gateway, int radius);
    }

    private static final List<IGateHook> HOOKS = new CopyOnWriteArrayList<>();

    private GateHooks() {
    }

    public static void register(IGateHook hook) {
        if (hook != null) HOOKS.add(hook);
    }

    /** Asks every hook; one that throws is logged and skipped. @return how many gates were closed */
    public static int close(ServerLevel level, RecruitsClaim claim, BlockPos gateway, int radius) {
        int closed = 0;
        for (IGateHook hook : HOOKS) {
            try {
                closed += hook.close(level, claim, gateway, radius);
            } catch (Exception e) {
                Main.LOGGER.error("Gate hook failed", e);
            }
        }
        return closed;
    }
}
