package pwt.litematica.printer.client.state;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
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
 * When {@code optimisticBlockPlacement} is enabled, applies predicted placements globally
 * on the client level (matching vanilla {@code Block.UPDATE_ALL_IMMEDIATE} placement and
 * refreshing Litematica schematic chunks immediately), and restores the prior authoritative
 * block state if the server rejects or times out the request.
 */
public final class OptimisticBlockPlacementTracker {
    private static final long ORPHAN_TIMEOUT_MS = 6500L;
    private static final int OPTIMISTIC_SET_BLOCK_FLAGS = Block.UPDATE_ALL_IMMEDIATE;
    private static final int OPTIMISTIC_STAGE_FLAGS =
            Block.UPDATE_CLIENTS | Block.UPDATE_IMMEDIATE | Block.UPDATE_KNOWN_SHAPE;

    private static final OptimisticBlockPlacementTracker INSTANCE = new OptimisticBlockPlacementTracker();

    private final OptimisticPlacementTrackerCore<BlockState> core = new OptimisticPlacementTrackerCore<>();
    private @Nullable ClientLevel cachedViewLevel;
    private @Nullable ConfirmedClientLevelView cachedView;

    private OptimisticBlockPlacementTracker() {
    }

    public static OptimisticBlockPlacementTracker get() {
        return INSTANCE;
    }

    public boolean hasPending() {
        return core.hasPending();
    }

    /**
     * Returns the last server-confirmed {@link BlockState} at {@code pos}, ignoring any
     * unconfirmed optimistic client prediction currently rendered in {@code level}.
     */
    public BlockState getConfirmedBlockState(ClientLevel level, BlockPos pos) {
        if (core.hasPendingCells()) {
            BlockState confirmed = core.getConfirmedState(pos.getX(), pos.getY(), pos.getZ());
            if (confirmed != null) {
                return confirmed;
            }
        }
        return level.getBlockState(pos);
    }

    public FluidState getConfirmedFluidState(ClientLevel level, BlockPos pos) {
        return getConfirmedBlockState(level, pos).getFluidState();
    }

    /**
     * Returns a {@link LevelReader} backed by server-confirmed block states (or {@code level}
     * directly when no optimistic predictions are pending).
     */
    public LevelReader confirmedLevelView(ClientLevel level) {
        if (!core.hasPendingCells()) {
            return level;
        }
        ConfirmedClientLevelView view = this.cachedView;
        if (view != null && this.cachedViewLevel == level) {
            return view;
        }
        view = new ConfirmedClientLevelView(level, this);
        this.cachedViewLevel = level;
        this.cachedView = view;
        return view;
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
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        LongOpenHashSet touchedChunks = new LongOpenHashSet(4);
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

            if (cellsForEntry.size() == 1) {
                CellPrediction<BlockState> cell = cellsForEntry.get(0);
                BlockPos cellPos = new BlockPos(cell.pos().x(), cell.pos().y(), cell.pos().z());
                level.setBlock(cellPos, cell.predictedState(), OPTIMISTIC_SET_BLOCK_FLAGS);
                recordSchematicTouch(platform, cellPos, touchedChunks);
            } else {
                for (CellPrediction<BlockState> cell : cellsForEntry) {
                    BlockPos cellPos = new BlockPos(cell.pos().x(), cell.pos().y(), cell.pos().z());
                    level.setBlock(cellPos, cell.predictedState(), OPTIMISTIC_STAGE_FLAGS);
                }
                for (CellPrediction<BlockState> cell : cellsForEntry) {
                    BlockPos cellPos = new BlockPos(cell.pos().x(), cell.pos().y(), cell.pos().z());
                    level.updateNeighborsAt(cellPos, cell.beforeState().getBlock());
                    cell.predictedState().updateNeighbourShapes(level, cellPos, OPTIMISTIC_SET_BLOCK_FLAGS);
                    recordSchematicTouch(platform, cellPos, touchedChunks);
                }
            }
            entryPredictions.add(cellsForEntry);
            anyApplied = true;
        }

        if (anyApplied) {
            core.recordPlacement(requestId, entryPredictions, nowMs);
            flushSchematicChunkUpdates(platform, touchedChunks);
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
        if (pos != null && authoritativeState != null && core.hasPendingCells()) {
            core.onServerBlockUpdate(pos.getX(), pos.getY(), pos.getZ(), authoritativeState);
        }
    }

    public void onServerChunkLoad(int chunkX, int chunkZ) {
        core.onServerChunkLoad(chunkX, chunkZ);
    }

    public boolean hasPendingAt(BlockPos pos) {
        return pos != null && core.hasPendingAt(pos.getX(), pos.getY(), pos.getZ());
    }

    public void onClientTick(Minecraft mc) {
        if (mc == null || mc.level == null) {
            clearWithoutRollback();
            return;
        }
        if (core.hasPending()) {
            applyRollbacks(mc, core.pruneExpired(System.currentTimeMillis(), ORPHAN_TIMEOUT_MS));
        }
    }

    public void clearWithoutRollback() {
        core.clearWithoutRollback();
        cachedViewLevel = null;
        cachedView = null;
    }

    private record AppliedRollback(BlockPos pos, BlockState previousState, BlockState restoreState) {
    }

    private static void applyRollbacks(Minecraft mc, List<RollbackOp<BlockState>> rollbacks) {
        if (rollbacks.isEmpty() || mc == null || mc.level == null) {
            return;
        }
        ClientLevel level = mc.level;
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        LongOpenHashSet touchedChunks = new LongOpenHashSet(4);
        List<AppliedRollback> toRestore = new ArrayList<>(rollbacks.size());

        for (RollbackOp<BlockState> op : rollbacks) {
            BlockPos pos = new BlockPos(op.pos().x(), op.pos().y(), op.pos().z());
            if (level.isInWorldBounds(pos) && level.hasChunkAt(pos)) {
                BlockState current = level.getBlockState(pos);
                if (!current.equals(op.restoreState())) {
                    toRestore.add(new AppliedRollback(pos, current, op.restoreState()));
                }
                recordSchematicTouch(platform, pos, touchedChunks);
                DirtyRegionTracker.get().markBlockDirty(pos);
            }
        }

        if (toRestore.size() == 1) {
            AppliedRollback item = toRestore.get(0);
            level.setBlock(item.pos(), item.restoreState(), OPTIMISTIC_SET_BLOCK_FLAGS);
        } else if (toRestore.size() > 1) {
            for (AppliedRollback item : toRestore) {
                level.setBlock(item.pos(), item.restoreState(), OPTIMISTIC_STAGE_FLAGS);
            }
            for (AppliedRollback item : toRestore) {
                level.updateNeighborsAt(item.pos(), item.previousState().getBlock());
                item.restoreState().updateNeighbourShapes(level, item.pos(), OPTIMISTIC_SET_BLOCK_FLAGS);
            }
        }

        flushSchematicChunkUpdates(platform, touchedChunks);
    }

    private static void recordSchematicTouch(ClientPlatformAdapter platform, BlockPos pos, LongOpenHashSet touchedChunks) {
        platform.notifySchematicVerifierBlockChange(pos);
        touchedChunks.add(packChunkKey(pos.getX() >> 4, pos.getZ() >> 4));
    }

    private static void flushSchematicChunkUpdates(ClientPlatformAdapter platform, LongOpenHashSet touchedChunks) {
        LongIterator it = touchedChunks.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            platform.notifySchematicChunkRenderUpdate((int) key, (int) (key >>> 32));
        }
    }

    private static long packChunkKey(int chunkX, int chunkZ) {
        return (chunkX & 0xFFFFFFFFL) | ((chunkZ & 0xFFFFFFFFL) << 32);
    }
}
