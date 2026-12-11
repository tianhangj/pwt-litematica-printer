package pwt.litematica.printer.server.executor;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.state.BlockState;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

/**
 * Server-verified instant block breaking executor.
 * Enforces {@code player.isCreative() || state.getDestroyProgress >= 1.0F} using the
 * requested {@code hotbarSlot} tool and restores the player's previous selected slot.
 */
public final class VerifiedInstantBreakExecutor {
    private VerifiedInstantBreakExecutor() {
    }

    public static BreakStatus execute(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedInstantBreakC2S req
    ) {
        ServerSecurityGuard.PreCheckResult playerCheck = securityGuard.checkPlayerAndBudget(player, 1, false);
        if (playerCheck != ServerSecurityGuard.PreCheckResult.OK) {
            return toBreakStatus(playerCheck);
        }

        ServerLevel level = player.level();
        BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
        ServerSecurityGuard.PreCheckResult posCheck = securityGuard.checkWorldPos(server, player, level, pos);
        if (posCheck != ServerSecurityGuard.PreCheckResult.OK) {
            return toBreakStatus(posCheck);
        }

        if (!ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
            return BreakStatus.INVALID_STATE;
        }

        ServerWireConverter.BlockStateResolution expectedRes = ServerWireConverter.resolveBlockState(req.expectedState());
        if (expectedRes instanceof ServerWireConverter.BlockStateResolution.UnknownBlock) {
            return BreakStatus.UNKNOWN_BLOCK;
        }
        if (expectedRes instanceof ServerWireConverter.BlockStateResolution.InvalidState) {
            return BreakStatus.INVALID_STATE;
        }
        BlockState expectedState = ((ServerWireConverter.BlockStateResolution.Resolved) expectedRes).state();

        BlockState currentState = level.getBlockState(pos);
        if (currentState.isAir() || !currentState.is(expectedState.getBlock())) {
            return BreakStatus.STATE_MISMATCH;
        }

        Inventory inv = player.getInventory();
        int previousSelected = inv.getSelectedSlot();
        try {
            inv.setSelectedSlot(req.hotbarSlot());

            boolean instantBreakable = player.isCreative()
                    || (currentState.getBlock().defaultDestroyTime() >= 0.0F
                    && currentState.getDestroyProgress(player, level, pos) >= 1.0F);
            if (!instantBreakable) {
                return BreakStatus.NOT_INSTANT_BREAKABLE;
            }

            boolean broken = player.gameMode.destroyBlock(pos);
            inv.setChanged();
            player.inventoryMenu.broadcastChanges();
            return broken ? BreakStatus.SUCCESS : BreakStatus.NOT_INSTANT_BREAKABLE;
        } finally {
            if (inv.getSelectedSlot() != previousSelected) {
                inv.setSelectedSlot(previousSelected);
            }
        }
    }

    public static BreakStatus toBreakStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> BreakStatus.SUCCESS;
            case NO_PERMISSION -> BreakStatus.NO_PERMISSION;
            case PLAYER_INVALID -> BreakStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> BreakStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> BreakStatus.RATE_LIMITED;
            case OUT_OF_RANGE -> BreakStatus.OUT_OF_RANGE;
            case OUT_OF_BOUNDS -> BreakStatus.OUT_OF_BOUNDS;
            case PROTECTED -> BreakStatus.PROTECTED;
        };
    }
}
