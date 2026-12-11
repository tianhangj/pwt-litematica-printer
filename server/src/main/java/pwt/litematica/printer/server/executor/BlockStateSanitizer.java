package pwt.litematica.printer.server.executor;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.protocol.PlaceStatus;

import java.util.Set;

/**
 * Validates Item -> Block correspondence and sanitizes client-requested {@link BlockState}
 * properties against a placement allowlist + server-computed environmental invariants.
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

    private static final Set<Property<?>> ALLOWED_PLACEMENT_PROPERTIES = Set.of(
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
            BlockStateProperties.STAIRS_SHAPE,
            BlockStateProperties.CHEST_TYPE,
            BlockStateProperties.DOOR_HINGE,
            BlockStateProperties.ROTATION_16,
            BlockStateProperties.ORIENTATION,
            BlockStateProperties.VERTICAL_DIRECTION,
            BlockStateProperties.HANGING,
            BlockStateProperties.RAIL_SHAPE,
            BlockStateProperties.RAIL_SHAPE_STRAIGHT,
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

    public static SanitizeResult sanitizeForPlacement(
            @Nullable Level level,
            @Nullable BlockPos pos,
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

        BlockState sanitized = block.defaultBlockState();
        boolean allowDirectionalFaces = block instanceof MultifaceBlock || block instanceof VineBlock;

        for (Property<?> property : sanitized.getProperties()) {
            if (ALLOWED_PLACEMENT_PROPERTIES.contains(property)
                    || (allowDirectionalFaces && property instanceof BooleanProperty bp && DIRECTIONAL_FACE_PROPERTIES.contains(bp))) {
                sanitized = copyProperty(sanitized, requestedState, property);
            }
        }

        if (sanitized.hasProperty(BlockStateProperties.WATERLOGGED)) {
            boolean isDoubleSlab = block instanceof SlabBlock && sanitized.getValue(SlabBlock.TYPE) == SlabType.DOUBLE;
            boolean waterlogged = block instanceof SimpleWaterloggedBlock
                    && !isDoubleSlab
                    && level != null
                    && pos != null
                    && level.getFluidState(pos).isSourceOfType(Fluids.WATER);
            sanitized = sanitized.setValue(BlockStateProperties.WATERLOGGED, waterlogged);
        }

        if (block instanceof LeavesBlock && sanitized.hasProperty(LeavesBlock.PERSISTENT)) {
            sanitized = sanitized.setValue(LeavesBlock.PERSISTENT, true);
        }

        if (block instanceof DoorBlock && level != null && pos != null) {
            boolean powered = level.hasNeighborSignal(pos) || level.hasNeighborSignal(pos.above());
            sanitized = sanitized.setValue(DoorBlock.POWERED, powered).setValue(DoorBlock.OPEN, powered);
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
