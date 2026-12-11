package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.Collection;
import java.util.HashMap;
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
