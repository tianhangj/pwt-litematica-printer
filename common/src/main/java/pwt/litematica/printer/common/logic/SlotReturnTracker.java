package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.HashMap;
import java.util.Map;

/**
 * Tracks displaced item origins across player inventory and shulker inner slots
 * using stable virtual {@code slotId}s, and resolves cycle-safe return targets for
 * {@code RETURN_FIRST} and disable-time item restoration.
 */
public final class SlotReturnTracker {
    public interface SlotView {
        WireItemStack getStack(SlotRef ref);

        SlotRef resolveSlotRef(int slotId);

        boolean isTrackedShulkerOuter(int outerSlot);

        boolean isShulkerBox(WireItemStack stack);

        int findEmptySlotInShulkerAt(int outerSlot);

        int findEmptyMainInventorySlot(int excludedOuterSlot);

        SlotRef findEmptySlotInMatchingShulker(String itemId, int excludedOuterSlot, int excludedSourceShulkerOuter);
    }

    private final Map<Integer, Integer> slotIdToOriginSlotId = new HashMap<>();

    public SlotReturnTracker deepCopy() {
        SlotReturnTracker copy = new SlotReturnTracker();
        copy.slotIdToOriginSlotId.putAll(this.slotIdToOriginSlotId);
        return copy;
    }

    public void clear() {
        slotIdToOriginSlotId.clear();
    }

    public void onSwap(int idA, boolean emptyA, int idB, boolean emptyB) {
        if (idA == idB) {
            return;
        }
        Integer originA = emptyA ? null : slotIdToOriginSlotId.getOrDefault(idA, idA);
        Integer originB = emptyB ? null : slotIdToOriginSlotId.getOrDefault(idB, idB);

        assignOrigin(idB, originA);
        assignOrigin(idA, originB);
    }

    public void onSlotUpdated(
            int slotId,
            WireItemStack previous,
            WireItemStack current,
            boolean preserveOnCompatibleChange
    ) {
        if (current == null
                || current.empty()
                || !preserveOnCompatibleChange
                || previous == null
                || previous.empty()
                || !isCompatibleItemContinuation(previous.itemId(), current.itemId())) {
            slotIdToOriginSlotId.remove(slotId);
        }
    }

    public void onSlotRemoved(int slotId) {
        slotIdToOriginSlotId.remove(slotId);
        slotIdToOriginSlotId.values().removeIf(originId -> originId == slotId);
    }

    public void onMergeEmptiedSource(int sourceSlotId) {
        slotIdToOriginSlotId.remove(sourceSlotId);
    }

    public Integer getOriginSlotId(int currentSlotId) {
        return slotIdToOriginSlotId.get(currentSlotId);
    }

    public boolean isDisplaced(int currentSlotId) {
        return slotIdToOriginSlotId.containsKey(currentSlotId);
    }

    public Integer findCurrentSlotWithOrigin(int originSlotId) {
        for (Map.Entry<Integer, Integer> entry : slotIdToOriginSlotId.entrySet()) {
            if (entry.getValue() == originSlotId) {
                return entry.getKey();
            }
        }
        return null;
    }

    public SlotRef resolveReturnTarget(int outerSlot, SlotView view) {
        return resolveReturnTarget(outerSlot, view, true);
    }

    public SlotRef resolveReturnTarget(int outerSlot, SlotView view, boolean pullHomeWhenEmpty) {
        SlotRef outerRef = SlotRef.playerSlot(outerSlot);
        WireItemStack current = view.getStack(outerRef);
        if (!current.empty()) {
            Integer originId = getOriginSlotId(outerSlot);
            if (originId == null) {
                return null;
            }
            SlotRef originRef = view.resolveSlotRef(originId);
            if (originRef == null || originRef.equals(outerRef)) {
                return null;
            }
            if (originRef.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
                if (originRef.outerSlot() == outerSlot
                        || !view.isTrackedShulkerOuter(originRef.outerSlot())
                        || view.isShulkerBox(current)) {
                    return null;
                }
            }
            WireItemStack atOrigin = view.getStack(originRef);
            if (atOrigin.empty() || isDisplaced(originId)) {
                return originRef;
            }
            if (originRef.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
                int emptyInner = view.findEmptySlotInShulkerAt(originRef.outerSlot());
                return emptyInner >= 0 ? SlotRef.shulkerSlot(originRef.outerSlot(), emptyInner) : null;
            }
            int emptyMain = view.findEmptyMainInventorySlot(outerSlot);
            return emptyMain >= 0 ? SlotRef.playerSlot(emptyMain) : null;
        }

        if (!pullHomeWhenEmpty) {
            return null;
        }
        Integer holderSlotId = findCurrentSlotWithOrigin(outerSlot);
        if (holderSlotId == null) {
            return null;
        }
        SlotRef holderRef = view.resolveSlotRef(holderSlotId);
        if (holderRef == null || holderRef.equals(outerRef) || view.getStack(holderRef).empty()) {
            return null;
        }
        if (holderRef.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && (holderRef.outerSlot() == outerSlot || !view.isTrackedShulkerOuter(holderRef.outerSlot()))) {
            return null;
        }
        return holderRef;
    }

    public SlotRef resolvePreBorrowStashTarget(int outerSlot, SlotRef nextSource, SlotView view) {
        if (nextSource == null || nextSource.kind() != SlotRef.Kind.SHULKER_IN_PLAYER) {
            return null;
        }
        WireItemStack current = view.getStack(SlotRef.playerSlot(outerSlot));
        if (current.empty()) {
            return null;
        }
        if (!view.isShulkerBox(current)) {
            SlotRef matchingShulkerSlot = view.findEmptySlotInMatchingShulker(
                    current.itemId(), outerSlot, nextSource.outerSlot()
            );
            if (matchingShulkerSlot != null) {
                return matchingShulkerSlot;
            }
        }
        int emptyMain = view.findEmptyMainInventorySlot(outerSlot);
        return emptyMain >= 0 ? SlotRef.playerSlot(emptyMain) : null;
    }

    private void assignOrigin(int slotId, Integer originId) {
        if (originId == null || originId == slotId) {
            slotIdToOriginSlotId.remove(slotId);
        } else {
            slotIdToOriginSlotId.put(slotId, originId);
        }
    }

    private static boolean isCompatibleItemContinuation(String prevId, String curId) {
        if (prevId.equals(curId)) {
            return true;
        }
        if (prevId.endsWith("_bucket") && "minecraft:bucket".equals(curId)) {
            return true;
        }
        return "minecraft:potion".equals(prevId) && "minecraft:glass_bottle".equals(curId);
    }
}
