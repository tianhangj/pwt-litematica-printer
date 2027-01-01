package pwt.litematica.printer.client.scan;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.core.BlockPos;
import pwt.litematica.printer.common.logic.ScanBox;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Tracks incremental block and chunk updates from the server using packed {@code long}
 * coordinates so mode scanners prioritize recently changed coordinates and their 6-neighbors
 * before sweeping with minimal allocations.
 */
public final class DirtyRegionTracker {
    private static final int MAX_DIRTY_POSITIONS = 4096;
    private static final int STALE_PRUNE_SIZE_THRESHOLD = 256;
    private static final double STALE_PRUNE_DIST_SQ = 64.0 * 64.0;
    private static final int[][] NEIGHBOR_OFFSETS = {
            {0, -1, 0},
            {0, 1, 0},
            {0, 0, -1},
            {0, 0, 1},
            {-1, 0, 0},
            {1, 0, 0}
    };
    private static final DirtyRegionTracker INSTANCE = new DirtyRegionTracker();

    private final LongLinkedOpenHashSet dirtyPositions = new LongLinkedOpenHashSet(512);
    private long[] drainScratch = new long[256];
    private final BlockPos.MutableBlockPos drainCursor = new BlockPos.MutableBlockPos();
    private volatile boolean chunkRescanRequested;

    private DirtyRegionTracker() {
    }

    public static DirtyRegionTracker get() {
        return INSTANCE;
    }

    public synchronized void markBlockDirty(BlockPos pos) {
        if (pos == null) {
            return;
        }
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        addBounded(BlockPos.asLong(x, y, z));
        for (int[] offset : NEIGHBOR_OFFSETS) {
            addBounded(BlockPos.asLong(x + offset[0], y + offset[1], z + offset[2]));
        }
    }

    public synchronized void markChunkDirty(int chunkX, int chunkZ) {
        chunkRescanRequested = true;
    }

    public synchronized boolean consumeChunkRescanRequested() {
        boolean requested = chunkRescanRequested;
        chunkRescanRequested = false;
        return requested;
    }

    public synchronized int drainDirtyWithin(List<ScanBox> activeBoxes, int limit, Consumer<BlockPos> consumer) {
        return drainDirtyWithin(activeBoxes, limit, pos -> true, pos -> {
            consumer.accept(pos);
            return true;
        });
    }

    /**
     * Drains up to {@code limit} dirty coordinates matching both {@code activeBoxes} and spherical
     * reach {@code effectiveReachSq} around {@code (eyeX, eyeY, eyeZ)}, pruning far-away stale entries
     * when the queue grows large, and passing a reusable mutable {@link BlockPos} to {@code visitor}.
     */
    public synchronized int drainDirtyWithin(
            List<ScanBox> activeBoxes,
            int limit,
            double eyeX,
            double eyeY,
            double eyeZ,
            double effectiveReachSq,
            Predicate<BlockPos> visitor
    ) {
        if (dirtyPositions.isEmpty() || activeBoxes.isEmpty() || limit <= 0) {
            return 0;
        }
        if (drainScratch.length < limit) {
            drainScratch = new long[limit];
        }
        boolean pruneFar = dirtyPositions.size() > STALE_PRUNE_SIZE_THRESHOLD;
        int count = 0;
        LongIterator it = dirtyPositions.iterator();
        while (it.hasNext() && count < limit) {
            long packed = it.nextLong();
            int x = BlockPos.getX(packed);
            int y = BlockPos.getY(packed);
            int z = BlockPos.getZ(packed);
            if (containsAny(activeBoxes, x, y, z)) {
                double dx = Math.max(Math.max(x - eyeX, eyeX - (x + 1.0)), 0.0);
                double dy = Math.max(Math.max(y - eyeY, eyeY - (y + 1.0)), 0.0);
                double dz = Math.max(Math.max(z - eyeZ, eyeZ - (z + 1.0)), 0.0);
                if (dx * dx + dy * dy + dz * dz < effectiveReachSq) {
                    drainScratch[count++] = packed;
                    it.remove();
                }
            } else if (pruneFar) {
                double dx = (x + 0.5) - eyeX;
                double dy = (y + 0.5) - eyeY;
                double dz = (z + 0.5) - eyeZ;
                if (dx * dx + dy * dy + dz * dz > STALE_PRUNE_DIST_SQ) {
                    it.remove();
                }
            }
        }
        return yieldDrained(count, visitor);
    }

    /**
     * Drains up to {@code limit} dirty coordinates matching both {@code activeBoxes} and {@code filter},
     * stopping early without discarding remaining dirty positions if {@code visitor} returns {@code false}.
     */
    public synchronized int drainDirtyWithin(
            List<ScanBox> activeBoxes,
            int limit,
            Predicate<BlockPos> filter,
            Predicate<BlockPos> visitor
    ) {
        if (dirtyPositions.isEmpty() || activeBoxes.isEmpty() || limit <= 0) {
            return 0;
        }
        if (drainScratch.length < limit) {
            drainScratch = new long[limit];
        }
        int count = 0;
        LongIterator it = dirtyPositions.iterator();
        while (it.hasNext() && count < limit) {
            long packed = it.nextLong();
            int x = BlockPos.getX(packed);
            int y = BlockPos.getY(packed);
            int z = BlockPos.getZ(packed);
            if (containsAny(activeBoxes, x, y, z)) {
                drainCursor.set(x, y, z);
                if (filter.test(drainCursor)) {
                    drainScratch[count++] = packed;
                    it.remove();
                }
            }
        }
        return yieldDrained(count, visitor);
    }

    private int yieldDrained(int count, Predicate<BlockPos> visitor) {
        int yielded = 0;
        for (int i = 0; i < count; i++) {
            long packed = drainScratch[i];
            drainCursor.set(BlockPos.getX(packed), BlockPos.getY(packed), BlockPos.getZ(packed));
            yielded++;
            if (!visitor.test(drainCursor)) {
                // Re-queue unvisited positions so they are not silently lost when the caller stops early.
                for (int j = i + 1; j < count; j++) {
                    addBounded(drainScratch[j]);
                }
                break;
            }
        }
        return yielded;
    }

    public synchronized void clear() {
        dirtyPositions.clear();
        chunkRescanRequested = false;
    }

    private void addBounded(long packedPos) {
        if (dirtyPositions.contains(packedPos)) {
            return;
        }
        if (dirtyPositions.size() >= MAX_DIRTY_POSITIONS) {
            dirtyPositions.removeFirstLong();
        }
        dirtyPositions.add(packedPos);
    }

    private static boolean containsAny(List<ScanBox> boxes, int x, int y, int z) {
        for (int i = 0, n = boxes.size(); i < n; i++) {
            if (boxes.get(i).contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }
}
