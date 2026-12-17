package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.KelpPlantBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.SeagrassBlock;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.queue.PendingAction;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;

/**
 * Handles water/lava source placement via buckets and water source creation
 * via Ice placement + non-Silk-Touch {@code VerifiedInstantBreak}.
 */
public final class WaterAndIcePlanner {
    private WaterAndIcePlanner() {
    }

    public static boolean tryHandle(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState
    ) {
        PrinterSettings settings = PrinterSettings.get();
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(pos);

        if (engine.isPosPendingOrCooldown(wirePos) || !engine.canScheduleNewRequests()) {
            return false;
        }

        FluidState schemFluid = schemState.getFluidState();
        FluidState worldFluid = worldState.getFluidState();

        boolean wantsWaterSource = schemFluid.is(FluidTags.WATER) && schemFluid.isSource();
        boolean wantsLavaSource = schemFluid.is(FluidTags.LAVA) && schemFluid.isSource();

        // 1. Place water or waterlog matching container with Water Bucket.
        if (settings.placeWaterWithBucket() && wantsWaterSource && !platform.doesWaterEvaporate(level, pos)) {
            boolean alreadyWaterSource = worldFluid.is(FluidTags.WATER) && worldFluid.isSource();
            if (!alreadyWaterSource) {
                boolean canWaterlogSameBlock = worldState.is(schemState.getBlock())
                        && worldState.getBlock() instanceof SimpleWaterloggedBlock
                        && worldState.hasProperty(BlockStateProperties.WATERLOGGED)
                        && !worldState.getValue(BlockStateProperties.WATERLOGGED);
                boolean canFillFluidPos = (schemState.is(Blocks.WATER)
                        || schemState.is(Blocks.BUBBLE_COLUMN)
                        || schemState.getBlock() instanceof SeagrassBlock
                        || schemState.getBlock() instanceof TallSeagrassBlock
                        || schemState.getBlock() instanceof KelpBlock
                        || schemState.getBlock() instanceof KelpPlantBlock)
                        && (worldState.isAir() || worldState.canBeReplaced(Fluids.WATER))
                        && !(worldState.getBlock() instanceof LiquidBlockContainer);
                if (canWaterlogSameBlock || canFillFluidPos) {
                    boolean scheduled = engine.scheduleInteract(
                            mc,
                            WireHand.MAIN_HAND,
                            wirePos,
                            WireDirection.UP,
                            "minecraft:water_bucket",
                            ClientWireConverter.toWireBlockState(worldState),
                            (byte) 0,
                            PendingAction.ExpectedInteractEffect.TRANSFORM_TO_BUCKET,
                            ItemPredicates.ANY_NON_EMPTY
                    );
                    if (!scheduled) {
                        recordMissingIfOutOfItem(player, pos, engine, "minecraft:water_bucket");
                    }
                    return scheduled;
                }
            }
        }

        // 2. Place lava source with Lava Bucket.
        if (settings.placeLavaWithBucket() && wantsLavaSource && schemState.is(Blocks.LAVA)) {
            boolean alreadyLavaSource = worldFluid.is(FluidTags.LAVA) && worldFluid.isSource();
            if (!alreadyLavaSource && (worldState.isAir() || worldState.canBeReplaced(Fluids.LAVA))) {
                boolean scheduled = engine.scheduleInteract(
                        mc,
                        WireHand.MAIN_HAND,
                        wirePos,
                        WireDirection.UP,
                        "minecraft:lava_bucket",
                        ClientWireConverter.toWireBlockState(worldState),
                        (byte) 0,
                        PendingAction.ExpectedInteractEffect.TRANSFORM_TO_BUCKET,
                        ItemPredicates.ANY_NON_EMPTY
                );
                if (!scheduled) {
                    recordMissingIfOutOfItem(player, pos, engine, "minecraft:lava_bucket");
                }
                return scheduled;
            }
        }

        // 3. Place Ice -> VerifiedInstantBreak (non-Silk-Touch) to create water source.
        if (settings.placeWaterWithIce() && schemState.is(Blocks.WATER) && wantsWaterSource && !platform.doesWaterEvaporate(level, pos)) {
            boolean alreadyWaterSource = worldFluid.is(FluidTags.WATER) && worldFluid.isSource();
            if (alreadyWaterSource) {
                return false;
            }
            BlockState below = level.getBlockState(pos.below());
            if (!platform.canIceMeltIntoWaterBelow(below)) {
                return false;
            }

            if (worldState.is(Blocks.ICE)) {
                ToolEvaluator.ToolCandidate pick = ToolEvaluator.findBestTool(
                        player,
                        level,
                        engine.optimisticSnapshot(),
                        worldState,
                        engine.printerHotbarSlot(),
                        stack -> ToolEvaluator.getSilkTouchLevel(level, stack) == 0
                );
                if (pick == null || (!player.hasInfiniteMaterials() && !ToolEvaluator.isInstantBreakProgress(pick.destroyProgress()))) {
                    return false;
                }
                ClientPrinterStateEngine.EnsureResult ensured = engine.ensureItemInHotbar(
                        mc, pick.itemId(), pick.durabilityPredicate()
                );
                if (ensured == ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
                    return engine.scheduleInstantBreak(
                            mc,
                            engine.printerHotbarSlot(),
                            wirePos,
                            WireDirection.UP,
                            ClientWireConverter.toWireBlockState(worldState),
                            !player.hasInfiniteMaterials()
                    );
                }
                return ensured == ClientPrinterStateEngine.EnsureResult.SWAPPED_ENQUEUED;
            }

            if (worldState.isAir() || worldState.canBeReplaced(Fluids.WATER)) {
                WireBlockState iceState = WireBlockState.of("minecraft:ice");
                return engine.schedulePlace(
                        mc,
                        wirePos,
                        "minecraft:ice",
                        "minecraft:ice",
                        iceState,
                        (byte) 0,
                        1,
                        ItemPredicates.ANY_NON_EMPTY
                );
            }
        }

        return false;
    }

    private static void recordMissingIfOutOfItem(
            LocalPlayer player,
            BlockPos pos,
            ClientPrinterStateEngine engine,
            String itemId
    ) {
        if (player.hasInfiniteMaterials() || !engine.canScheduleNewRequests() || !MissingBlockTracker.get().isWithinReach(player, pos)) {
            return;
        }
        InventorySnapshot snapshot = engine.optimisticSnapshot();
        for (InventorySnapshot.SlotEntry entry : snapshot.allEntries()) {
            WireItemStack stack = entry.stack();
            if (!stack.empty() && itemId.equals(stack.itemId())) {
                return;
            }
        }
        MissingBlockTracker.get().recordMissingFromOptimistic(
                itemId, MissingItemTrackerCore.RequirementKind.ANY, snapshot
        );
    }
}
