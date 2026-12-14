package pwt.litematica.printer.server.security;

import me.lucko.fabric.api.permissions.v0.Permissions;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.server.compat.QuickShulkerServerCompat;

/**
 * Common pre-checks executed on the server thread before any printer world/inventory action.
 */
public final class ServerSecurityGuard {
    public static final String PERMISSION_USE = "pwt_litematica_printer.use";
    public static final double INTERACTION_RANGE_BUFFER = 1.0;

    private final ActionRateLimiter rateLimiter;
    private volatile int maxActionsPerTick = PrinterConstants.DEFAULT_MAX_ACTIONS_PER_TICK;
    private volatile boolean requireOpWhenPermissionUnset = false;

    public enum PreCheckResult {
        OK,
        NO_PERMISSION,
        PLAYER_INVALID,
        CONTAINER_OPEN,
        RATE_LIMITED,
        OUT_OF_RANGE,
        OUT_OF_BOUNDS,
        PROTECTED
    }

    public ServerSecurityGuard(ActionRateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    public int maxActionsPerTick() {
        return maxActionsPerTick;
    }

    public void setMaxActionsPerTick(int maxActionsPerTick) {
        this.maxActionsPerTick = Math.max(1, maxActionsPerTick);
    }

    public void setRequireOpWhenPermissionUnset(boolean requireOpWhenPermissionUnset) {
        this.requireOpWhenPermissionUnset = requireOpWhenPermissionUnset;
    }

    public boolean hasUsePermission(ServerPlayer player) {
        TriState state = Permissions.getPermissionValue(player, PERMISSION_USE);
        if (state == TriState.TRUE) {
            return true;
        }
        if (state == TriState.FALSE) {
            return false;
        }
        if (!requireOpWhenPermissionUnset) {
            return true;
        }
        return Permissions.check(player, PERMISSION_USE, PermissionLevel.GAMEMASTERS);
    }

    public PreCheckResult checkPlayerAndBudget(ServerPlayer player, int actionCost, boolean allowShulkerContainer) {
        if (!hasUsePermission(player)) {
            return PreCheckResult.NO_PERMISSION;
        }
        if (!player.isAlive() || player.isSpectator() || player.isRemoved()) {
            return PreCheckResult.PLAYER_INVALID;
        }
        if (player.containerMenu != player.inventoryMenu) {
            if (!(allowShulkerContainer && QuickShulkerServerCompat.isOpenQuickShulkerMenu(player))) {
                return PreCheckResult.CONTAINER_OPEN;
            }
        }
        if (!rateLimiter.tryConsume(player.getUUID(), actionCost, maxActionsPerTick)) {
            return PreCheckResult.RATE_LIMITED;
        }
        return PreCheckResult.OK;
    }

    /**
     * Checks only player validity (alive, non-spectator, not removed) and rate limiting,
     * allowing all players regardless of permission nodes or open containers.
     */
    public PreCheckResult checkPlayerAliveAndBudget(ServerPlayer player, int actionCost) {
        if (!player.isAlive() || player.isSpectator() || player.isRemoved()) {
            return PreCheckResult.PLAYER_INVALID;
        }
        if (!rateLimiter.tryConsume(player.getUUID(), actionCost, maxActionsPerTick)) {
            return PreCheckResult.RATE_LIMITED;
        }
        return PreCheckResult.OK;
    }

    public PreCheckResult checkWorldPos(MinecraftServer server, ServerPlayer player, ServerLevel level, BlockPos pos) {
        if (!player.isWithinBlockInteractionRange(pos, INTERACTION_RANGE_BUFFER)) {
            return PreCheckResult.OUT_OF_RANGE;
        }
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
            return PreCheckResult.OUT_OF_BOUNDS;
        }
        if (server.isUnderSpawnProtection(level, pos, player) || !level.mayInteract(player, pos)) {
            return PreCheckResult.PROTECTED;
        }
        return PreCheckResult.OK;
    }
}
