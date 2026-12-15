package pwt.litematica.printer.server.executor;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.AtomicActionOp;
import pwt.litematica.printer.common.protocol.AtomicActionResult;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceC2S;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.CreativePickItemS2C;
import pwt.litematica.printer.common.protocol.CreativePickItemStatus;
import pwt.litematica.printer.common.protocol.GivePlayerHeadS2C;
import pwt.litematica.printer.common.protocol.InteractStatus;
import pwt.litematica.printer.common.protocol.MergeItemS2C;
import pwt.litematica.printer.common.protocol.MergeStatus;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.PlayerHeadStatus;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapItemS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedInteractS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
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
            case AtomicActionOp.Place placeOp -> {
                var req = placeOp.request();
                PlaceStatus status = VerifiedPlaceExecutor.executeSingle(
                        server,
                        player,
                        securityGuard,
                        req.hotbarSlot(),
                        req.itemId(),
                        req.blockId(),
                        req.targetState(),
                        req.pos(),
                        req.flags(),
                        false
                );
                WireHand hand = (req.flags() & PrinterConstants.PLACE_FLAG_USE_OFFHAND) != 0
                        ? WireHand.OFF_HAND
                        : WireHand.MAIN_HAND;
                WireItemStack hotbar = ServerWireConverter.readPlayerHandSnapshot(player, hand, req.hotbarSlot());
                yield new AtomicActionResult.Place(new VerifiedPlaceS2C(req.requestId(), status, hotbar));
            }
            case AtomicActionOp.MultiPlace multiPlaceOp -> {
                var req = multiPlaceOp.request();
                VerifiedPlaceExecutor.MultiPlaceResult res = VerifiedPlaceExecutor.executeBatch(
                        server,
                        player,
                        securityGuard,
                        req.hotbarSlot(),
                        req.itemId(),
                        req.entries(),
                        false
                );
                WireItemStack hotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                yield new AtomicActionResult.MultiPlace(
                        new VerifiedMultiPlaceS2C(req.requestId(), res.successMask(), res.failReasons(), hotbar)
                );
            }
            case AtomicActionOp.Swap swapOp -> {
                var req = swapOp.request();
                ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAndBudget(player, 1, true);
                SwapStatus status = check == ServerSecurityGuard.PreCheckResult.OK
                        ? SlotSwapExecutor.executeSwap(player, req.slotA(), req.slotB())
                        : toSwapStatus(check);
                WireItemStack afterA = ServerWireConverter.readSlotSnapshot(player, req.slotA());
                WireItemStack afterB = ServerWireConverter.readSlotSnapshot(player, req.slotB());
                yield new AtomicActionResult.Swap(new SwapItemS2C(req.requestId(), status, afterA, afterB));
            }
            case AtomicActionOp.SwapAndPlace swapPlaceOp -> {
                var req = swapPlaceOp.request();
                boolean useOffhand = (req.flags() & PrinterConstants.PLACE_FLAG_USE_OFFHAND) != 0;
                ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAndBudget(player, 1, true);
                SwapStatus swapStatus;
                PlaceStatus placeStatus;
                if (check != ServerSecurityGuard.PreCheckResult.OK) {
                    swapStatus = toSwapStatus(check);
                    placeStatus = VerifiedPlaceExecutor.toPlaceStatus(check);
                } else if (!useOffhand && !ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
                    swapStatus = SwapStatus.INVALID_SLOT;
                    placeStatus = PlaceStatus.ITEM_MISMATCH;
                } else {
                    SlotRef dest = SlotRef.playerSlot(useOffhand ? PrinterConstants.OFFHAND_SLOT : req.hotbarSlot());
                    swapStatus = SlotSwapExecutor.executeSwap(player, req.sourceSlot(), dest);
                    if (swapStatus == SwapStatus.SUCCESS) {
                        placeStatus = VerifiedPlaceExecutor.executeSingle(
                                server,
                                player,
                                securityGuard,
                                req.hotbarSlot(),
                                req.itemId(),
                                req.targetState().blockId(),
                                req.targetState(),
                                req.pos(),
                                req.flags(),
                                true
                        );
                    } else {
                        placeStatus = PlaceStatus.ITEM_MISMATCH;
                    }
                }
                WireItemStack afterSource = ServerWireConverter.readSlotSnapshot(player, req.sourceSlot());
                WireHand hand = useOffhand ? WireHand.OFF_HAND : WireHand.MAIN_HAND;
                WireItemStack afterHotbar = ServerWireConverter.readPlayerHandSnapshot(player, hand, req.hotbarSlot());
                yield new AtomicActionResult.SwapAndPlace(
                        new SwapAndPlaceS2C(req.requestId(), swapStatus, placeStatus, afterSource, afterHotbar)
                );
            }
            case AtomicActionOp.SwapAndMultiPlace swapMultiOp -> {
                var req = swapMultiOp.request();
                ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAndBudget(
                        player, req.entries().size(), true
                );
                SwapStatus swapStatus;
                long successMask = 0L;
                if (check != ServerSecurityGuard.PreCheckResult.OK) {
                    swapStatus = toSwapStatus(check);
                } else if (!ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
                    swapStatus = SwapStatus.INVALID_SLOT;
                } else {
                    swapStatus = SlotSwapExecutor.executeSwap(player, req.sourceSlot(), SlotRef.playerSlot(req.hotbarSlot()));
                    if (swapStatus == SwapStatus.SUCCESS) {
                        VerifiedPlaceExecutor.MultiPlaceResult res = VerifiedPlaceExecutor.executeBatch(
                                server,
                                player,
                                securityGuard,
                                req.hotbarSlot(),
                                req.itemId(),
                                req.entries(),
                                true
                        );
                        successMask = res.successMask();
                    }
                }
                WireItemStack afterSource = ServerWireConverter.readSlotSnapshot(player, req.sourceSlot());
                WireItemStack afterHotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                yield new AtomicActionResult.SwapAndMultiPlace(
                        new SwapAndMultiPlaceS2C(req.requestId(), swapStatus, successMask, afterSource, afterHotbar)
                );
            }
            case AtomicActionOp.Interact interactOp -> {
                var req = interactOp.request();
                InteractStatus status = VerifiedInteractExecutor.execute(server, player, securityGuard, req);
                ServerLevel level = player.level();
                BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
                WireBlockState actualAfter = level.isInWorldBounds(pos)
                        ? ServerWireConverter.toWireBlockState(level.getBlockState(pos))
                        : WireBlockState.of("minecraft:air");
                WireItemStack afterHand = ServerWireConverter.readPlayerHandSnapshot(player, req.hand(), req.hotbarSlot());
                yield new AtomicActionResult.Interact(
                        new VerifiedInteractS2C(req.requestId(), status, actualAfter, afterHand)
                );
            }
            case AtomicActionOp.InstantBreak breakOp -> {
                var req = breakOp.request();
                BreakStatus status = VerifiedInstantBreakExecutor.execute(server, player, securityGuard, req);
                ServerLevel level = player.level();
                BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
                BlockState current = level.isInWorldBounds(pos) ? level.getBlockState(pos) : null;
                WireBlockState actualAfter = current != null
                        ? ServerWireConverter.toWireBlockState(current)
                        : WireBlockState.of("minecraft:air");
                WireItemStack afterHotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                yield new AtomicActionResult.InstantBreak(
                        new VerifiedInstantBreakS2C(req.requestId(), status, actualAfter, afterHotbar)
                );
            }
            case AtomicActionOp.CreativePick pickOp -> {
                var req = pickOp.request();
                CreativePickItemStatus status = CreativePickItemExecutor.execute(player, securityGuard, req);
                WireItemStack hotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                yield new AtomicActionResult.CreativePick(new CreativePickItemS2C(req.requestId(), status, hotbar));
            }
            case AtomicActionOp.Merge mergeOp -> {
                var req = mergeOp.request();
                ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAndBudget(player, 1, true);
                MergeStatus status = check == ServerSecurityGuard.PreCheckResult.OK
                        ? SlotMergeExecutor.executeMerge(player, req.slotA(), req.slotB())
                        : toMergeStatus(check);
                WireItemStack afterA = ServerWireConverter.readSlotSnapshot(player, req.slotA());
                WireItemStack afterB = ServerWireConverter.readSlotSnapshot(player, req.slotB());
                yield new AtomicActionResult.Merge(new MergeItemS2C(req.requestId(), status, afterA, afterB));
            }
            case AtomicActionOp.GivePlayerHead headOp -> {
                var req = headOp.request();
                PlayerHeadStatus status = GivePlayerHeadExecutor.execute(
                        player, securityGuard, req.mode(), req.value(), 1
                );
                yield new AtomicActionResult.GivePlayerHead(new GivePlayerHeadS2C(req.requestId(), status));
            }
            case AtomicActionOp.RequestInventorySync ignored -> {
                boolean ok = securityGuard.checkPlayerAndBudget(player, 1, false) == ServerSecurityGuard.PreCheckResult.OK;
                if (ok) {
                    player.inventoryMenu.broadcastFullState();
                }
                yield new AtomicActionResult.InventorySync(ok);
            }
        };
    }

    private static SwapStatus toSwapStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> SwapStatus.SUCCESS;
            case NO_PERMISSION -> SwapStatus.NO_PERMISSION;
            case PLAYER_INVALID -> SwapStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> SwapStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> SwapStatus.RATE_LIMITED;
            case OUT_OF_RANGE, OUT_OF_BOUNDS, PROTECTED -> SwapStatus.INVALID_SLOT;
        };
    }

    private static MergeStatus toMergeStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> MergeStatus.SUCCESS;
            case NO_PERMISSION -> MergeStatus.NO_PERMISSION;
            case PLAYER_INVALID -> MergeStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> MergeStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> MergeStatus.RATE_LIMITED;
            case OUT_OF_RANGE, OUT_OF_BOUNDS, PROTECTED -> MergeStatus.INVALID_SLOT;
        };
    }
}
