package pwt.litematica.printer.client.state;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.shapes.CollisionContext;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.scan.DirtyRegionTracker;
import pwt.litematica.printer.common.logic.OptimisticPlacementTrackerCore;
import pwt.litematica.printer.common.logic.OptimisticPlacementTrackerCore.CellPrediction;
import pwt.litematica.printer.common.logic.OptimisticPlacementTrackerCore.RollbackOp;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Client-side optimistic block prediction & rollback coordinator.
 * When {@code optimisticBlockPlacement} is enabled, renders predicted block states immediately
 * as placement packets are dispatched and restores the prior authoritative block state if the
 * server rejects or times out the request.
 */
public final class OptimisticBlockPlacementTracker {
    private static final long ORPHAN_TIMEOUT_MS = 6500L;
    private static final int OPTIMISTIC_SET_BLOCK_FLAGS =
            Block.UPDATE_CLIENTS
                    | Block.UPDATE_IMMEDIATE
                    | Block.UPDATE_KNOWN_SHAPE
                    | Block.UPDATE_SUPPRESS_DROPS
                    | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS
                    | Block.UPDATE_SKIP_ON_PLACE;

    private static final OptimisticBlockPlacementTracker INSTANCE = new OptimisticBlockPlacementTracker();

    private final OptimisticPlacementTrackerCore<BlockState> core = new OptimisticPlacementTrackerCore<>();

    private OptimisticBlockPlacementTracker() {
    }

    public static OptimisticBlockPlacementTracker get() {
        return INSTANCE;
    }

    public void predictSingle(
            Minecraft mc,
            int requestId,
            String itemId,
            WireBlockPos wirePos,
            WireBlockState wireState,
            long nowMs
    ) {
        if (!PrinterSettings.get().optimisticBlockPlacement()
                || mc == null
                || mc.level == null
                || mc.player == null
                || wirePos == null
                || wireState == null) {
            return;
        }
        predictEntries(mc, requestId, itemId, List.of(new PlaceEntry(wirePos, wireState)), nowMs);
    }

    public void predictBatch(
            Minecraft mc,
            int requestId,
            String itemId,
            List<PlaceEntry> entries,
            long nowMs
    ) {
        if (!PrinterSettings.get().optimisticBlockPlacement()
                || mc == null
                || mc.level == null
                || mc.player == null
                || entries == null
                || entries.isEmpty()) {
            return;
        }
        predictEntries(mc, requestId, itemId, entries, nowMs);
    }

    private void predictEntries(
            Minecraft mc,
            int requestId,
            String itemId,
            List<PlaceEntry> entries,
            long nowMs
    ) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) {
            return;
        }

        Optional<Item> itemOpt = ClientWireConverter.resolveItem(itemId);
        CollisionContext collisionContext = itemOpt.isPresent() && itemOpt.get() instanceof StandingAndWallBlockItem
                ? CollisionContext.empty()
                : CollisionContext.placementContext(player);

        List<List<CellPrediction<BlockState>>> entryPredictions = new ArrayList<>(entries.size());
        boolean anyApplied = false;

        for (PlaceEntry entry : entries) {
            WireBlockPos wirePos = entry.pos();
            BlockPos pos = new BlockPos(wirePos.x(), wirePos.y(), wirePos.z());
            if (!level.isInWorldBounds(pos) || !level.hasChunkAt(pos)) {
                entryPredictions.add(List.of());
                continue;
            }
            Optional<BlockState> stateOpt = ClientWireConverter.resolveBlockState(entry.targetState());
            if (stateOpt.isEmpty()) {
                entryPredictions.add(List.of());
                continue;
            }
            BlockState targetState = stateOpt.get();
            if (targetState.isAir() || !level.isUnobstructed(targetState, pos, collisionContext)) {
                entryPredictions.add(List.of());
                continue;
            }

            BlockState beforeState = level.getBlockState(pos);
            Block targetBlock = targetState.getBlock();
            List<CellPrediction<BlockState>> cellsForEntry = resolveCellsForEntry(
                    level, collisionContext, pos, wirePos, beforeState, targetBlock, targetState
            );
            if (cellsForEntry.isEmpty()) {
                entryPredictions.add(List.of());
                continue;
            }

            for (CellPrediction<BlockState> cell : cellsForEntry) {
                BlockPos cellPos = new BlockPos(cell.pos().x(), cell.pos().y(), cell.pos().z());
                level.setBlock(cellPos, cell.predictedState(), OPTIMISTIC_SET_BLOCK_FLAGS);
            }
            entryPredictions.add(cellsForEntry);
            anyApplied = true;
        }

        if (anyApplied) {
            core.recordPlacement(requestId, entryPredictions, nowMs);
        }
    }

    private static List<CellPrediction<BlockState>> resolveCellsForEntry(
            ClientLevel level,
            CollisionContext collisionContext,
            BlockPos pos,
            WireBlockPos wirePos,
            BlockState beforeState,
            Block targetBlock,
            BlockState targetState
    ) {
        if (targetBlock instanceof BedBlock && targetState.getValue(BedBlock.PART) == BedPart.FOOT) {
            BlockPos headPos = pos.relative(targetState.getValue(BedBlock.FACING));
            BlockState headState = targetState.setValue(BedBlock.PART, BedPart.HEAD);
            if (!isSecondaryCellValid(level, collisionContext, headPos, headState)) {
                return List.of();
            }
            return List.of(
                    new CellPrediction<>(wirePos, beforeState, targetState),
                    new CellPrediction<>(ClientWireConverter.toWireBlockPos(headPos), level.getBlockState(headPos), headState)
            );
        }

        if (targetBlock instanceof DoorBlock && targetState.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
            BlockPos upperPos = pos.above();
            BlockState upperState = targetState.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
            if (!isSecondaryCellValid(level, collisionContext, upperPos, upperState)) {
                return List.of();
            }
            return List.of(
                    new CellPrediction<>(wirePos, beforeState, targetState),
                    new CellPrediction<>(ClientWireConverter.toWireBlockPos(upperPos), level.getBlockState(upperPos), upperState)
            );
        }

        if (targetBlock instanceof DoublePlantBlock && targetState.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
            BlockPos upperPos = pos.above();
            if (!level.isInWorldBounds(upperPos) || !level.hasChunkAt(upperPos)) {
                return List.of();
            }
            BlockState upperBefore = level.getBlockState(upperPos);
            if (!upperBefore.isAir() && !upperBefore.canBeReplaced()) {
                return List.of();
            }
            BlockState upperState = DoublePlantBlock.copyWaterloggedFrom(
                    level,
                    upperPos,
                    targetState.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER)
            );
            if (!level.isUnobstructed(upperState, upperPos, collisionContext)) {
                return List.of();
            }
            return List.of(
                    new CellPrediction<>(wirePos, beforeState, targetState),
                    new CellPrediction<>(ClientWireConverter.toWireBlockPos(upperPos), upperBefore, upperState)
            );
        }

        if (beforeState.equals(targetState)) {
            return List.of();
        }
        return List.of(new CellPrediction<>(wirePos, beforeState, targetState));
    }

    private static boolean isSecondaryCellValid(
            ClientLevel level,
            CollisionContext collisionContext,
            BlockPos secondaryPos,
            BlockState secondaryState
    ) {
        if (!level.isInWorldBounds(secondaryPos) || !level.hasChunkAt(secondaryPos)) {
            return false;
        }
        BlockState secondaryBefore = level.getBlockState(secondaryPos);
        if (!secondaryBefore.isAir() && !secondaryBefore.canBeReplaced()) {
            return false;
        }
        return level.isUnobstructed(secondaryState, secondaryPos, collisionContext);
    }

    public void completeSingle(Minecraft mc, int requestId, boolean succeeded) {
        completeMask(mc, requestId, succeeded ? 1L : 0L);
    }

    public void completeMask(Minecraft mc, int requestId, long successMask) {
        applyRollbacks(mc, core.completeRequest(requestId, successMask));
    }

    public void rollbackRequest(Minecraft mc, int requestId) {
        applyRollbacks(mc, core.rollbackRequest(requestId));
    }

    public void rollbackEngineRequests(Minecraft mc) {
        applyRollbacks(mc, core.rollbackMatchingRequests(id -> id > 0));
    }

    public void onServerBlockUpdate(BlockPos pos, BlockState authoritativeState) {
        if (pos != null && authoritativeState != null) {
            core.onServerBlockUpdate(ClientWireConverter.toWireBlockPos(pos), authoritativeState);
        }
    }

    public void onServerChunkLoad(int chunkX, int chunkZ) {
        core.onServerChunkLoad(chunkX, chunkZ);
    }

    public boolean hasPendingAt(BlockPos pos) {
        return pos != null && core.hasPendingAt(ClientWireConverter.toWireBlockPos(pos));
    }

    public void onClientTick(Minecraft mc) {
        if (mc == null || mc.level == null) {
            core.clearWithoutRollback();
            return;
        }
        applyRollbacks(mc, core.pruneExpired(System.currentTimeMillis(), ORPHAN_TIMEOUT_MS));
    }

    public void clearWithoutRollback() {
        core.clearWithoutRollback();
    }

    private static void applyRollbacks(Minecraft mc, List<RollbackOp<BlockState>> rollbacks) {
        if (rollbacks.isEmpty() || mc == null || mc.level == null) {
            return;
        }
        ClientLevel level = mc.level;
        for (RollbackOp<BlockState> op : rollbacks) {
            BlockPos pos = new BlockPos(op.pos().x(), op.pos().y(), op.pos().z());
            if (level.isInWorldBounds(pos) && level.hasChunkAt(pos)) {
                if (!level.getBlockState(pos).equals(op.restoreState())) {
                    level.setBlock(pos, op.restoreState(), OPTIMISTIC_SET_BLOCK_FLAGS);
                }
                DirtyRegionTracker.get().markBlockDirty(pos);
            }
        }
    }
}
