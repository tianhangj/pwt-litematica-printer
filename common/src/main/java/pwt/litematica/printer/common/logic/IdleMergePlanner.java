package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.SlotRef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;

/**
 * Pure planner for merging partial stacks (&lt; {@code threshold}) into matching non-full stacks
 * across player inventory and tracked shulker boxes when idle.
 */
public final class IdleMergePlanner {
    public record StackCandidate(
            SlotRef ref,
            int mergeGroupKey,
            int count,
            int maxStackSize,
            boolean canFitInsideShulker
    ) {
        public StackCandidate {
            Objects.requireNonNull(ref, "ref");
        }
    }

    public record MergePlan(
            SlotRef slotA,
            SlotRef slotB,
            int maxStackSize
    ) {
        public MergePlan {
            Objects.requireNonNull(slotA, "slotA");
            Objects.requireNonNull(slotB, "slotB");
        }
    }

    private IdleMergePlanner() {
    }

    public static MergePlan findNextMergePair(
            List<StackCandidate> candidates,
            int preferredHotbarSlot,
            int threshold,
            BiPredicate<SlotRef, SlotRef> pairAllowed
    ) {
        if (candidates == null || candidates.size() < 2 || threshold <= 1) {
            return null;
        }

        Map<Integer, List<StackCandidate>> byGroup = new LinkedHashMap<>();
        for (StackCandidate candidate : candidates) {
            if (candidate == null || candidate.count() <= 0 || candidate.maxStackSize() <= 1) {
                continue;
            }
            if (candidate.count() >= candidate.maxStackSize()) {
                continue;
            }
            byGroup.computeIfAbsent(candidate.mergeGroupKey(), k -> new ArrayList<>(4)).add(candidate);
        }

        ScoredPair best = null;
        for (List<StackCandidate> group : byGroup.values()) {
            if (group.size() < 2) {
                continue;
            }
            boolean hasUnderThreshold = false;
            for (StackCandidate candidate : group) {
                if (candidate.count() < threshold) {
                    hasUnderThreshold = true;
                    break;
                }
            }
            if (!hasUnderThreshold) {
                continue;
            }

            for (int i = 0; i < group.size(); i++) {
                StackCandidate a = group.get(i);
                if (a.count() >= threshold) {
                    continue;
                }
                for (int j = 0; j < group.size(); j++) {
                    if (i == j) {
                        continue;
                    }
                    StackCandidate b = group.get(j);
                    SlotRef refA = a.ref();
                    SlotRef refB = b.ref();
                    if (refA.equals(refB) || isSelfNested(refA, refB) || isSelfNested(refB, refA)) {
                        continue;
                    }
                    if (refB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && !a.canFitInsideShulker()) {
                        continue;
                    }
                    if (pairAllowed != null && !pairAllowed.test(refA, refB)) {
                        continue;
                    }

                    int tier = classifyTier(refA, refB, preferredHotbarSlot);
                    ScoredPair candidate = new ScoredPair(a, b, tier);
                    if (best == null || compareScoredPairs(candidate, best, preferredHotbarSlot) < 0) {
                        best = candidate;
                    }
                }
            }
        }

        return best != null ? new MergePlan(best.a.ref(), best.b.ref(), best.b.maxStackSize()) : null;
    }

    private static int classifyTier(SlotRef a, SlotRef b, int preferredHotbarSlot) {
        if (a.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && b.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && a.outerSlot() == b.outerSlot()
                && a.innerSlot() > b.innerSlot()) {
            return 0;
        }
        if (a.kind() == SlotRef.Kind.PLAYER_INV && b.kind() == SlotRef.Kind.PLAYER_INV) {
            if (b.outerSlot() == preferredHotbarSlot
                    || (a.outerSlot() != preferredHotbarSlot && a.outerSlot() > b.outerSlot())) {
                return 1;
            }
        }
        if (a.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && b.kind() == SlotRef.Kind.PLAYER_INV
                && b.outerSlot() >= 0
                && b.outerSlot() < PrinterConstants.HOTBAR_SLOT_COUNT) {
            return 2;
        }
        if (a.kind() == SlotRef.Kind.PLAYER_INV
                && a.outerSlot() >= PrinterConstants.HOTBAR_SLOT_COUNT
                && a.outerSlot() < PrinterConstants.PLAYER_MAIN_INV_SIZE
                && b.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
            return 3;
        }
        if (a.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && b.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && a.outerSlot() != b.outerSlot()
                && SlotExtractionOrder.outerSlotRank(a.outerSlot()) > SlotExtractionOrder.outerSlotRank(b.outerSlot())) {
            return 4;
        }
        return 5;
    }

    private static int compareScoredPairs(ScoredPair x, ScoredPair y, int preferredHotbarSlot) {
        if (x.tier != y.tier) {
            return Integer.compare(x.tier, y.tier);
        }
        boolean xPrefB = isPreferredHotbar(x.b.ref(), preferredHotbarSlot);
        boolean yPrefB = isPreferredHotbar(y.b.ref(), preferredHotbarSlot);
        if (xPrefB != yPrefB) {
            return xPrefB ? -1 : 1;
        }
        int destCmp = compareDestinationFrontFirst(x.b.ref(), y.b.ref());
        if (destCmp != 0) {
            return destCmp;
        }
        return SlotExtractionOrder.compare(x.a.ref(), y.a.ref());
    }

    private static boolean isPreferredHotbar(SlotRef ref, int preferredHotbarSlot) {
        return ref.kind() == SlotRef.Kind.PLAYER_INV && ref.outerSlot() == preferredHotbarSlot;
    }

    private static int compareDestinationFrontFirst(SlotRef b1, SlotRef b2) {
        if (b1.kind() != b2.kind()) {
            return b1.kind() == SlotRef.Kind.PLAYER_INV ? -1 : 1;
        }
        int rank1 = SlotExtractionOrder.outerSlotRank(b1.outerSlot());
        int rank2 = SlotExtractionOrder.outerSlotRank(b2.outerSlot());
        if (rank1 != rank2) {
            return Integer.compare(rank1, rank2);
        }
        if (b1.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
            return Integer.compare(b1.innerSlot(), b2.innerSlot());
        }
        return 0;
    }

    private static boolean isSelfNested(SlotRef playerSide, SlotRef shulkerSide) {
        return playerSide.kind() == SlotRef.Kind.PLAYER_INV
                && shulkerSide.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && playerSide.outerSlot() == shulkerSide.outerSlot();
    }

    private record ScoredPair(StackCandidate a, StackCandidate b, int tier) {
    }
}
