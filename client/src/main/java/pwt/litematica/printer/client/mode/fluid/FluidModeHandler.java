package pwt.litematica.printer.client.mode.fluid;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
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

import java.util.List;
import java.util.Optional;

/**
 * Fluid-clearing mode ({@code Fluid}): scans selection boxes for fluid sources
 * (and optionally flowing fluids) and fills them in batches via {@code VerifiedMultiPlace}.
 */
public final class FluidModeHandler implements ModeHandler {
    private record ReplacementChoice(String itemId, String blockId, Block block) {
    }

    private final TimeBudgetedAreaScanner scanner = new TimeBudgetedAreaScanner();
    private final PlacementBatchPlanner batchPlanner = new PlacementBatchPlanner();

    @Override
    public PrinterMode mode() {
        return PrinterMode.FLUID;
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

        ReplacementChoice choice = pickReplacementBlock(player, engine);
        if (choice == null) {
            recordMissingFluidReplacementIfNeeded(level, player, activeBoxes, settings, platform, engine);
            return;
        }

        boolean requireEmptyShulker = settings.emptyShulkerBoxOnly() && choice.block() instanceof ShulkerBoxBlock;
        boolean includeFlowing = settings.fluidIncludeFlowing();
        var wireState = ClientWireConverter.toWireBlockState(choice.block().defaultBlockState());
        int maxCandidates = Math.max(64, settings.multiPlaceBatchSize() * 4);

        batchPlanner.clear();
        scanner.scan(activeBoxes, settings.scanTimeBudgetMs(), TimeBudgetedAreaScanner.ScanOrder.BOTTOM_UP, pos -> {
            if (!engine.canScheduleNewRequests() || batchPlanner.size() >= maxCandidates) {
                return false;
            }
            if (settings.respectRenderLayer() && !platform.isPositionWithinRenderLayer(pos)) {
                return true;
            }
            BlockState state = level.getBlockState(pos);
            FluidState fluid = state.getFluidState();
            if (fluid.isEmpty()) {
                return true;
            }
            if (!includeFlowing && !fluid.isSource()) {
                return true;
            }
            if (!state.canBeReplaced()) {
                return true;
            }
            WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(pos);
            if (engine.isPosPendingOrCooldown(wirePos)) {
                return true;
            }
            batchPlanner.add(new PlacementBatchPlanner.Candidate(
                    pos.immutable(),
                    choice.itemId(),
                    choice.blockId(),
                    wireState,
                    1,
                    requireEmptyShulker
            ));
            return true;
        });

        batchPlanner.flush(mc);
    }

    private static @Nullable ReplacementChoice pickReplacementBlock(LocalPlayer player, ClientPrinterStateEngine engine) {
        PrinterSettings settings = PrinterSettings.get();
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        var compat = PrinterServerGuard.get().compatFilter();

        for (String blockId : settings.fluidReplacementBlockIds()) {
            Optional<Item> itemOpt = ClientWireConverter.resolveItem(blockId);
            if (itemOpt.isEmpty() || !(itemOpt.get() instanceof BlockItem blockItem)) {
                continue;
            }
            Block block = blockItem.getBlock();
            if (!compat.isBlockSupported(block) || !compat.isItemSupported(blockItem)) {
                continue;
            }
            if (settings.emptyShulkerBoxOnly() && block instanceof ShulkerBoxBlock) {
                if (player.hasInfiniteMaterials() || hasMatchingItem(optimistic, blockId, true)) {
                    return new ReplacementChoice(blockId, ClientWireConverter.getBlockId(block), block);
                }
            } else if (player.hasInfiniteMaterials() || hasMatchingItem(optimistic, blockId, false)) {
                return new ReplacementChoice(blockId, ClientWireConverter.getBlockId(block), block);
            }
        }

        // Fallback to current printer hotbar block item if none of the configured list matched.
        WireItemStack hotbarWire = optimistic.getPlayerStack(engine.printerHotbarSlot());
        if (!hotbarWire.empty()) {
            Optional<Item> itemOpt = ClientWireConverter.resolveItem(hotbarWire.itemId());
            if (itemOpt.isPresent() && itemOpt.get() instanceof BlockItem blockItem) {
                Block block = blockItem.getBlock();
                if (blockItem != Items.AIR
                        && compat.isBlockSupported(block)
                        && compat.isItemSupported(blockItem)
                        && (!(block instanceof ShulkerBoxBlock) || !settings.emptyShulkerBoxOnly() || hotbarWire.isContainerEmpty())) {
                    return new ReplacementChoice(hotbarWire.itemId(), ClientWireConverter.getBlockId(block), block);
                }
            }
        }
        return null;
    }

    private static void recordMissingFluidReplacementIfNeeded(
            ClientLevel level,
            LocalPlayer player,
            List<ScanBox> activeBoxes,
            PrinterSettings settings,
            ClientPlatformAdapter platform,
            ClientPrinterStateEngine engine
    ) {
        if (!settings.missingBlockRecordEnabled() || settings.fluidReplacementBlockIds().isEmpty()) {
            return;
        }
        if (!hasTargetFluidInReach(level, player, activeBoxes, settings, platform)) {
            return;
        }
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        var compat = PrinterServerGuard.get().compatFilter();
        for (String blockId : settings.fluidReplacementBlockIds()) {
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
            return;
        }
    }

    private static boolean hasTargetFluidInReach(
            ClientLevel level,
            LocalPlayer player,
            List<ScanBox> activeBoxes,
            PrinterSettings settings,
            ClientPlatformAdapter platform
    ) {
        boolean includeFlowing = settings.fluidIncludeFlowing();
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
                        FluidState fluid = state.getFluidState();
                        if (!fluid.isEmpty() && (includeFlowing || fluid.isSource()) && state.canBeReplaced()) {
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
