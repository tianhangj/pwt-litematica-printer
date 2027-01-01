package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Pure support-slot dependency calculator for floating candles.
 *
 * <p>A floating candle at {@code (x, y, z)} only requires its immediate temporary support slot
 * {@code (x, y - 1, z)} to remain free/replaceable until the candle is placed. Therefore:
 * <ul>
 *   <li>Contiguous vertical floating-candle chains {@code (x, y, z), (x, y-1, z), ...} still execute
 *       strictly top-down because each lower candle occupies the support slot of the candle directly above it.</li>
 *   <li>Non-adjacent floating candles in the same {@code (x, z)} column (separated by at least one block)
 *       have disjoint support slots and can be placed concurrently in the same batch.</li>
 *   <li>Unrelated blocks strictly below {@code y - 1} are not blocked unless their multi-block footprint
 *       (e.g., upper half of a door/tall plant or head of a bed) intrudes into a candle's support slot.</li>
 * </ul>
 */
public final class FloatingCandleColumnPolicy {
    private final int[] xs;
    private final int[] ys;
    private final int[] zs;
    private final boolean[] occupied;
    private final int mask;
    private final boolean empty;

    public FloatingCandleColumnPolicy(Collection<WireBlockPos> incompleteFloatingCandles) {
        if (incompleteFloatingCandles == null || incompleteFloatingCandles.isEmpty()) {
            this.xs = new int[0];
            this.ys = new int[0];
            this.zs = new int[0];
            this.occupied = new boolean[0];
            this.mask = 0;
            this.empty = true;
            return;
        }
        int capacity = Integer.highestOneBit(Math.max(8, incompleteFloatingCandles.size() * 2 - 1)) << 1;
        this.xs = new int[capacity];
        this.ys = new int[capacity];
        this.zs = new int[capacity];
        this.occupied = new boolean[capacity];
        this.mask = capacity - 1;
        boolean any = false;
        for (WireBlockPos pos : incompleteFloatingCandles) {
            if (pos == null) {
                continue;
            }
            add(pos.x(), pos.y(), pos.z());
            any = true;
        }
        this.empty = !any;
    }

    private static int hashPos(int x, int y, int z) {
        long h = ((long) x * 3129871L) ^ ((long) z * 116129781L) ^ (long) y;
        h = h * h * 42317861L + h * 11L;
        h ^= (h >>> 33);
        h *= 0xff51afd7ed558ccdL;
        h ^= (h >>> 33);
        return (int) h;
    }

    private void add(int x, int y, int z) {
        int slot = hashPos(x, y, z) & mask;
        while (occupied[slot]) {
            if (xs[slot] == x && ys[slot] == y && zs[slot] == z) {
                return;
            }
            slot = (slot + 1) & mask;
        }
        occupied[slot] = true;
        xs[slot] = x;
        ys[slot] = y;
        zs[slot] = z;
    }

    public boolean containsCandle(int x, int y, int z) {
        if (empty) {
            return false;
        }
        int slot = hashPos(x, y, z) & mask;
        while (occupied[slot]) {
            if (xs[slot] == x && ys[slot] == y && zs[slot] == z) {
                return true;
            }
            slot = (slot + 1) & mask;
        }
        return false;
    }

    /**
     * Computes the minimal schematic sub-boxes whose floating candles can either be placed inside
     * {@code reachBox} or block normal/multi-block placements inside {@code reachBox}:
     * <ul>
     *   <li>{@code X/Z} expanded by {@code +-1} so horizontal 2-block beds placed inside {@code reachBox}
     *       never put their head into an adjacent column's floating-candle support slot.</li>
     *   <li>{@code Y} bounded to {@code [reachBox.minY(), reachBox.maxY() + 2]} so both direct support slots
     *       ({@code +1}) and upper halves of 2-block-tall doors/plants ({@code +2}) are protected,
     *       without scanning hundreds of unrelated upper layers.</li>
     * </ul>
     */
    public static List<ScanBox> computeReachSupportBoxes(Collection<ScanBox> scopeBoxes, ScanBox reachBox) {
        if (scopeBoxes == null || scopeBoxes.isEmpty() || reachBox == null) {
            return List.of();
        }
        int reachMinX = reachBox.minX() > Integer.MIN_VALUE ? reachBox.minX() - 1 : Integer.MIN_VALUE;
        int reachMaxX = reachBox.maxX() < Integer.MAX_VALUE ? reachBox.maxX() + 1 : Integer.MAX_VALUE;
        int reachMinZ = reachBox.minZ() > Integer.MIN_VALUE ? reachBox.minZ() - 1 : Integer.MIN_VALUE;
        int reachMaxZ = reachBox.maxZ() < Integer.MAX_VALUE ? reachBox.maxZ() + 1 : Integer.MAX_VALUE;
        int reachMinY = reachBox.minY();
        int reachMaxY = reachBox.maxY() <= Integer.MAX_VALUE - 2 ? reachBox.maxY() + 2 : Integer.MAX_VALUE;

        List<ScanBox> result = new ArrayList<>(scopeBoxes.size());
        for (ScanBox box : scopeBoxes) {
            if (box == null) {
                continue;
            }
            int minX = Math.max(box.minX(), reachMinX);
            int maxX = Math.min(box.maxX(), reachMaxX);
            int minZ = Math.max(box.minZ(), reachMinZ);
            int maxZ = Math.min(box.maxZ(), reachMaxZ);
            int minY = Math.max(box.minY(), reachMinY);
            int maxY = Math.min(box.maxY(), reachMaxY);
            if (minX <= maxX && minY <= maxY && minZ <= maxZ) {
                result.add(new ScanBox(minX, minY, minZ, maxX, maxY, maxZ));
            }
        }
        return result;
    }

    /**
     * Alias kept for source compatibility with callers expecting the reach-bounded box computation.
     */
    public static List<ScanBox> computeReachColumnBoxes(Collection<ScanBox> scopeBoxes, ScanBox reachBox) {
        return computeReachSupportBoxes(scopeBoxes, reachBox);
    }

    public boolean isEmpty() {
        return empty;
    }

    /**
     * Returns {@code true} when {@code (x, y, z)} is an incomplete floating candle whose position
     * is not needed as the support slot of another incomplete floating candle directly above it.
     */
    public boolean canPlaceCandleNow(int x, int y, int z) {
        if (empty) {
            return false;
        }
        return containsCandle(x, y, z) && !containsCandle(x, y + 1, z);
    }

    public boolean isHighestIncompleteCandleInColumn(int x, int y, int z) {
        return canPlaceCandleNow(x, y, z);
    }

    public boolean isSupportPosOfIncompleteCandle(int x, int y, int z) {
        if (empty) {
            return false;
        }
        return containsCandle(x, y + 1, z);
    }

    public boolean isPlacementBlockedByFloatingCandle(int x, int y, int z, boolean canDirectlySupportCandleAbove) {
        if (empty) {
            return false;
        }
        if (containsCandle(x, y, z)) {
            return true;
        }
        // Block placing a non-supporting block directly underneath an incomplete floating candle.
        return containsCandle(x, y + 1, z) && !canDirectlySupportCandleAbove;
    }

    public boolean isFootprintBlockedByFloatingCandle(
            int primaryX,
            int primaryY,
            int primaryZ,
            boolean primaryCanSupportAbove,
            int secondaryX,
            int secondaryY,
            int secondaryZ,
            boolean secondaryCanSupportAbove
    ) {
        return isPlacementBlockedByFloatingCandle(primaryX, primaryY, primaryZ, primaryCanSupportAbove)
                || isPlacementBlockedByFloatingCandle(secondaryX, secondaryY, secondaryZ, secondaryCanSupportAbove);
    }
}
