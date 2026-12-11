package pwt.litematica.printer.client.mode.print;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.LeafLitterBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.Collection;
import java.util.List;

/**
 * Client-side mirror of {@code MultiItemStackingHelper} for exact single-cell
 * multi-item consumption deltas across all 8 stacking block families.
 */
public final class ClientMultiItemRules {
    public record StackPlan(boolean isMultiItem, boolean valid, int delta) {
        public static final StackPlan NOT_APPLICABLE = new StackPlan(false, true, 1);
        public static final StackPlan INVALID = new StackPlan(true, false, 0);

        public static StackPlan ok(int delta) {
            return new StackPlan(true, true, delta);
        }
    }

    private static final Collection<BooleanProperty> MULTIFACE_PROPS = List.of(
            BlockStateProperties.UP,
            BlockStateProperties.DOWN,
            BlockStateProperties.NORTH,
            BlockStateProperties.SOUTH,
            BlockStateProperties.EAST,
            BlockStateProperties.WEST
    );

    private ClientMultiItemRules() {
    }

    public static StackPlan evaluate(BlockState currentState, BlockState targetState) {
        Block block = targetState.getBlock();
        boolean sameBlock = currentState.is(block);

        if (block instanceof CandleBlock) {
            return countDelta(sameBlock, currentState, targetState, CandleBlock.CANDLES);
        }
        if (block instanceof SeaPickleBlock) {
            return countDelta(sameBlock, currentState, targetState, SeaPickleBlock.PICKLES);
        }
        if (block instanceof TurtleEggBlock) {
            return countDelta(sameBlock, currentState, targetState, TurtleEggBlock.EGGS);
        }
        if (block instanceof SlabBlock) {
            SlabType targetType = targetState.getValue(SlabBlock.TYPE);
            if (!sameBlock) {
                return StackPlan.ok(targetType == SlabType.DOUBLE ? 2 : 1);
            }
            SlabType currentType = currentState.getValue(SlabBlock.TYPE);
            if (currentType == SlabType.DOUBLE || targetType != SlabType.DOUBLE) {
                return StackPlan.INVALID;
            }
            return StackPlan.ok(1);
        }
        if (block instanceof FlowerBedBlock) {
            return countDelta(sameBlock, currentState, targetState, FlowerBedBlock.AMOUNT);
        }
        if (block instanceof LeafLitterBlock litter) {
            return countDelta(sameBlock, currentState, targetState, litter.getSegmentAmountProperty());
        }
        if (block instanceof SnowLayerBlock) {
            return countDelta(sameBlock, currentState, targetState, SnowLayerBlock.LAYERS);
        }
        if (block instanceof MultifaceBlock) {
            return monotonicFaceDelta(sameBlock, currentState, targetState, MULTIFACE_PROPS);
        }
        if (block instanceof VineBlock) {
            return monotonicFaceDelta(sameBlock, currentState, targetState, VineBlock.PROPERTY_BY_DIRECTION.values());
        }
        return StackPlan.NOT_APPLICABLE;
    }

    private static StackPlan countDelta(
            boolean sameBlock,
            BlockState currentState,
            BlockState targetState,
            IntegerProperty property
    ) {
        int target = targetState.getValue(property);
        int existing = sameBlock ? currentState.getValue(property) : 0;
        int delta = target - existing;
        return delta > 0 ? StackPlan.ok(delta) : StackPlan.INVALID;
    }

    private static StackPlan monotonicFaceDelta(
            boolean sameBlock,
            BlockState currentState,
            BlockState targetState,
            Collection<BooleanProperty> props
    ) {
        int currentCount = 0;
        int targetCount = 0;
        for (BooleanProperty prop : props) {
            if (!targetState.hasProperty(prop)) {
                continue;
            }
            boolean hasCurrent = sameBlock && currentState.getValue(prop);
            boolean hasTarget = targetState.getValue(prop);
            if (hasCurrent && !hasTarget) {
                return StackPlan.INVALID;
            }
            if (hasCurrent) {
                currentCount++;
            }
            if (hasTarget) {
                targetCount++;
            }
        }
        int delta = targetCount - currentCount;
        return delta > 0 ? StackPlan.ok(delta) : StackPlan.INVALID;
    }
}
