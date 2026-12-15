package pwt.litematica.printer.client.scan;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import pwt.litematica.printer.common.logic.ScanBox;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;

/**
 * Tracks incremental block and chunk updates from the server so mode scanners
 * prioritize recently changed coordinates and their 6-neighbors before sweeping.
 */
public final class DirtyRegionTracker {
    private static final int MAX_DIRTY_POSITIONS = 4096;
    private static final DirtyRegionTracker INSTANCE = new DirtyRegionTracker();

    private final LinkedHashSet<BlockPos> dirtyPositions = new LinkedHashSet<>(512);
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
        addBounded(pos.immutable());
        for (Direction dir : Direction.values()) {
            addBounded(pos.relative(dir).immutable());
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
     * Drains up to {@code limit} dirty coordinates matching both {@code activeBoxes} and {@code filter},
     * stopping early without discarding remaining dirty positions if {@code visitor} returns {@code false}.
     */
    public synchronized int drainDirtyWithin(
            List<ScanBox> activeBoxes,
            int limit,
            java.util.function.Predicate<BlockPos> filter,
            java.util.function.Predicate<BlockPos> visitor
    ) {
        if (dirtyPositions.isEmpty() || activeBoxes.isEmpty() || limit <= 0) {
            return 0;
        }
        int yielded = 0;
        List<BlockPos> toConsume = new ArrayList<>(Math.min(limit, dirtyPositions.size()));
        Iterator<BlockPos> it = dirtyPositions.iterator();
        while (it.hasNext() && toConsume.size() < limit) {
            BlockPos pos = it.next();
            if (containsAny(activeBoxes, pos) && filter.test(pos)) {
                toConsume.add(pos);
                it.remove();
            }
        }
        for (int i = 0; i < toConsume.size(); i++) {
            BlockPos pos = toConsume.get(i);
            yielded++;
            if (!visitor.test(pos)) {
                // Re-queue unvisited positions so they are not silently lost when the caller stops early.
                for (int j = i + 1; j < toConsume.size(); j++) {
                    addBounded(toConsume.get(j));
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

    private void addBounded(BlockPos immutablePos) {
        if (dirtyPositions.size() >= MAX_DIRTY_POSITIONS) {
            Iterator<BlockPos> oldest = dirtyPositions.iterator();
            if (oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
        dirtyPositions.add(immutablePos);
    }

    private static boolean containsAny(List<ScanBox> boxes, BlockPos pos) {
        for (ScanBox box : boxes) {
            if (box.contains(pos.getX(), pos.getY(), pos.getZ())) {
                return true;
            }
        }
        return false;
    }
}
