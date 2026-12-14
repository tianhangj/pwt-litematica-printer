package pwt.litematica.printer.client.mode.fill;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ModeHandler;
import pwt.litematica.printer.client.mode.print.PlacementBatchPlanner;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Selection fill mode ({@code Fill}): fills replaceable coordinates in selection boxes
 * using either the held block item or a configured block list, with optional gravity support checks.
 */
public final class FillModeHandler implements ModeHandler {
    private record FillChoice(String itemId, String blockId, Block block) {
    }

    private final TimeBudgetedAreaScanner scanner = new TimeBudgetedAreaScanner();
    private final PlacementBatchPlanner batchPlanner = new PlacementBatchPlanner();

    @Override
    public PrinterMode mode() {
        return PrinterMode.FILL;
    }

    @Override
    public void onActivate(Minecraft mc) {
        scanner.reset();
        batchPlanner.clear();
    }

    @Override
    public void onDeactivate(Minecraft mc) {
        scanner.reset();
        batchPlanner.clear();
    }

    @Override
    public void onTick(Minecraft mc) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) {
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.canScheduleNewRequests()) {
            return;
        }

        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        PrinterSettings settings = PrinterSettings.get();
        ScanBox reachBox = TimeBudgetedAreaScanner.buildReachBox(player, settings.reachDistance());
        if (reachBox == null) {
            return;
        }
        List<ScanBox> activeBoxes = TimeBudgetedAreaScanner.intersectWithReachAndLayer(
                platform.getSelectionBoxes(),
                reachBox,
                settings.respectRenderLayer(),
                platform
        );
        if (activeBoxes.isEmpty()) {
            return;
        }

        FillChoice choice = resolveFillChoice(player, engine, settings);
        if (choice == null) {
            recordMissingFillBlocksIfNeeded(level, player, activeBoxes, settings, platform, engine);
            return;
        }

        boolean requireEmptyShulker = settings.emptyShulkerBoxOnly() && choice.block() instanceof ShulkerBoxBlock;
        boolean checkGravity = settings.fillGravitySupportCheck() && choice.block() instanceof FallingBlock;
        boolean replaceFluids = settings.fillReplaceFluids();
        var wireState = ClientWireConverter.toWireBlockState(choice.block().defaultBlockState());
        int maxCandidates = Math.max(64, settings.multiPlaceBatchSize() * 4);

        batchPlanner.clear();
        Set<BlockPos> queuedThisTick = checkGravity ? new HashSet<>() : Set.of();

        scanner.scan(activeBoxes, settings.scanTimeBudgetMs(), TimeBudgetedAreaScanner.ScanOrder.BOTTOM_UP, pos -> {
            if (!engine.canScheduleNewRequests() || batchPlanner.size() >= maxCandidates) {
                return false;
            }
            if (settings.respectRenderLayer() && !platform.isPositionWithinRenderLayer(pos)) {
                return true;
            }
            BlockState state = level.getBlockState(pos);
            if (!state.isAir()) {
                if (!state.canBeReplaced()) {
                    return true;
                }
                if (!replaceFluids && !state.getFluidState().isEmpty()) {
                    return true;
                }
            }
            if (checkGravity) {
                BlockPos below = pos.below();
                if (!queuedThisTick.contains(below) && FallingBlock.isFree(level.getBlockState(below))) {
                    return true;
                }
            }
            WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(pos);
            if (engine.isPosPendingOrCooldown(wirePos)) {
                return true;
            }
            BlockPos immutable = pos.immutable();
            batchPlanner.add(new PlacementBatchPlanner.Candidate(
                    immutable,
                    choice.itemId(),
                    choice.blockId(),
                    wireState,
                    1,
                    requireEmptyShulker
            ));
            if (checkGravity) {
                queuedThisTick.add(immutable);
            }
            return true;
        });

        batchPlanner.flush(mc);
    }

    private static @Nullable FillChoice resolveFillChoice(
            LocalPlayer player,
            ClientPrinterStateEngine engine,
            PrinterSettings settings
    ) {
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        var compat = PrinterServerGuard.get().compatFilter();

        if (settings.fillSourceMode() == PrinterSettings.FillSourceMode.BLOCK_LIST) {
            for (String blockId : settings.fillBlockIds()) {
                Optional<Item> itemOpt = ClientWireConverter.resolveItem(blockId);
                if (itemOpt.isEmpty() || !(itemOpt.get() instanceof BlockItem blockItem)) {
                    continue;
                }
                Block block = blockItem.getBlock();
                if (!compat.isBlockSupported(block) || !compat.isItemSupported(blockItem)) {
                    continue;
                }
                boolean emptyShulkerOnly = settings.emptyShulkerBoxOnly() && block instanceof ShulkerBoxBlock;
                if (player.hasInfiniteMaterials() || hasMatchingItem(optimistic, blockId, emptyShulkerOnly)) {
                    return new FillChoice(blockId, ClientWireConverter.getBlockId(block), block);
                }
            }
            return null;
        }

        // HELD_ITEM mode: check printer hotbar slot first, then player's current selected main-hand item.
        WireItemStack hotbarWire = optimistic.getPlayerStack(engine.printerHotbarSlot());
        FillChoice fromHotbar = toFillChoiceIfValid(hotbarWire, settings, compat);
        if (fromHotbar != null) {
            return fromHotbar;
        }
        ItemStack mainHand = player.getMainHandItem();
        if (!mainHand.isEmpty()) {
            WireItemStack mainWire = ClientWireConverter.toWireItemStack(mainHand, true);
            return toFillChoiceIfValid(mainWire, settings, compat);
        }
        return null;
    }

    private static @Nullable FillChoice toFillChoiceIfValid(
            WireItemStack wire,
            PrinterSettings settings,
            pwt.litematica.printer.client.network.ServerCompatFilter compat
    ) {
        if (wire.empty()) {
            return null;
        }
        Optional<Item> itemOpt = ClientWireConverter.resolveItem(wire.itemId());
        if (itemOpt.isEmpty() || !(itemOpt.get() instanceof BlockItem blockItem)) {
            return null;
        }
        Block block = blockItem.getBlock();
        if (!compat.isBlockSupported(block) || !compat.isItemSupported(blockItem)) {
            return null;
        }
        if (settings.emptyShulkerBoxOnly() && block instanceof ShulkerBoxBlock && !wire.isContainerEmpty()) {
            return null;
        }
        return new FillChoice(wire.itemId(), ClientWireConverter.getBlockId(block), block);
    }

    private static void recordMissingFillBlocksIfNeeded(
            ClientLevel level,
            LocalPlayer player,
            List<ScanBox> activeBoxes,
            PrinterSettings settings,
            ClientPlatformAdapter platform,
            ClientPrinterStateEngine engine
    ) {
        if (!settings.missingBlockRecordEnabled()
                || settings.fillSourceMode() != PrinterSettings.FillSourceMode.BLOCK_LIST
                || settings.fillBlockIds().isEmpty()) {
            return;
        }
        if (!hasFillablePosInReach(level, player, activeBoxes, settings, platform)) {
            return;
        }
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        var compat = PrinterServerGuard.get().compatFilter();
        for (String blockId : settings.fillBlockIds()) {
            Optional<Item> itemOpt = ClientWireConverter.resolveItem(blockId);
            if (itemOpt.isEmpty() || !(itemOpt.get() instanceof BlockItem blockItem)) {
                continue;
            }
            Block block = blockItem.getBlock();
            if (!compat.isBlockSupported(block) || !compat.isItemSupported(blockItem)) {
                continue;
            }
            MissingItemTrackerCore.RequirementKind kind = (settings.emptyShulkerBoxOnly() && block instanceof ShulkerBoxBlock)
                    ? MissingItemTrackerCore.RequirementKind.EMPTY_SHULKER
                    : MissingItemTrackerCore.RequirementKind.ANY;
            MissingBlockTracker.get().recordMissingFromOptimistic(blockId, kind, optimistic);
        }
    }

    private static boolean hasFillablePosInReach(
            ClientLevel level,
            LocalPlayer player,
            List<ScanBox> activeBoxes,
            PrinterSettings settings,
            ClientPlatformAdapter platform
    ) {
        boolean replaceFluids = settings.fillReplaceFluids();
        boolean checkLayer = settings.respectRenderLayer();
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        for (ScanBox box : activeBoxes) {
            for (int y = box.minY(); y <= box.maxY(); y++) {
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        mutable.set(x, y, z);
                        if (checkLayer && !platform.isPositionWithinRenderLayer(mutable)) {
                            continue;
                        }
                        if (!MissingBlockTracker.get().isWithinReach(player, mutable)) {
                            continue;
                        }
                        BlockState state = level.getBlockState(mutable);
                        if (state.isAir() || (state.canBeReplaced() && (replaceFluids || state.getFluidState().isEmpty()))) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasMatchingItem(InventorySnapshot snapshot, String itemId, boolean requireEmptyShulker) {
        for (InventorySnapshot.SlotEntry entry : snapshot.allEntries()) {
            WireItemStack stack = entry.stack();
            if (!stack.empty() && itemId.equals(stack.itemId())) {
                if (!requireEmptyShulker || stack.isContainerEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }
}
