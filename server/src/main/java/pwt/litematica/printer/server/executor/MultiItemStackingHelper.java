package pwt.litematica.printer.server.executor;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.LeafLitterBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SegmentableBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.SlabType;
import pwt.litematica.printer.common.protocol.PlaceStatus;

import java.util.Collection;

/**
 * Computes exact item deltas and merged target states for the 8 single-cell multi-item
 * stacking block families (candles, sea pickles, turtle eggs, slabs, flower beds,
 * leaf litter, snow layers, and multiface/vines).
 */
public final class MultiItemStackingHelper {
    public record StackingPlan(
            boolean isMultiItemBlock,
            boolean valid,
            int delta,
            boolean replacingSameBlock,
            BlockState finalState,
            PlaceStatus failStatus
    ) {
        public static StackingPlan singleItem(BlockState finalState) {
            return new StackingPlan(false, true, 1, false, finalState, PlaceStatus.SUCCESS);
        }

        public static StackingPlan ok(int delta, boolean replacingSameBlock, BlockState finalState) {
            return new StackingPlan(true, true, delta, replacingSameBlock, finalState, PlaceStatus.SUCCESS);
        }

        public static StackingPlan fail(PlaceStatus status, BlockState fallbackState) {
            return new StackingPlan(true, false, 0, false, fallbackState, status);
        }
    }

    private MultiItemStackingHelper() {
    }

    public static boolean isMultiItemBlock(Block block) {
        return block instanceof CandleBlock
                || block instanceof SeaPickleBlock
                || block instanceof TurtleEggBlock
                || block instanceof SlabBlock
                || block instanceof FlowerBedBlock
                || block instanceof LeafLitterBlock
                || block instanceof SnowLayerBlock
                || block instanceof MultifaceBlock
                || block instanceof VineBlock;
    }

    public static StackingPlan compute(BlockState currentState, BlockState sanitizedTarget) {
        Block block = sanitizedTarget.getBlock();
        boolean sameBlock = currentState.is(block);

        if (block instanceof CandleBlock) {
            BlockState merged = sameBlock
                    ? sanitizedTarget
                    .setValue(CandleBlock.LIT, currentState.getValue(CandleBlock.LIT))
                    .setValue(CandleBlock.WATERLOGGED, currentState.getValue(CandleBlock.WATERLOGGED))
                    : sanitizedTarget;
            return computeIntegerCount(sameBlock, currentState, merged, CandleBlock.CANDLES);
        }

        if (block instanceof SeaPickleBlock) {
            BlockState merged = sameBlock
                    ? sanitizedTarget.setValue(SeaPickleBlock.WATERLOGGED, currentState.getValue(SeaPickleBlock.WATERLOGGED))
                    : sanitizedTarget;
            return computeIntegerCount(sameBlock, currentState, merged, SeaPickleBlock.PICKLES);
        }

        if (block instanceof TurtleEggBlock) {
            BlockState merged = sameBlock
                    ? sanitizedTarget.setValue(TurtleEggBlock.HATCH, currentState.getValue(TurtleEggBlock.HATCH))
                    : sanitizedTarget;
            return computeIntegerCount(sameBlock, currentState, merged, TurtleEggBlock.EGGS);
        }

        if (block instanceof SlabBlock) {
            SlabType targetType = sanitizedTarget.getValue(SlabBlock.TYPE);
            if (!sameBlock) {
                int delta = targetType == SlabType.DOUBLE ? 2 : 1;
                return StackingPlan.ok(delta, false, sanitizedTarget);
            }
            SlabType currentType = currentState.getValue(SlabBlock.TYPE);
            if (currentType == SlabType.DOUBLE || targetType != SlabType.DOUBLE) {
                return StackingPlan.fail(PlaceStatus.NOT_REPLACEABLE, sanitizedTarget);
            }
            BlockState merged = sanitizedTarget
                    .setValue(SlabBlock.TYPE, SlabType.DOUBLE)
                    .setValue(SlabBlock.WATERLOGGED, false);
            return StackingPlan.ok(1, true, merged);
        }

        if (block instanceof FlowerBedBlock) {
            BlockState merged = sameBlock
                    ? sanitizedTarget.setValue(FlowerBedBlock.FACING, currentState.getValue(FlowerBedBlock.FACING))
                    : sanitizedTarget;
            return computeIntegerCount(sameBlock, currentState, merged, FlowerBedBlock.AMOUNT);
        }

        if (block instanceof LeafLitterBlock litter) {
            IntegerProperty prop = litter.getSegmentAmountProperty();
            BlockState merged = sameBlock
                    ? sanitizedTarget.setValue(LeafLitterBlock.FACING, currentState.getValue(LeafLitterBlock.FACING))
                    : sanitizedTarget;
            return computeIntegerCount(sameBlock, currentState, merged, prop);
        }

        if (block instanceof SnowLayerBlock) {
            return computeIntegerCount(sameBlock, currentState, sanitizedTarget, SnowLayerBlock.LAYERS);
        }

        if (block instanceof MultifaceBlock) {
            BlockState merged = sameBlock
                    ? sanitizedTarget.setValue(MultifaceBlock.WATERLOGGED, currentState.getValue(MultifaceBlock.WATERLOGGED))
                    : sanitizedTarget;
            return computeMonotonicFaces(sameBlock, currentState, merged, MultifaceFaceHelper.ALL_FACES);
        }

        if (block instanceof VineBlock) {
            return computeMonotonicFaces(sameBlock, currentState, sanitizedTarget, VineBlock.PROPERTY_BY_DIRECTION.values());
        }

        return StackingPlan.singleItem(sanitizedTarget);
    }

    private static StackingPlan computeIntegerCount(
            boolean sameBlock,
            BlockState currentState,
            BlockState mergedTarget,
            IntegerProperty countProperty
    ) {
        int targetCount = mergedTarget.getValue(countProperty);
        int existingCount = sameBlock ? currentState.getValue(countProperty) : 0;
        int delta = targetCount - existingCount;
        if (delta <= 0) {
            return StackingPlan.fail(
                    sameBlock ? PlaceStatus.NOT_REPLACEABLE : PlaceStatus.INVALID_STATE,
                    mergedTarget
            );
        }
        return StackingPlan.ok(delta, sameBlock, mergedTarget);
    }

    private static StackingPlan computeMonotonicFaces(
            boolean sameBlock,
            BlockState currentState,
            BlockState mergedTarget,
            Collection<BooleanProperty> faceProps
    ) {
        int currentCount = 0;
        int targetCount = 0;
        for (BooleanProperty prop : faceProps) {
            if (!mergedTarget.hasProperty(prop)) {
                continue;
            }
            boolean currentFace = sameBlock && currentState.getValue(prop);
            boolean targetFace = mergedTarget.getValue(prop);
            if (currentFace && !targetFace) {
                return StackingPlan.fail(PlaceStatus.INVALID_STATE, mergedTarget);
            }
            if (currentFace) {
                currentCount++;
            }
            if (targetFace) {
                targetCount++;
            }
        }
        int delta = targetCount - currentCount;
        if (delta <= 0) {
            return StackingPlan.fail(
                    sameBlock ? PlaceStatus.NOT_REPLACEABLE : PlaceStatus.INVALID_STATE,
                    mergedTarget
            );
        }
        return StackingPlan.ok(delta, sameBlock, mergedTarget);
    }

    private static final class MultifaceFaceHelper {
        private static final Collection<BooleanProperty> ALL_FACES = java.util.List.of(
                BlockStateProperties.UP,
                BlockStateProperties.DOWN,
                BlockStateProperties.NORTH,
                BlockStateProperties.SOUTH,
                BlockStateProperties.EAST,
                BlockStateProperties.WEST
        );
    }
}
