package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure top-down column blocking calculator for floating candles.
 * Ensures stacked or column-aligned floating candles are built strictly from top to bottom
 * and blocks beneath an incomplete floating candle are held back unless they directly support it.
 */
public final class FloatingCandleColumnPolicy {
    private record ColumnKey(int x, int z) {
    }

    private final Map<ColumnKey, Integer> highestYByColumn = new HashMap<>();

    public FloatingCandleColumnPolicy(Collection<WireBlockPos> incompleteFloatingCandles) {
        for (WireBlockPos pos : incompleteFloatingCandles) {
            ColumnKey key = new ColumnKey(pos.x(), pos.z());
            highestYByColumn.merge(key, pos.y(), Math::max);
        }
    }

    /**
     * Intersects schematic scope boxes with the player's reach X/Z columns and {@code y >= reachBox.minY()}.
     * Because floating-candle column blocking only affects blocks strictly below a candle in the same (x, z)
     * column and placement only occurs inside {@code reachBox}, scanning outside these columns or below
     * {@code reachBox.minY()} is unnecessary.
     */
    public static List<ScanBox> computeReachColumnBoxes(Collection<ScanBox> scopeBoxes, ScanBox reachBox) {
        if (scopeBoxes == null || scopeBoxes.isEmpty() || reachBox == null) {
            return List.of();
        }
        List<ScanBox> result = new ArrayList<>(scopeBoxes.size());
        for (ScanBox box : scopeBoxes) {
            if (box == null) {
                continue;
            }
            int minX = Math.max(box.minX(), reachBox.minX());
            int maxX = Math.min(box.maxX(), reachBox.maxX());
            int minZ = Math.max(box.minZ(), reachBox.minZ());
            int maxZ = Math.min(box.maxZ(), reachBox.maxZ());
            int minY = Math.max(box.minY(), reachBox.minY());
            int maxY = box.maxY();
            if (minX <= maxX && minY <= maxY && minZ <= maxZ) {
                result.add(new ScanBox(minX, minY, minZ, maxX, maxY, maxZ));
            }
        }
        return result;
    }

    public boolean isEmpty() {
        return highestYByColumn.isEmpty();
    }

    public boolean isHighestIncompleteCandleInColumn(int x, int y, int z) {
        Integer highest = highestYByColumn.get(new ColumnKey(x, z));
        return highest != null && highest == y;
    }

    public boolean isPlacementBlockedByFloatingCandle(int x, int y, int z, boolean canDirectlySupportCandleAbove) {
        Integer highest = highestYByColumn.get(new ColumnKey(x, z));
        if (highest == null || highest <= y) {
            return false;
        }
        // Only allow placing directly underneath the highest incomplete candle if that block
        // itself provides center support for the candle above it.
        if (highest == y + 1 && canDirectlySupportCandleAbove) {
            return false;
        }
        return true;
    }
}
