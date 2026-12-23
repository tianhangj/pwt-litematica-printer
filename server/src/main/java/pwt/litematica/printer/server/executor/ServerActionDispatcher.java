package pwt.litematica.printer.server.executor;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.CreativePickItemC2S;
import pwt.litematica.printer.common.protocol.CreativePickItemS2C;
import pwt.litematica.printer.common.protocol.CreativePickItemStatus;
import pwt.litematica.printer.common.protocol.GivePlayerHeadC2S;
import pwt.litematica.printer.common.protocol.GivePlayerHeadS2C;
import pwt.litematica.printer.common.protocol.InteractStatus;
import pwt.litematica.printer.common.protocol.MergeItemC2S;
import pwt.litematica.printer.common.protocol.MergeItemS2C;
import pwt.litematica.printer.common.protocol.MergeStatus;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.PlayerHeadStatus;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapAndPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapItemC2S;
import pwt.litematica.printer.common.protocol.SwapItemS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedInteractC2S;
import pwt.litematica.printer.common.protocol.VerifiedInteractS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

/**
 * Unified server-thread dispatcher for all synchronous printer actions.
 * Shared by standalone packet receivers in {@code ServerNetworkHandler} and
 * {@link AtomicActionSequenceExecutor} so validation, execution, and snapshot assembly
 * stay identical across both entry points.
 */
public final class ServerActionDispatcher {
    private ServerActionDispatcher() {
    }

    public static boolean executeInventorySync(ServerPlayer player, ServerSecurityGuard securityGuard) {
        boolean ok = securityGuard.checkPlayerAndBudget(player, 1, false) == ServerSecurityGuard.PreCheckResult.OK;
        if (ok) {
            player.inventoryMenu.broadcastFullState();
        }
        return ok;
    }

    public static VerifiedPlaceS2C executePlace(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedPlaceC2S req
    ) {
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
        return new VerifiedPlaceS2C(req.requestId(), status, hotbar);
    }

    public static VerifiedMultiPlaceS2C executeMultiPlace(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedMultiPlaceC2S req
    ) {
        VerifiedPlaceExecutor.MultiPlaceResult result = VerifiedPlaceExecutor.executeBatch(
                server,
                player,
                securityGuard,
                req.hotbarSlot(),
                req.itemId(),
                req.entries(),
                false
        );
        WireItemStack hotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
        return new VerifiedMultiPlaceS2C(req.requestId(), result.successMask(), result.failReasons(), hotbar);
    }

    public static SwapItemS2C executeSwap(
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            SwapItemC2S req
    ) {
        ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAndBudget(player, 1, true);
        SwapStatus status = check == ServerSecurityGuard.PreCheckResult.OK
                ? SlotSwapExecutor.executeSwap(player, req.slotA(), req.slotB())
                : toSwapStatus(check);
        WireItemStack afterA = ServerWireConverter.readSlotSnapshot(player, req.slotA());
        WireItemStack afterB = ServerWireConverter.readSlotSnapshot(player, req.slotB());
        return new SwapItemS2C(req.requestId(), status, afterA, afterB);
    }

    public static SwapAndPlaceS2C executeSwapAndPlace(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            SwapAndPlaceC2S req
    ) {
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
            swapStatus = SlotSwapExecutor.executeSwap(player, req.sourceSlot(), dest, false);
            if (swapStatus == SwapStatus.SUCCESS) {
                boolean placeBroadcasted = false;
                try {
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
                    placeBroadcasted = (placeStatus == PlaceStatus.SUCCESS);
                } finally {
                    if (!placeBroadcasted) {
                        player.getInventory().setChanged();
                        player.inventoryMenu.broadcastChanges();
                    }
                }
            } else {
                placeStatus = PlaceStatus.ITEM_MISMATCH;
            }
        }
        WireItemStack afterSource = ServerWireConverter.readSlotSnapshot(player, req.sourceSlot());
        WireHand hand = useOffhand ? WireHand.OFF_HAND : WireHand.MAIN_HAND;
        WireItemStack afterHotbar = ServerWireConverter.readPlayerHandSnapshot(player, hand, req.hotbarSlot());
        return new SwapAndPlaceS2C(req.requestId(), swapStatus, placeStatus, afterSource, afterHotbar);
    }

    public static SwapAndMultiPlaceS2C executeSwapAndMultiPlace(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            SwapAndMultiPlaceC2S req
    ) {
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
            swapStatus = SlotSwapExecutor.executeSwap(
                    player, req.sourceSlot(), SlotRef.playerSlot(req.hotbarSlot()), false
            );
            if (swapStatus == SwapStatus.SUCCESS) {
                boolean placeBroadcasted = false;
                try {
                    VerifiedPlaceExecutor.MultiPlaceResult result = VerifiedPlaceExecutor.executeBatch(
                            server,
                            player,
                            securityGuard,
                            req.hotbarSlot(),
                            req.itemId(),
                            req.entries(),
                            true
                    );
                    successMask = result.successMask();
                    placeBroadcasted = (successMask != 0L);
                } finally {
                    if (!placeBroadcasted) {
                        player.getInventory().setChanged();
                        player.inventoryMenu.broadcastChanges();
                    }
                }
            }
        }
        WireItemStack afterSource = ServerWireConverter.readSlotSnapshot(player, req.sourceSlot());
        WireItemStack afterHotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
        return new SwapAndMultiPlaceS2C(req.requestId(), swapStatus, successMask, afterSource, afterHotbar);
    }

    public static VerifiedInteractS2C executeInteract(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedInteractC2S req
    ) {
        VerifiedInteractExecutor.InteractResult result = VerifiedInteractExecutor.executeWithResult(
                server, player, securityGuard, req
        );
        WireBlockState actualAfter = result.actualAfter() != null
                ? ServerWireConverter.toWireBlockState(result.actualAfter())
                : null;
        WireItemStack afterHand = ServerWireConverter.readPlayerHandSnapshot(player, req.hand(), req.hotbarSlot());
        return new VerifiedInteractS2C(req.requestId(), result.status(), actualAfter, afterHand);
    }

    public static VerifiedInstantBreakS2C executeInstantBreak(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedInstantBreakC2S req
    ) {
        VerifiedInstantBreakExecutor.BreakResult result = VerifiedInstantBreakExecutor.executeWithResult(
                server, player, securityGuard, req
        );
        WireBlockState actualAfter = result.actualAfter() != null
                ? ServerWireConverter.toWireBlockState(result.actualAfter())
                : null;
        WireItemStack afterHotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
        return new VerifiedInstantBreakS2C(req.requestId(), result.status(), actualAfter, afterHotbar);
    }

    public static VerifiedMultiInstantBreakS2C executeMultiInstantBreak(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedMultiInstantBreakC2S req
    ) {
        VerifiedInstantBreakExecutor.MultiBreakResult result = VerifiedInstantBreakExecutor.executeBatch(
                server, player, securityGuard, req
        );
        WireItemStack afterHotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
        return new VerifiedMultiInstantBreakS2C(req.requestId(), result.successMask(), result.failReasons(), afterHotbar);
    }

    public static CreativePickItemS2C executeCreativePick(
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            CreativePickItemC2S req
    ) {
        CreativePickItemStatus status = CreativePickItemExecutor.execute(player, securityGuard, req);
        WireItemStack hotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
        return new CreativePickItemS2C(req.requestId(), status, hotbar);
    }

    public static MergeItemS2C executeMerge(
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            MergeItemC2S req
    ) {
        ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAndBudget(player, 1, true);
        MergeStatus status = check == ServerSecurityGuard.PreCheckResult.OK
                ? SlotMergeExecutor.executeMerge(player, req.slotA(), req.slotB())
                : toMergeStatus(check);
        WireItemStack afterA = ServerWireConverter.readSlotSnapshot(player, req.slotA());
        WireItemStack afterB = ServerWireConverter.readSlotSnapshot(player, req.slotB());
        return new MergeItemS2C(req.requestId(), status, afterA, afterB);
    }

    public static GivePlayerHeadS2C executeGivePlayerHead(
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            GivePlayerHeadC2S req
    ) {
        PlayerHeadStatus status = GivePlayerHeadExecutor.execute(
                player, securityGuard, req.mode(), req.value(), 1
        );
        return new GivePlayerHeadS2C(req.requestId(), status);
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
