package pwt.litematica.printer.server.executor;

import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PlaceOnWaterBlockItem;
import net.minecraft.world.item.ScaffoldingBlockItem;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Stateless server-verified block placement engine for Minecraft 26.1.2.
 * Handles single and ordered-batch placements, multi-block pairs, 8-family multi-item
 * stacking, strict survival/collision patches, and sign GUI suppression.
 */
public final class VerifiedPlaceExecutor {
    public record MultiPlaceResult(long successMask, byte[] failReasons) {
    }

    private VerifiedPlaceExecutor() {
    }

    public static PlaceStatus executeSingle(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            byte hotbarSlot,
            String itemId,
            String blockId,
            WireBlockState wireState,
            WireBlockPos wirePos,
            byte flags,
            boolean alreadyCheckedPlayerAndBudget
    ) {
        if (!alreadyCheckedPlayerAndBudget) {
            ServerSecurityGuard.PreCheckResult playerCheck = securityGuard.checkPlayerAndBudget(player, 1, false);
            if (playerCheck != ServerSecurityGuard.PreCheckResult.OK) {
                return toPlaceStatus(playerCheck);
            }
        }
        return executeEntry(server, player, securityGuard, hotbarSlot, itemId, null, blockId, wireState, null, wirePos, flags, true);
    }

    public static MultiPlaceResult executeBatch(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            byte hotbarSlot,
            String itemId,
            List<PlaceEntry> entries,
            boolean alreadyCheckedPlayerAndBudget
    ) {
        byte[] reasons = new byte[entries.size()];
        if (!alreadyCheckedPlayerAndBudget) {
            ServerSecurityGuard.PreCheckResult playerCheck = securityGuard.checkPlayerAndBudget(player, entries.size(), false);
            if (playerCheck != ServerSecurityGuard.PreCheckResult.OK) {
                Arrays.fill(reasons, toPlaceStatus(playerCheck).wireId());
                return new MultiPlaceResult(0L, reasons);
            }
        }
        if (!ServerWireConverter.isValidHotbarSlot(hotbarSlot)) {
            Arrays.fill(reasons, PlaceStatus.ITEM_MISMATCH.wireId());
            return new MultiPlaceResult(0L, reasons);
        }
        Optional<Item> itemOpt = ServerWireConverter.resolveItem(itemId);
        if (itemOpt.isEmpty()) {
            Arrays.fill(reasons, PlaceStatus.UNKNOWN_ITEM.wireId());
            return new MultiPlaceResult(0L, reasons);
        }
        Item resolvedItem = itemOpt.get();

        // Batch-local pure WireBlockState -> BlockStateResolution cache (never caches world/survival/permission checks).
        WireBlockState prevWireState = null;
        ServerWireConverter.BlockStateResolution prevResolution = null;
        Map<WireBlockState, ServerWireConverter.BlockStateResolution> stateCache = null;

        long mask = 0L;
        boolean anyFailed = false;
        for (int i = 0; i < entries.size(); i++) {
            PlaceEntry entry = entries.get(i);
            WireBlockState wireState = entry.targetState();
            ServerWireConverter.BlockStateResolution stateRes;
            if (wireState.equals(prevWireState)) {
                stateRes = prevResolution;
            } else if (stateCache != null) {
                stateRes = stateCache.computeIfAbsent(wireState, ServerWireConverter::resolveBlockState);
                prevWireState = wireState;
                prevResolution = stateRes;
            } else {
                stateRes = ServerWireConverter.resolveBlockState(wireState);
                if (prevWireState != null) {
                    stateCache = new HashMap<>(8);
                    stateCache.put(prevWireState, prevResolution);
                    stateCache.put(wireState, stateRes);
                }
                prevWireState = wireState;
                prevResolution = stateRes;
            }
            PlaceStatus status = executeEntry(
                    server,
                    player,
                    securityGuard,
                    hotbarSlot,
                    itemId,
                    resolvedItem,
                    wireState.blockId(),
                    wireState,
                    stateRes,
                    entry.pos(),
                    (byte) 0,
                    false
            );
            reasons[i] = status.wireId();
            if (status == PlaceStatus.SUCCESS) {
                mask |= (1L << i);
            } else {
                anyFailed = true;
            }
        }
        if (mask != 0L) {
            player.getInventory().setChanged();
            player.inventoryMenu.broadcastChanges();
        }
        return new MultiPlaceResult(mask, anyFailed ? reasons : new byte[0]);
    }

    private static PlaceStatus executeEntry(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            byte hotbarSlot,
            String itemId,
            @Nullable Item preResolvedItem,
            String blockId,
            WireBlockState wireState,
            @Nullable ServerWireConverter.BlockStateResolution preResolvedState,
            WireBlockPos wirePos,
            byte flags,
            boolean broadcastInventory
    ) {
        boolean useOffhand = (flags & PrinterConstants.PLACE_FLAG_USE_OFFHAND) != 0;
        if (!useOffhand && !ServerWireConverter.isValidHotbarSlot(hotbarSlot)) {
            return PlaceStatus.ITEM_MISMATCH;
        }
        if (!wireState.blockId().equals(blockId)) {
            return PlaceStatus.INVALID_STATE;
        }

        Item item = preResolvedItem;
        if (item == null) {
            Optional<Item> itemOpt = ServerWireConverter.resolveItem(itemId);
            if (itemOpt.isEmpty()) {
                return PlaceStatus.UNKNOWN_ITEM;
            }
            item = itemOpt.get();
        }

        ServerWireConverter.BlockStateResolution stateRes = preResolvedState != null
                ? preResolvedState
                : ServerWireConverter.resolveBlockState(wireState);
        if (stateRes instanceof ServerWireConverter.BlockStateResolution.UnknownBlock) {
            return PlaceStatus.UNKNOWN_BLOCK;
        }
        if (stateRes instanceof ServerWireConverter.BlockStateResolution.InvalidState) {
            return PlaceStatus.INVALID_STATE;
        }
        BlockState requestedState = ((ServerWireConverter.BlockStateResolution.Resolved) stateRes).state();
        Block targetBlock = requestedState.getBlock();

        ServerLevel level = player.level();
        BlockPos pos = ServerWireConverter.toBlockPos(wirePos);
        ServerSecurityGuard.PreCheckResult posCheck = securityGuard.checkWorldPos(server, player, level, pos);
        if (posCheck != ServerSecurityGuard.PreCheckResult.OK) {
            return toPlaceStatus(posCheck);
        }

        if (!targetBlock.isEnabled(level.enabledFeatures())) {
            return PlaceStatus.UNSUPPORTED_OPERATION;
        }
        if (targetBlock instanceof GameMasterBlock && !player.canUseGameMasterBlocks()) {
            return PlaceStatus.NO_PERMISSION;
        }

        Inventory inv = player.getInventory();
        int targetSlot = useOffhand ? PrinterConstants.OFFHAND_SLOT : hotbarSlot;
        ItemStack heldStack = inv.getItem(targetSlot);
        if (heldStack.isEmpty() || !heldStack.is(item)) {
            return PlaceStatus.ITEM_MISMATCH;
        }
        if (!BlockStateSanitizer.isValidItemForBlock(item, targetBlock)) {
            return PlaceStatus.ITEM_MISMATCH;
        }

        InteractionHand hand = useOffhand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        BlockState currentState = level.getBlockState(pos);
        BlockPlaceContext placeContext = createSyntheticContext(level, player, heldStack, pos, hand);
        boolean stackableSameBlock = currentState.is(targetBlock) && MultiItemStackingHelper.isMultiItemBlock(targetBlock);
        if (!stackableSameBlock) {
            if (!currentState.canBeReplaced(placeContext)) {
                return PlaceStatus.NOT_REPLACEABLE;
            }
            if (item instanceof PlaceOnWaterBlockItem) {
                if (!level.getFluidState(pos).isEmpty() || !level.getFluidState(pos.below()).isSourceOfType(Fluids.WATER)) {
                    return PlaceStatus.CANNOT_SURVIVE;
                }
            }
        }

        BlockStateSanitizer.SanitizeResult sanitizeResult = BlockStateSanitizer.resolveForPlacement(
                level, player, hand, heldStack, pos, currentState, requestedState
        );
        if (!sanitizeResult.valid() || sanitizeResult.sanitizedState() == null) {
            return sanitizeResult.failStatus() != null ? sanitizeResult.failStatus() : PlaceStatus.INVALID_STATE;
        }
        BlockState sanitizedTarget = sanitizeResult.sanitizedState();

        MultiItemStackingHelper.StackingPlan plan = MultiItemStackingHelper.compute(currentState, sanitizedTarget);
        if (!plan.valid()) {
            return plan.failStatus();
        }
        BlockState finalState = plan.finalState();
        Block finalBlock = finalState.getBlock();

        if (!player.hasInfiniteMaterials() && heldStack.getCount() < plan.delta()) {
            return PlaceStatus.INSUFFICIENT_ITEMS;
        }

        PlaceStatus survivalAndPairStatus = checkSurvivalAndMultiBlockSpace(
                server, player, securityGuard, level, pos, item, finalState, placeContext
        );
        if (survivalAndPairStatus != PlaceStatus.SUCCESS) {
            return survivalAndPairStatus;
        }

        CollisionContext collisionContext = item instanceof StandingAndWallBlockItem
                ? CollisionContext.empty()
                : CollisionContext.placementContext(player);
        if (!level.isUnobstructed(finalState, pos, collisionContext)) {
            return PlaceStatus.OBSTRUCTED;
        }
        if (finalBlock instanceof BedBlock) {
            BlockPos headPos = pos.relative(finalState.getValue(BedBlock.FACING));
            if (!level.isUnobstructed(finalState.setValue(BedBlock.PART, BedPart.HEAD), headPos, collisionContext)) {
                return PlaceStatus.OBSTRUCTED;
            }
        } else if (finalBlock instanceof DoorBlock) {
            if (!level.isUnobstructed(finalState.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), pos.above(), collisionContext)) {
                return PlaceStatus.OBSTRUCTED;
            }
        }

        boolean placed = performAtomicWorldPlacement(level, pos, finalState);
        if (!placed) {
            return PlaceStatus.UNSUPPORTED_OPERATION;
        }

        BlockState placedState = level.getBlockState(pos);
        if (placedState.is(finalBlock)) {
            BlockItem.updateCustomBlockEntityTag(level, player, pos, heldStack);
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) {
                be.applyComponentsFromItemStack(heldStack);
                be.setChanged();
            }
            if (!(finalBlock instanceof BedBlock) && !(finalBlock instanceof DoorBlock) && !(finalBlock instanceof DoublePlantBlock)) {
                placedState.getBlock().setPlacedBy(level, pos, placedState, player, heldStack);
            }
            CriteriaTriggers.PLACED_BLOCK.trigger(player, pos, heldStack);
        }

        SoundType soundType = placedState.getSoundType();
        level.playSound(
                player,
                pos,
                soundType.getPlaceSound(),
                SoundSource.BLOCKS,
                (soundType.getVolume() + 1.0F) / 2.0F,
                soundType.getPitch() * 0.8F
        );
        level.gameEvent(GameEvent.BLOCK_PLACE, pos, GameEvent.Context.of(player, placedState));

        if (!player.hasInfiniteMaterials()) {
            if (item instanceof SolidBucketItem) {
                inv.setItem(targetSlot, BucketItem.getEmptySuccessItem(heldStack, player));
            } else {
                heldStack.shrink(plan.delta());
                if (heldStack.isEmpty()) {
                    inv.setItem(targetSlot, ItemStack.EMPTY);
                }
            }
        }
        if (broadcastInventory) {
            inv.setChanged();
            player.inventoryMenu.broadcastChanges();
        }
        return PlaceStatus.SUCCESS;
    }

    private static PlaceStatus checkSurvivalAndMultiBlockSpace(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            ServerLevel level,
            BlockPos pos,
            Item item,
            BlockState finalState,
            BlockPlaceContext placeContext
    ) {
        Block block = finalState.getBlock();
        if (item instanceof ScaffoldingBlockItem) {
            if (ScaffoldingBlock.getDistance(level, pos) >= ScaffoldingBlock.STABILITY_MAX_DISTANCE) {
                return PlaceStatus.CANNOT_SURVIVE;
            }
        } else if (!finalState.canSurvive(level, pos)) {
            return PlaceStatus.CANNOT_SURVIVE;
        }

        if (block instanceof WallHangingSignBlock whs && !whs.canPlace(finalState, level, pos)) {
            return PlaceStatus.CANNOT_SURVIVE;
        }

        if (block instanceof WallSkullBlock) {
            Direction attachDir = finalState.getValue(WallSkullBlock.FACING).getOpposite();
            if (level.getBlockState(pos.relative(attachDir)).canBeReplaced(placeContext)) {
                return PlaceStatus.CANNOT_SURVIVE;
            }
        }

        if (block instanceof BedBlock) {
            BlockPos headPos = pos.relative(finalState.getValue(BedBlock.FACING));
            ServerSecurityGuard.PreCheckResult headCheck = securityGuard.checkWorldPos(server, player, level, headPos);
            if (headCheck != ServerSecurityGuard.PreCheckResult.OK) {
                return toPlaceStatus(headCheck);
            }
            if (!level.getBlockState(headPos).canBeReplaced(placeContext)) {
                return PlaceStatus.NOT_REPLACEABLE;
            }
        } else if (block instanceof DoorBlock || block instanceof DoublePlantBlock) {
            BlockPos abovePos = pos.above();
            if (abovePos.getY() > level.getMaxY()) {
                return PlaceStatus.OUT_OF_BOUNDS;
            }
            ServerSecurityGuard.PreCheckResult aboveCheck = securityGuard.checkWorldPos(server, player, level, abovePos);
            if (aboveCheck != ServerSecurityGuard.PreCheckResult.OK) {
                return toPlaceStatus(aboveCheck);
            }
            if (!level.getBlockState(abovePos).canBeReplaced(placeContext)) {
                return PlaceStatus.NOT_REPLACEABLE;
            }
            if (block instanceof TallSeagrassBlock) {
                var aboveFluid = level.getFluidState(abovePos);
                if (!aboveFluid.is(FluidTags.WATER) || !aboveFluid.isFull()) {
                    return PlaceStatus.CANNOT_SURVIVE;
                }
            }
        }

        return PlaceStatus.SUCCESS;
    }

    private static boolean performAtomicWorldPlacement(ServerLevel level, BlockPos pos, BlockState finalState) {
        Block block = finalState.getBlock();
        if (block instanceof BedBlock) {
            BlockPos headPos = pos.relative(finalState.getValue(BedBlock.FACING));
            if (!level.setBlock(pos, finalState, 26)) {
                return false;
            }
            level.setBlock(headPos, finalState.setValue(BedBlock.PART, BedPart.HEAD), Block.UPDATE_ALL);
            level.updateNeighborsAt(pos, Blocks.AIR);
            finalState.updateNeighbourShapes(level, pos, Block.UPDATE_ALL);
            return true;
        }
        if (block instanceof DoorBlock) {
            if (!level.setBlock(pos, finalState, Block.UPDATE_ALL_IMMEDIATE)) {
                return false;
            }
            level.setBlock(pos.above(), finalState.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), Block.UPDATE_ALL);
            return true;
        }
        if (block instanceof DoublePlantBlock) {
            if (!level.setBlock(pos, finalState, Block.UPDATE_ALL_IMMEDIATE)) {
                return false;
            }
            BlockPos abovePos = pos.above();
            BlockState upper = DoublePlantBlock.copyWaterloggedFrom(
                    level,
                    abovePos,
                    finalState.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER)
            );
            level.setBlock(abovePos, upper, Block.UPDATE_ALL);
            return true;
        }
        return level.setBlock(pos, finalState, Block.UPDATE_ALL_IMMEDIATE);
    }

    private static BlockPlaceContext createSyntheticContext(
            ServerLevel level,
            ServerPlayer player,
            ItemStack heldStack,
            BlockPos pos,
            InteractionHand hand
    ) {
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        return new BlockPlaceContext(player, hand, heldStack, hit);
    }

    public static PlaceStatus toPlaceStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> PlaceStatus.SUCCESS;
            case NO_PERMISSION -> PlaceStatus.NO_PERMISSION;
            case PLAYER_INVALID -> PlaceStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> PlaceStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> PlaceStatus.RATE_LIMITED;
            case OUT_OF_RANGE -> PlaceStatus.OUT_OF_RANGE;
            case OUT_OF_BOUNDS -> PlaceStatus.OUT_OF_BOUNDS;
            case PROTECTED -> PlaceStatus.PROTECTED;
        };
    }
}
