package pwt.litematica.printer.server.executor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.FrontAndTop;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BaseCoralWallFanBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CalibratedSculkSensorBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.CrafterBlock;
import net.minecraft.world.level.block.DecoratedPotBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.EndRodBlock;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LightningRodBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DripstoneThickness;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Synthetic {@link BlockPlaceContext} that reconstructs the vanilla player look, click face,
 * click location, rotation, and sneak state required for {@link Block#getStateForPlacement}
 * to produce the requested orientation/attachment while still computing all world-dependent
 * neighbor, fluid, and redstone properties using vanilla rules.
 */
final class SyntheticBlockPlaceContext extends BlockPlaceContext {
    private static final Direction[] DEFAULT_LOOKING_DIRECTIONS = {
            Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST, Direction.DOWN, Direction.UP
    };

    private final BlockPos targetPos;
    private final Direction clickedFace;
    private final Vec3 clickLocation;
    private final boolean replaceClickedOverride;
    private final Direction horizontalDirection;
    private final Direction nearestLookingDirection;
    private final Direction nearestLookingVerticalDirection;
    private final Direction[] nearestLookingDirections;
    private final float rotation;
    private final boolean secondaryUseActive;
    private final boolean initialized;

    private SyntheticBlockPlaceContext(
            Level level,
            @Nullable Player player,
            InteractionHand hand,
            ItemStack heldStack,
            BlockPos pos,
            Direction clickedFace,
            Vec3 clickLocation,
            boolean replaceClickedOverride,
            Direction horizontalDirection,
            Direction nearestLookingDirection,
            Direction nearestLookingVerticalDirection,
            Direction[] nearestLookingDirections,
            float rotation,
            boolean secondaryUseActive
    ) {
        super(level, player, hand, heldStack, new BlockHitResult(clickLocation, clickedFace, pos, false));
        this.targetPos = pos;
        this.clickedFace = clickedFace;
        this.clickLocation = clickLocation;
        this.replaceClickedOverride = replaceClickedOverride;
        this.horizontalDirection = horizontalDirection;
        this.nearestLookingDirection = nearestLookingDirection;
        this.nearestLookingVerticalDirection = nearestLookingVerticalDirection;
        this.nearestLookingDirections = nearestLookingDirections;
        this.rotation = rotation;
        this.secondaryUseActive = secondaryUseActive;
        this.initialized = true;
    }

    static SyntheticBlockPlaceContext forRequestedState(
            Level level,
            @Nullable Player player,
            InteractionHand hand,
            ItemStack heldStack,
            BlockPos pos,
            BlockState requestedState
    ) {
        Block block = requestedState.getBlock();

        Direction clickedFace = Direction.UP;
        Vec3 clickLocation = Vec3.atCenterOf(pos);
        boolean replaceClicked = true;
        Direction horizontalDirection = Direction.NORTH;
        Direction nearestLookingDirection = Direction.NORTH;
        Direction nearestLookingVerticalDirection = Direction.DOWN;
        Direction[] nearestLookingDirections = DEFAULT_LOOKING_DIRECTIONS;
        float rotation = 0.0F;
        boolean secondaryUseActive = false;

        if (block instanceof StairBlock) {
            horizontalDirection = requestedState.getValue(StairBlock.FACING);
            Half half = requestedState.getValue(StairBlock.HALF);
            clickedFace = half == Half.TOP ? Direction.DOWN : Direction.UP;
            clickLocation = new Vec3(
                    pos.getX() + 0.5,
                    pos.getY() + (half == Half.TOP ? 0.75 : 0.25),
                    pos.getZ() + 0.5
            );
        } else if (block instanceof SlabBlock) {
            SlabType type = requestedState.getValue(SlabBlock.TYPE);
            boolean top = type == SlabType.TOP;
            clickedFace = top ? Direction.DOWN : Direction.UP;
            clickLocation = new Vec3(pos.getX() + 0.5, pos.getY() + (top ? 0.75 : 0.25), pos.getZ() + 0.5);
        } else if (block instanceof TrapDoorBlock) {
            horizontalDirection = requestedState.getValue(TrapDoorBlock.FACING).getOpposite();
            Half half = requestedState.getValue(TrapDoorBlock.HALF);
            clickedFace = half == Half.BOTTOM ? Direction.UP : Direction.DOWN;
        } else if (block instanceof BellBlock) {
            Direction facing = requestedState.getValue(BellBlock.FACING);
            BellAttachType attachment = requestedState.getValue(BellBlock.ATTACHMENT);
            horizontalDirection = facing;
            clickedFace = switch (attachment) {
                case FLOOR -> Direction.UP;
                case CEILING -> Direction.DOWN;
                case SINGLE_WALL, DOUBLE_WALL -> facing.getOpposite();
            };
        } else if (block instanceof FaceAttachedHorizontalDirectionalBlock) {
            Direction facing = requestedState.getValue(FaceAttachedHorizontalDirectionalBlock.FACING);
            AttachFace face = requestedState.getValue(FaceAttachedHorizontalDirectionalBlock.FACE);
            horizontalDirection = facing;
            nearestLookingDirections = new Direction[]{switch (face) {
                case FLOOR -> Direction.DOWN;
                case CEILING -> Direction.UP;
                case WALL -> facing.getOpposite();
            }};
        } else if (block instanceof LanternBlock) {
            boolean hanging = requestedState.getValue(LanternBlock.HANGING);
            nearestLookingDirections = new Direction[]{hanging ? Direction.UP : Direction.DOWN};
        } else if (block instanceof BaseRailBlock rail) {
            RailShape shape = requestedState.getValue(rail.getShapeProperty());
            boolean eastWest = shape == RailShape.EAST_WEST
                    || shape == RailShape.ASCENDING_EAST
                    || shape == RailShape.ASCENDING_WEST;
            horizontalDirection = eastWest ? Direction.EAST : Direction.NORTH;
        } else if (block instanceof CocoaBlock) {
            nearestLookingDirections = new Direction[]{requestedState.getValue(CocoaBlock.FACING)};
        } else if (block instanceof WallHangingSignBlock) {
            Direction facing = requestedState.getValue(WallHangingSignBlock.FACING);
            nearestLookingDirections = new Direction[]{facing.getOpposite()};
            clickedFace = facing.getClockWise();
        } else if (block instanceof WallTorchBlock
                || block instanceof RedstoneWallTorchBlock
                || block instanceof WallSignBlock
                || block instanceof WallBannerBlock
                || block instanceof WallSkullBlock
                || block instanceof LadderBlock
                || block instanceof TripWireHookBlock
                || block instanceof BaseCoralWallFanBlock) {
            Direction facing = requestedState.getValue(BlockStateProperties.HORIZONTAL_FACING);
            nearestLookingDirections = new Direction[]{facing.getOpposite()};
        } else if (block instanceof PointedDripstoneBlock) {
            Direction tipDir = requestedState.getValue(PointedDripstoneBlock.TIP_DIRECTION);
            DripstoneThickness thickness = requestedState.getValue(PointedDripstoneBlock.THICKNESS);
            nearestLookingVerticalDirection = tipDir.getOpposite();
            secondaryUseActive = thickness != DripstoneThickness.TIP_MERGE;
        } else if (block instanceof CeilingHangingSignBlock) {
            int rot = requestedState.getValue(CeilingHangingSignBlock.ROTATION);
            rotation = rot * 22.5F - 180.0F;
            secondaryUseActive = requestedState.getValue(CeilingHangingSignBlock.ATTACHED);
        } else if (block instanceof StandingSignBlock || block instanceof BannerBlock) {
            int rot = requestedState.getValue(BlockStateProperties.ROTATION_16);
            rotation = rot * 22.5F - 180.0F;
        } else if (block instanceof SkullBlock) {
            int rot = requestedState.getValue(SkullBlock.ROTATION);
            rotation = rot * 22.5F;
        } else if (block instanceof CrafterBlock) {
            FrontAndTop orient = requestedState.getValue(BlockStateProperties.ORIENTATION);
            Direction front = orient.front();
            Direction top = orient.top();
            nearestLookingDirection = front.getOpposite();
            if (front == Direction.DOWN) {
                horizontalDirection = top.getOpposite();
            } else if (front == Direction.UP) {
                horizontalDirection = top;
            } else {
                horizontalDirection = front;
            }
        } else if (block instanceof JigsawBlock) {
            FrontAndTop orient = requestedState.getValue(JigsawBlock.ORIENTATION);
            clickedFace = orient.front();
            horizontalDirection = orient.top().getAxis().isHorizontal()
                    ? orient.top().getOpposite()
                    : Direction.NORTH;
        } else if (block instanceof AnvilBlock) {
            horizontalDirection = requestedState.getValue(AnvilBlock.FACING).getCounterClockWise();
        } else if (block instanceof HopperBlock) {
            Direction facing = requestedState.getValue(HopperBlock.FACING);
            clickedFace = facing == Direction.DOWN ? Direction.UP : facing.getOpposite();
        } else if (block instanceof ObserverBlock) {
            nearestLookingDirection = requestedState.getValue(ObserverBlock.FACING);
        } else if (block instanceof BarrelBlock
                || block instanceof CommandBlock
                || block instanceof DispenserBlock
                || block instanceof PistonBaseBlock) {
            nearestLookingDirection = requestedState.getValue(BlockStateProperties.FACING).getOpposite();
        } else if (block instanceof AmethystClusterBlock
                || block instanceof LightningRodBlock
                || block instanceof ShulkerBoxBlock
                || block instanceof EndRodBlock) {
            clickedFace = requestedState.getValue(BlockStateProperties.FACING);
        } else if (requestedState.hasProperty(BlockStateProperties.AXIS)) {
            Direction.Axis axis = requestedState.getValue(BlockStateProperties.AXIS);
            clickedFace = switch (axis) {
                case X -> Direction.EAST;
                case Y -> Direction.UP;
                case Z -> Direction.SOUTH;
            };
        } else if (block instanceof FenceGateBlock
                || block instanceof CampfireBlock
                || block instanceof BedBlock
                || block instanceof CalibratedSculkSensorBlock
                || block instanceof DecoratedPotBlock) {
            horizontalDirection = requestedState.getValue(BlockStateProperties.HORIZONTAL_FACING);
        } else if (requestedState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            horizontalDirection = requestedState.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
        }

        return new SyntheticBlockPlaceContext(
                level,
                player,
                hand,
                heldStack,
                pos,
                clickedFace,
                clickLocation,
                replaceClicked,
                horizontalDirection,
                nearestLookingDirection,
                nearestLookingVerticalDirection,
                nearestLookingDirections,
                rotation,
                secondaryUseActive
        );
    }

    @Override
    public BlockPos getClickedPos() {
        return this.targetPos != null ? this.targetPos : this.getHitResult().getBlockPos();
    }

    @Override
    public Direction getClickedFace() {
        return this.clickedFace != null ? this.clickedFace : this.getHitResult().getDirection();
    }

    @Override
    public Vec3 getClickLocation() {
        return this.clickLocation != null ? this.clickLocation : this.getHitResult().getLocation();
    }

    @Override
    public boolean replacingClickedOnBlock() {
        return this.initialized ? this.replaceClickedOverride : super.replacingClickedOnBlock();
    }

    @Override
    public boolean isSecondaryUseActive() {
        return this.initialized ? this.secondaryUseActive : super.isSecondaryUseActive();
    }

    @Override
    public Direction getHorizontalDirection() {
        return this.horizontalDirection != null ? this.horizontalDirection : super.getHorizontalDirection();
    }

    @Override
    public Direction getNearestLookingDirection() {
        return this.nearestLookingDirection != null ? this.nearestLookingDirection : super.getNearestLookingDirection();
    }

    @Override
    public Direction getNearestLookingVerticalDirection() {
        return this.nearestLookingVerticalDirection != null
                ? this.nearestLookingVerticalDirection
                : super.getNearestLookingVerticalDirection();
    }

    @Override
    public Direction[] getNearestLookingDirections() {
        return this.nearestLookingDirections != null
                ? this.nearestLookingDirections
                : super.getNearestLookingDirections();
    }

    @Override
    public float getRotation() {
        return this.initialized ? this.rotation : super.getRotation();
    }
}
