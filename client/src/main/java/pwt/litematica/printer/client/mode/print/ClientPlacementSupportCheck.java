package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.PlaceOnWaterBlockItem;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SeagrassBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.material.FluidState;

/**
 * Client-side pre-placement validation matching server {@code VerifiedPlaceExecutor} /
 * {@code BlockStateSanitizer} survival and attachment checks (top, bottom, and side faces)
 * so unsupported blocks (such as hanging lanterns without a supporting block above) are not attempted.
 */
public final class ClientPlacementSupportCheck {
    private ClientPlacementSupportCheck() {
    }

    public static boolean canPlace(ClientLevel level, BlockPos pos, BlockState placementState, Item placementItem) {
        if (level == null || pos == null || placementState == null || !level.isInWorldBounds(pos)) {
            return false;
        }
        Block block = placementState.getBlock();

        if (placementItem instanceof PlaceOnWaterBlockItem) {
            BlockPos below = pos.below();
            if (!level.isInWorldBounds(below)) {
                return false;
            }
            FluidState posFluid = level.getFluidState(pos);
            FluidState belowFluid = level.getFluidState(below);
            if (!posFluid.isEmpty() || !belowFluid.is(FluidTags.WATER) || !belowFluid.isSource()) {
                return false;
            }
        }

        if (block instanceof ScaffoldingBlock) {
            if (ScaffoldingBlock.getDistance(level, pos) >= ScaffoldingBlock.STABILITY_MAX_DISTANCE) {
                return false;
            }
        } else if (!placementState.canSurvive(level, pos)) {
            return false;
        }

        if (block instanceof WallHangingSignBlock whs && !whs.canPlace(placementState, level, pos)) {
            return false;
        }

        if (block instanceof WallSkullBlock) {
            Direction attachDir = placementState.getValue(WallSkullBlock.FACING).getOpposite();
            BlockPos attachPos = pos.relative(attachDir);
            if (!level.isInWorldBounds(attachPos) || level.getBlockState(attachPos).canBeReplaced()) {
                return false;
            }
        }

        if (block instanceof VineBlock vine && !canSupportAllRequestedVineFaces(level, pos, vine, placementState)) {
            return false;
        }

        if (block instanceof SeagrassBlock || block instanceof KelpBlock) {
            FluidState fluid = level.getFluidState(pos);
            if (!fluid.is(FluidTags.WATER) || !fluid.isSource()) {
                return false;
            }
        }

        if (block instanceof BedBlock) {
            BlockPos headPos = pos.relative(placementState.getValue(BedBlock.FACING));
            if (!level.isInWorldBounds(headPos)
                    || !level.getWorldBorder().isWithinBounds(headPos)
                    || !level.getBlockState(headPos).canBeReplaced()) {
                return false;
            }
        } else if (block instanceof DoorBlock || block instanceof DoublePlantBlock) {
            BlockPos abovePos = pos.above();
            if (abovePos.getY() > level.getMaxY() || !level.getBlockState(abovePos).canBeReplaced()) {
                return false;
            }
            if (block instanceof TallSeagrassBlock) {
                FluidState aboveFluid = level.getFluidState(abovePos);
                if (!aboveFluid.is(FluidTags.WATER) || !aboveFluid.isSource()) {
                    return false;
                }
            }
        }

        return true;
    }

    private static boolean canSupportAllRequestedVineFaces(
            ClientLevel level,
            BlockPos pos,
            VineBlock vine,
            BlockState placementState
    ) {
        boolean hasAnyFace = false;
        for (Direction dir : VineBlock.PROPERTY_BY_DIRECTION.keySet()) {
            BooleanProperty prop = VineBlock.getPropertyForFace(dir);
            if (placementState.getValue(prop)) {
                hasAnyFace = true;
                if (!canSupportVineFace(level, pos, vine, dir)) {
                    return false;
                }
            }
        }
        return hasAnyFace;
    }

    private static boolean canSupportVineFace(ClientLevel level, BlockPos pos, VineBlock vine, Direction dir) {
        if (dir == Direction.DOWN) {
            return false;
        }
        BlockPos neighborPos = pos.relative(dir);
        if (!level.isInWorldBounds(neighborPos)) {
            return false;
        }
        if (VineBlock.isAcceptableNeighbour(level, neighborPos, dir)) {
            return true;
        }
        if (dir.getAxis().isVertical()) {
            return false;
        }
        BlockPos abovePos = pos.above();
        if (!level.isInWorldBounds(abovePos)) {
            return false;
        }
        BlockState aboveState = level.getBlockState(abovePos);
        return aboveState.is(vine) && aboveState.getValue(VineBlock.getPropertyForFace(dir));
    }
}
