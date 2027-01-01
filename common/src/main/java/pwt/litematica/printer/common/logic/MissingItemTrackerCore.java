package pwt.litematica.printer.common.logic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * Pure, version-agnostic tracker for missing or insufficient item types encountered within reach.
 * Stores only missing item types (not required quantities) and removes an entry once the player's
 * observed available count increases above the count recorded when it was marked missing.
 */
public final class MissingItemTrackerCore {
    public enum RequirementKind {
        ANY,
        EMPTY_SHULKER,
        WATER_POTION
    }

    public record Entry(String itemId, RequirementKind kind) {
        public Entry {
            Objects.requireNonNull(itemId, "itemId");
            Objects.requireNonNull(kind, "kind");
        }
    }

    private static final class MutableEntry {
        private final String itemId;
        private RequirementKind kind;
        private int lastObservedCount;

        private MutableEntry(String itemId, RequirementKind kind, int lastObservedCount) {
            this.itemId = itemId;
            this.kind = kind;
            this.lastObservedCount = lastObservedCount;
        }

        private Entry toSnapshot() {
            return new Entry(itemId, kind);
        }
    }

    private final Map<String, MutableEntry> entries = new LinkedHashMap<>();

    /**
     * Records a missing or insufficient item type at the given currently observed count.
     *
     * @return {@code true} if a new entry was inserted, {@code false} if ignored or already tracked
     */
    public boolean recordMissing(String itemId, RequirementKind kind, int currentCount) {
        if (itemId == null || itemId.isBlank() || "minecraft:air".equals(itemId)) {
            return false;
        }
        RequirementKind effectiveKind = kind == null ? RequirementKind.ANY : kind;
        int clampedCount = Math.max(0, currentCount);

        MutableEntry existing = entries.get(itemId);
        if (existing != null) {
            if (existing.kind != effectiveKind) {
                existing.kind = effectiveKind;
                existing.lastObservedCount = clampedCount;
            } else {
                existing.lastObservedCount = Math.min(existing.lastObservedCount, clampedCount);
            }
            return false;
        }

        entries.put(itemId, new MutableEntry(itemId, effectiveKind, clampedCount));
        return true;
    }

    /**
     * Returns {@code true} when {@code itemId} is already tracked with the exact {@code kind}
     * and baseline count {@code 0}, meaning re-recording it cannot alter tracker state.
     */
    public boolean isTrackedAtZero(String itemId, RequirementKind kind) {
        if (itemId == null || entries.isEmpty()) {
            return false;
        }
        MutableEntry existing = entries.get(itemId);
        RequirementKind effectiveKind = kind == null ? RequirementKind.ANY : kind;
        return existing != null && existing.kind == effectiveKind && existing.lastObservedCount == 0;
    }

    /**
     * Reconciles tracked entries against current available item counts.
     * Any entry whose current matching count exceeds its baseline is removed; if count decreased,
     * the baseline is lowered so subsequent acquisition still clears the entry.
     *
     * @return {@code true} if one or more entries were removed
     */
    public boolean reconcile(ToIntFunction<Entry> currentCountProvider) {
        if (entries.isEmpty()) {
            return false;
        }
        Objects.requireNonNull(currentCountProvider, "currentCountProvider");
        boolean removed = false;
        var it = entries.values().iterator();
        while (it.hasNext()) {
            MutableEntry entry = it.next();
            int current = Math.max(0, currentCountProvider.applyAsInt(entry.toSnapshot()));
            if (current > entry.lastObservedCount) {
                it.remove();
                removed = true;
            } else if (current < entry.lastObservedCount) {
                entry.lastObservedCount = current;
            }
        }
        return removed;
    }

    public boolean clear() {
        if (entries.isEmpty()) {
            return false;
        }
        entries.clear();
        return true;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    public List<Entry> snapshot() {
        if (entries.isEmpty()) {
            return List.of();
        }
        List<Entry> list = new ArrayList<>(entries.size());
        for (MutableEntry entry : entries.values()) {
            list.add(entry.toSnapshot());
        }
        return List.copyOf(list);
    }

    /**
     * Checks whether any point of the unit block AABB {@code [blockX..blockX+1, ...]} is within
     * {@code reachDistance} of the player's eye position.
     */
    public static boolean isBlockWithinReach(
            double eyeX,
            double eyeY,
            double eyeZ,
            int blockX,
            int blockY,
            int blockZ,
            double reachDistance
    ) {
        if (reachDistance <= 0.0) {
            return false;
        }
        double nearestX = clamp(eyeX, blockX, blockX + 1.0);
        double nearestY = clamp(eyeY, blockY, blockY + 1.0);
        double nearestZ = clamp(eyeZ, blockZ, blockZ + 1.0);
        double dx = eyeX - nearestX;
        double dy = eyeY - nearestY;
        double dz = eyeZ - nearestZ;
        return (dx * dx + dy * dy + dz * dz) <= reachDistance * reachDistance;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
