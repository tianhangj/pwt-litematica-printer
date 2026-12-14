package pwt.litematica.printer.server.executor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.EndRodBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeafLitterBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MangrovePropaguleBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.protocol.PlaceStatus;

import java.util.Set;

/**
 * Validates Item -> Block correspondence and resolves client-requested {@link BlockState}
 * through vanilla {@link Block#getStateForPlacement} with targeted exceptions for
 * Repeater/Comparator/NoteBlock placement properties and direct Door/Chest facing &amp; joining.
 */
public final class BlockStateSanitizer {
    private static final Set<Block> FORBIDDEN_DIRECT_BLOCKS = Set.of(
            Blocks.AIR,
            Blocks.CAVE_AIR,
            Blocks.VOID_AIR,
            Blocks.WATER,
            Blocks.LAVA,
            Blocks.WATER_CAULDRON,
            Blocks.LAVA_CAULDRON,
            Blocks.POWDER_SNOW_CAULDRON,
            Blocks.BIG_DRIPLEAF_STEM,
            Blocks.MOVING_PISTON,
            Blocks.PISTON_HEAD,
            Blocks.NETHER_PORTAL,
            Blocks.END_PORTAL,
            Blocks.END_GATEWAY,
            Blocks.FIRE,
            Blocks.SOUL_FIRE,
            Blocks.FROSTED_ICE
    );

    private static final Set<Property<?>> STATIC_ALLOWED_PLACEMENT_PROPERTIES = Set.of(
            BlockStateProperties.FACING,
            BlockStateProperties.HORIZONTAL_FACING,
            BlockStateProperties.FACING_HOPPER,
            BlockStateProperties.AXIS,
            BlockStateProperties.HORIZONTAL_AXIS,
            BlockStateProperties.ATTACH_FACE,
            BlockStateProperties.BELL_ATTACHMENT,
            BlockStateProperties.HALF,
            BlockStateProperties.DOUBLE_BLOCK_HALF,
            BlockStateProperties.BED_PART,
            BlockStateProperties.SLAB_TYPE,
            BlockStateProperties.CHEST_TYPE,
            BlockStateProperties.DOOR_HINGE,
            BlockStateProperties.ROTATION_16,
            BlockStateProperties.ORIENTATION,
            BlockStateProperties.VERTICAL_DIRECTION,
            BlockStateProperties.DELAY,
            BlockStateProperties.MODE_COMPARATOR,
            BlockStateProperties.NOTE,
            BlockStateProperties.CANDLES,
            BlockStateProperties.PICKLES,
            BlockStateProperties.EGGS,
            BlockStateProperties.FLOWER_AMOUNT,
            BlockStateProperties.SEGMENT_AMOUNT,
            BlockStateProperties.LAYERS
    );

    private static final Set<BooleanProperty> DIRECTIONAL_FACE_PROPERTIES = Set.of(
            BlockStateProperties.UP,
            BlockStateProperties.DOWN,
            BlockStateProperties.NORTH,
            BlockStateProperties.SOUTH,
            BlockStateProperties.EAST,
            BlockStateProperties.WEST
    );

    public record SanitizeResult(
            boolean valid,
            @Nullable BlockState sanitizedState,
            @Nullable PlaceStatus failStatus
    ) {
        public static SanitizeResult ok(BlockState state) {
            return new SanitizeResult(true, state, null);
        }

        public static SanitizeResult fail(PlaceStatus status) {
            return new SanitizeResult(false, null, status);
        }
    }

    private BlockStateSanitizer() {
    }

    public static boolean isForbiddenDirectPlacementBlock(Block block) {
        return FORBIDDEN_DIRECT_BLOCKS.contains(block);
    }

    public static boolean isValidItemForBlock(Item item, Block targetBlock) {
        if (isForbiddenDirectPlacementBlock(targetBlock)) {
            return false;
        }
        return Item.BY_BLOCK.get(targetBlock) == item;
    }

    public static SanitizeResult resolveForPlacement(
            Level level,
            @Nullable Player player,
            InteractionHand hand,
            ItemStack heldStack,
            BlockPos pos,
            BlockState currentState,
            BlockState requestedState
    ) {
        Block block = requestedState.getBlock();
        if (isForbiddenDirectPlacementBlock(block)) {
            return SanitizeResult.fail(PlaceStatus.ITEM_MISMATCH);
        }
        if (block instanceof BedBlock && requestedState.getValue(BedBlock.PART) != BedPart.FOOT) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }
        if (block instanceof DoorBlock && requestedState.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }
        if (block instanceof DoublePlantBlock && requestedState.getValue(DoublePlantBlock.HALF) != DoubleBlockHalf.LOWER) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }

        // User-approved exception: DoorBlock directly honors requested facing and hinge.
        if (block instanceof DoorBlock) {
            boolean powered = level.hasNeighborSignal(pos) || level.hasNeighborSignal(pos.above());
            BlockState doorState = block.defaultBlockState()
                    .setValue(DoorBlock.FACING, requestedState.getValue(DoorBlock.FACING))
                    .setValue(DoorBlock.HINGE, requestedState.getValue(DoorBlock.HINGE))
                    .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                    .setValue(DoorBlock.POWERED, powered)
                    .setValue(DoorBlock.OPEN, powered);
            return SanitizeResult.ok(doorState);
        }

        // User-approved exception: ChestBlock (incl. TrappedChest & CopperChest) directly honors facing and type.
        if (block instanceof ChestBlock) {
            BlockState chestState = block.defaultBlockState()
                    .setValue(ChestBlock.FACING, requestedState.getValue(ChestBlock.FACING))
                    .setValue(ChestBlock.TYPE, requestedState.getValue(ChestBlock.TYPE))
                    .setValue(ChestBlock.WATERLOGGED, level.getFluidState(pos).is(Fluids.WATER));
            return SanitizeResult.ok(chestState);
        }

        if (block instanceof MultifaceBlock multiface) {
            return resolveMultifacePlacement(level, pos, currentState, requestedState, multiface);
        }
        if (block instanceof VineBlock vine) {
            return resolveVinePlacement(level, pos, requestedState, vine);
        }

        SyntheticBlockPlaceContext context = SyntheticBlockPlaceContext.forRequestedState(
                level, player, hand, heldStack, pos, requestedState
        );
        BlockState placed = block.getStateForPlacement(context);
        if (placed == null) {
            return SanitizeResult.fail(PlaceStatus.CANNOT_SURVIVE);
        }

        if (block instanceof BellBlock && placed.is(block)) {
            BellAttachType reqAttach = requestedState.getValue(BellBlock.ATTACHMENT);
            BellAttachType placedAttach = placed.getValue(BellBlock.ATTACHMENT);
            boolean requestedWall = reqAttach == BellAttachType.SINGLE_WALL || reqAttach == BellAttachType.DOUBLE_WALL;
            boolean placedWall = placedAttach == BellAttachType.SINGLE_WALL || placedAttach == BellAttachType.DOUBLE_WALL;
            if (requestedWall && !placedWall) {
                return SanitizeResult.fail(PlaceStatus.CANNOT_SURVIVE);
            }
        }

        if (block instanceof PointedDripstoneBlock && placed.is(block)) {
            if (placed.getValue(PointedDripstoneBlock.TIP_DIRECTION)
                    != requestedState.getValue(PointedDripstoneBlock.TIP_DIRECTION)) {
                return SanitizeResult.fail(PlaceStatus.CANNOT_SURVIVE);
            }
        }

        if (block instanceof EndRodBlock && placed.is(block)) {
            placed = placed.setValue(EndRodBlock.FACING, requestedState.getValue(EndRodBlock.FACING));
        }

        // User-approved exception: Repeater/Comparator/NoteBlock allow direct property specification.
        if (placed.getBlock() instanceof RepeaterBlock) {
            placed = placed.setValue(RepeaterBlock.DELAY, requestedState.getValue(RepeaterBlock.DELAY));
        } else if (placed.getBlock() instanceof ComparatorBlock) {
            placed = placed.setValue(ComparatorBlock.MODE, requestedState.getValue(ComparatorBlock.MODE));
        } else if (placed.getBlock() instanceof NoteBlock) {
            placed = placed.setValue(NoteBlock.NOTE, requestedState.getValue(NoteBlock.NOTE));
        }

        placed = applyMultiItemTargetCounts(placed, requestedState);
        return SanitizeResult.ok(placed);
    }

    public static SanitizeResult sanitizeForPlacement(
            @Nullable Level level,
            @Nullable BlockPos pos,
            BlockState requestedState
    ) {
        if (level != null && pos != null) {
            return resolveForPlacement(
                    level,
                    null,
                    InteractionHand.MAIN_HAND,
                    ItemStack.EMPTY,
                    pos,
                    level.getBlockState(pos),
                    requestedState
            );
        }
        return sanitizeStaticWithoutLevel(requestedState);
    }

    private static SanitizeResult resolveMultifacePlacement(
            Level level,
            BlockPos pos,
            BlockState currentState,
            BlockState requestedState,
            MultifaceBlock multiface
    ) {
        boolean sameBlock = currentState.is(multiface);
        BlockState sanitized = sameBlock ? currentState : multiface.defaultBlockState();
        if (!sameBlock && sanitized.hasProperty(BlockStateProperties.WATERLOGGED)) {
            boolean waterlogged = multiface instanceof SimpleWaterloggedBlock
                    && level.getFluidState(pos).isSourceOfType(Fluids.WATER);
            sanitized = sanitized.setValue(BlockStateProperties.WATERLOGGED, waterlogged);
        }
        for (Direction dir : Direction.values()) {
            BooleanProperty faceProp = MultifaceBlock.getFaceProperty(dir);
            if (sanitized.hasProperty(faceProp) && requestedState.hasProperty(faceProp)) {
                sanitized = sanitized.setValue(faceProp, requestedState.getValue(faceProp));
            }
        }
        if (MultifaceBlock.availableFaces(sanitized).isEmpty()) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }
        for (Direction dir : Direction.values()) {
            if (MultifaceBlock.hasFace(sanitized, dir)) {
                if (!sanitized.hasProperty(MultifaceBlock.getFaceProperty(dir))
                        || !MultifaceBlock.canAttachTo(level, pos, dir)) {
                    return SanitizeResult.fail(PlaceStatus.CANNOT_SURVIVE);
                }
            }
        }
        return SanitizeResult.ok(sanitized);
    }

    private static SanitizeResult resolveVinePlacement(
            Level level,
            BlockPos pos,
            BlockState requestedState,
            VineBlock vine
    ) {
        BlockState sanitized = vine.defaultBlockState();
        for (BooleanProperty prop : VineBlock.PROPERTY_BY_DIRECTION.values()) {
            sanitized = copyProperty(sanitized, requestedState, prop);
        }
        if (!hasAnyVineFace(sanitized)) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }
        for (Direction dir : VineBlock.PROPERTY_BY_DIRECTION.keySet()) {
            BooleanProperty prop = VineBlock.getPropertyForFace(dir);
            if (sanitized.getValue(prop) && !canSupportVineFace(level, pos, vine, dir)) {
                return SanitizeResult.fail(PlaceStatus.CANNOT_SURVIVE);
            }
        }
        return SanitizeResult.ok(sanitized);
    }

    private static boolean canSupportVineFace(Level level, BlockPos pos, VineBlock vine, Direction dir) {
        if (dir == Direction.DOWN) {
            return false;
        }
        if (VineBlock.isAcceptableNeighbour(level, pos.relative(dir), dir)) {
            return true;
        }
        if (dir.getAxis().isVertical()) {
            return false;
        }
        BlockState aboveState = level.getBlockState(pos.above());
        return aboveState.is(vine) && aboveState.getValue(VineBlock.getPropertyForFace(dir));
    }

    private static BlockState applyMultiItemTargetCounts(BlockState placed, BlockState requestedState) {
        Block block = placed.getBlock();
        if (!placed.is(requestedState.getBlock())) {
            return placed;
        }
        if (block instanceof CandleBlock) {
            return placed.setValue(CandleBlock.CANDLES, requestedState.getValue(CandleBlock.CANDLES));
        }
        if (block instanceof SeaPickleBlock) {
            return placed.setValue(SeaPickleBlock.PICKLES, requestedState.getValue(SeaPickleBlock.PICKLES));
        }
        if (block instanceof TurtleEggBlock) {
            return placed.setValue(TurtleEggBlock.EGGS, requestedState.getValue(TurtleEggBlock.EGGS));
        }
        if (block instanceof SlabBlock) {
            SlabType requestedType = requestedState.getValue(SlabBlock.TYPE);
            if (requestedType == SlabType.DOUBLE) {
                return placed.setValue(SlabBlock.TYPE, SlabType.DOUBLE).setValue(SlabBlock.WATERLOGGED, false);
            }
            return placed.setValue(SlabBlock.TYPE, requestedType);
        }
        if (block instanceof FlowerBedBlock) {
            return placed.setValue(FlowerBedBlock.AMOUNT, requestedState.getValue(FlowerBedBlock.AMOUNT));
        }
        if (block instanceof LeafLitterBlock litter) {
            IntegerProperty amountProp = litter.getSegmentAmountProperty();
            return placed.setValue(amountProp, requestedState.getValue(amountProp));
        }
        if (block instanceof SnowLayerBlock) {
            return placed.setValue(SnowLayerBlock.LAYERS, requestedState.getValue(SnowLayerBlock.LAYERS));
        }
        return placed;
    }

    private static SanitizeResult sanitizeStaticWithoutLevel(BlockState requestedState) {
        Block block = requestedState.getBlock();
        if (isForbiddenDirectPlacementBlock(block)) {
            return SanitizeResult.fail(PlaceStatus.ITEM_MISMATCH);
        }
        if (block instanceof BedBlock && requestedState.getValue(BedBlock.PART) != BedPart.FOOT) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }
        if (block instanceof DoorBlock && requestedState.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }
        if (block instanceof DoublePlantBlock && requestedState.getValue(DoublePlantBlock.HALF) != DoubleBlockHalf.LOWER) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }

        BlockState sanitized = block.defaultBlockState();
        boolean allowDirectionalFaces = block instanceof MultifaceBlock || block instanceof VineBlock;

        for (Property<?> property : sanitized.getProperties()) {
            if (STATIC_ALLOWED_PLACEMENT_PROPERTIES.contains(property)
                    || (block instanceof LanternBlock && property == BlockStateProperties.HANGING)
                    || (allowDirectionalFaces && property instanceof BooleanProperty bp && DIRECTIONAL_FACE_PROPERTIES.contains(bp))) {
                sanitized = copyProperty(sanitized, requestedState, property);
            }
        }

        if (block instanceof BaseRailBlock rail) {
            var shapeProp = rail.getShapeProperty();
            RailShape reqShape = requestedState.getValue(shapeProp);
            boolean eastWest = reqShape == RailShape.EAST_WEST
                    || reqShape == RailShape.ASCENDING_EAST
                    || reqShape == RailShape.ASCENDING_WEST;
            sanitized = sanitized.setValue(shapeProp, eastWest ? RailShape.EAST_WEST : RailShape.NORTH_SOUTH);
        }

        if (block instanceof MangrovePropaguleBlock) {
            sanitized = sanitized.setValue(MangrovePropaguleBlock.HANGING, false)
                    .setValue(MangrovePropaguleBlock.AGE, 4);
        }

        if (sanitized.hasProperty(BlockStateProperties.WATERLOGGED)) {
            sanitized = sanitized.setValue(BlockStateProperties.WATERLOGGED, false);
        }

        if (block instanceof LeavesBlock && sanitized.hasProperty(LeavesBlock.PERSISTENT)) {
            sanitized = sanitized.setValue(LeavesBlock.PERSISTENT, true);
        }

        if (block instanceof MultifaceBlock && MultifaceBlock.availableFaces(sanitized).isEmpty()) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }
        if (block instanceof VineBlock && !hasAnyVineFace(sanitized)) {
            return SanitizeResult.fail(PlaceStatus.INVALID_STATE);
        }

        return SanitizeResult.ok(sanitized);
    }

    private static boolean hasAnyVineFace(BlockState state) {
        for (BooleanProperty prop : VineBlock.PROPERTY_BY_DIRECTION.values()) {
            if (state.getValue(prop)) {
                return true;
            }
        }
        return false;
    }

    private static <T extends Comparable<T>> BlockState copyProperty(
            BlockState target,
            BlockState source,
            Property<T> property
    ) {
        return target.setValue(property, source.getValue(property));
    }
}
