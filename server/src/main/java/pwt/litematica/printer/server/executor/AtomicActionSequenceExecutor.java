package pwt.litematica.printer.server.executor;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import pwt.litematica.printer.common.protocol.AtomicActionOp;
import pwt.litematica.printer.common.protocol.AtomicActionResult;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceC2S;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.ArrayList;
import java.util.List;

/**
 * Stateless same-tick sequential executor for {@link AtomicActionSequenceC2S}.
 * Executes 1..4 synchronous mod actions consecutively within a single server tick while
 * preserving full per-action permission, survival, range, and rate-limit verification.
 */
public final class AtomicActionSequenceExecutor {
    private AtomicActionSequenceExecutor() {
    }

    public static AtomicActionSequenceS2C execute(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            AtomicActionSequenceC2S sequence
    ) {
        List<AtomicActionOp> actions = sequence.actions();
        List<AtomicActionResult> results = new ArrayList<>(actions.size());
        for (AtomicActionOp op : actions) {
            AtomicActionResult result = executeOne(server, player, securityGuard, op);
            results.add(result);
            if (sequence.stopOnFailure() && !result.succeeded()) {
                break;
            }
        }
        return new AtomicActionSequenceS2C(sequence.requestId(), results);
    }

    private static AtomicActionResult executeOne(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            AtomicActionOp op
    ) {
        return switch (op) {
            case AtomicActionOp.Place placeOp -> new AtomicActionResult.Place(
                    ServerActionDispatcher.executePlace(server, player, securityGuard, placeOp.request())
            );
            case AtomicActionOp.MultiPlace multiPlaceOp -> new AtomicActionResult.MultiPlace(
                    ServerActionDispatcher.executeMultiPlace(server, player, securityGuard, multiPlaceOp.request())
            );
            case AtomicActionOp.Swap swapOp -> new AtomicActionResult.Swap(
                    ServerActionDispatcher.executeSwap(player, securityGuard, swapOp.request())
            );
            case AtomicActionOp.SwapAndPlace swapPlaceOp -> new AtomicActionResult.SwapAndPlace(
                    ServerActionDispatcher.executeSwapAndPlace(server, player, securityGuard, swapPlaceOp.request())
            );
            case AtomicActionOp.SwapAndMultiPlace swapMultiOp -> new AtomicActionResult.SwapAndMultiPlace(
                    ServerActionDispatcher.executeSwapAndMultiPlace(server, player, securityGuard, swapMultiOp.request())
            );
            case AtomicActionOp.Interact interactOp -> new AtomicActionResult.Interact(
                    ServerActionDispatcher.executeInteract(server, player, securityGuard, interactOp.request())
            );
            case AtomicActionOp.InstantBreak breakOp -> new AtomicActionResult.InstantBreak(
                    ServerActionDispatcher.executeInstantBreak(server, player, securityGuard, breakOp.request())
            );
            case AtomicActionOp.CreativePick pickOp -> new AtomicActionResult.CreativePick(
                    ServerActionDispatcher.executeCreativePick(player, securityGuard, pickOp.request())
            );
            case AtomicActionOp.Merge mergeOp -> new AtomicActionResult.Merge(
                    ServerActionDispatcher.executeMerge(player, securityGuard, mergeOp.request())
            );
            case AtomicActionOp.GivePlayerHead headOp -> new AtomicActionResult.GivePlayerHead(
                    ServerActionDispatcher.executeGivePlayerHead(player, securityGuard, headOp.request())
            );
            case AtomicActionOp.RequestInventorySync ignored -> new AtomicActionResult.InventorySync(
                    ServerActionDispatcher.executeInventorySync(player, securityGuard)
            );
        };
    }
}
