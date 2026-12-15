package pwt.litematica.printer.client.scheduler;

import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.common.logic.SlotExtractionOrder;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * O(1) {@code itemId -> List<slotId>} index over {@link InventorySnapshot} with
 * component-predicate filtering and fallback scan when caching is disabled.
 */
public final class ItemSlotCache {
    private boolean enabled = true;
    private final Map<String, List<Integer>> itemIdToSlotIds = new HashMap<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            itemIdToSlotIds.clear();
        }
    }

    public void clear() {
        itemIdToSlotIds.clear();
    }

    public void rebuild(InventorySnapshot optimisticSnapshot) {
        itemIdToSlotIds.clear();
        if (!enabled) {
            return;
        }
        for (InventorySnapshot.SlotEntry entry : optimisticSnapshot.allEntries()) {
            itemIdToSlotIds
                    .computeIfAbsent(entry.stack().itemId(), k -> new ArrayList<>(4))
                    .add(entry.slotId());
        }
    }

    public Optional<SlotRef> findBestSlot(
            String itemId,
            InventorySnapshot optimisticSnapshot,
            Predicate<WireItemStack> predicate,
            int preferredHotbarSlot,
            int minCount
    ) {
        SlotRef hotbarRef = SlotRef.playerSlot(preferredHotbarSlot);
        WireItemStack hotbarStack = optimisticSnapshot.getStack(hotbarRef);
        if (matches(hotbarStack, itemId, predicate, minCount)) {
            return Optional.of(hotbarRef);
        }

        if (enabled) {
            List<Integer> candidates = itemIdToSlotIds.get(itemId);
            if (candidates == null || candidates.isEmpty()) {
                return Optional.empty();
            }
            SlotRef best = null;
            for (int slotId : candidates) {
                SlotRef ref = optimisticSnapshot.resolveSlotRef(slotId);
                if (ref == null) {
                    continue;
                }
                WireItemStack stack = optimisticSnapshot.getStack(ref);
                if (!matches(stack, itemId, predicate, minCount)) {
                    continue;
                }
                if (SlotExtractionOrder.isHigherPriority(ref, best)) {
                    best = ref;
                }
            }
            return Optional.ofNullable(best);
        }

        SlotRef best = null;
        for (InventorySnapshot.SlotEntry entry : optimisticSnapshot.allEntries()) {
            if (!matches(entry.stack(), itemId, predicate, minCount)) {
                continue;
            }
            if (SlotExtractionOrder.isHigherPriority(entry.ref(), best)) {
                best = entry.ref();
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean matches(
            WireItemStack stack,
            String itemId,
            Predicate<WireItemStack> predicate,
            int minCount
    ) {
        return !stack.empty()
                && itemId.equals(stack.itemId())
                && stack.count() >= minCount
                && predicate.test(stack);
    }
}
