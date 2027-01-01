package pwt.litematica.printer.client.scheduler;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.queue.PendingAction;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.SlotExtractionOrder;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * O(1) {@code itemId -> IntArrayList(slotIds)} index over {@link InventorySnapshot} with
 * component-predicate filtering, incremental slot updates, and fallback scan when caching is disabled.
 */
public final class ItemSlotCache {
    private boolean enabled = true;
    private final Map<String, IntArrayList> itemIdToSlotIds = new HashMap<>(64);
    private final Int2ObjectOpenHashMap<String> slotIdToItemId = new Int2ObjectOpenHashMap<>(64);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            clear();
        }
    }

    public void clear() {
        itemIdToSlotIds.clear();
        slotIdToItemId.clear();
    }

    public void rebuild(InventorySnapshot optimisticSnapshot) {
        clear();
        if (!enabled) {
            return;
        }
        optimisticSnapshot.forEachNonEmptyEntry((slotId, ref, stack) -> {
            String itemId = stack.itemId();
            slotIdToItemId.put(slotId, itemId);
            itemIdToSlotIds
                    .computeIfAbsent(itemId, k -> new IntArrayList(4))
                    .add(slotId);
        });
    }

    public void updateSlot(InventorySnapshot optimisticSnapshot, SlotRef ref) {
        if (!enabled) {
            return;
        }
        int slotId = optimisticSnapshot.getSlotIdOrNeg(ref);
        if (slotId < 0) {
            return;
        }
        WireItemStack current = optimisticSnapshot.getStack(ref);
        String newItemId = current.empty() ? null : current.itemId();
        String oldItemId = slotIdToItemId.get(slotId);
        if (Objects.equals(oldItemId, newItemId)) {
            return;
        }
        if (oldItemId != null) {
            IntArrayList oldList = itemIdToSlotIds.get(oldItemId);
            if (oldList != null) {
                oldList.rem(slotId);
                if (oldList.isEmpty()) {
                    itemIdToSlotIds.remove(oldItemId);
                }
            }
        }
        if (newItemId == null) {
            slotIdToItemId.remove(slotId);
        } else {
            slotIdToItemId.put(slotId, newItemId);
            itemIdToSlotIds.computeIfAbsent(newItemId, k -> new IntArrayList(4)).add(slotId);
        }
    }

    public void updateForAction(InventorySnapshot optimisticSnapshot, PendingAction action) {
        if (!enabled) {
            return;
        }
        switch (action) {
            case PendingAction.PendingPlace p -> updateSlot(optimisticSnapshot, SlotRef.playerSlot(p.targetOuterSlot()));
            case PendingAction.PendingMultiPlace p -> updateSlot(optimisticSnapshot, SlotRef.playerSlot(p.hotbarSlot()));
            case PendingAction.PendingSwap p -> {
                updateSlot(optimisticSnapshot, p.slotA());
                updateSlot(optimisticSnapshot, p.slotB());
            }
            case PendingAction.PendingSwapAndPlace p -> {
                updateSlot(optimisticSnapshot, p.sourceSlot());
                updateSlot(optimisticSnapshot, SlotRef.playerSlot(p.targetOuterSlot()));
            }
            case PendingAction.PendingSwapAndMultiPlace p -> {
                updateSlot(optimisticSnapshot, p.sourceSlot());
                updateSlot(optimisticSnapshot, SlotRef.playerSlot(p.hotbarSlot()));
            }
            case PendingAction.PendingInteract p -> {
                int outer = p.hand() == WireHand.OFF_HAND ? PrinterConstants.OFFHAND_SLOT : p.hotbarSlot();
                updateSlot(optimisticSnapshot, SlotRef.playerSlot(outer));
            }
            case PendingAction.PendingInstantBreak p -> updateSlot(optimisticSnapshot, SlotRef.playerSlot(p.hotbarSlot()));
            case PendingAction.PendingMultiInstantBreak p -> updateSlot(optimisticSnapshot, SlotRef.playerSlot(p.hotbarSlot()));
            case PendingAction.PendingCreativePick p -> rebuild(optimisticSnapshot);
            case PendingAction.PendingMerge p -> {
                updateSlot(optimisticSnapshot, p.slotA());
                updateSlot(optimisticSnapshot, p.slotB());
            }
            case PendingAction.PendingAtomicSequence seq -> {
                for (PendingAction step : seq.steps()) {
                    updateForAction(optimisticSnapshot, step);
                }
            }
        }
    }

    public boolean hasMatchingItem(
            String itemId,
            InventorySnapshot optimisticSnapshot,
            Predicate<WireItemStack> predicate
    ) {
        if (itemId == null || itemId.isEmpty()) {
            return false;
        }
        if (enabled) {
            IntArrayList candidates = itemIdToSlotIds.get(itemId);
            if (candidates == null || candidates.isEmpty()) {
                return false;
            }
            for (int i = 0, n = candidates.size(); i < n; i++) {
                SlotRef ref = optimisticSnapshot.resolveSlotRef(candidates.getInt(i));
                if (ref == null) {
                    continue;
                }
                WireItemStack stack = optimisticSnapshot.getStack(ref);
                if (!stack.empty() && itemId.equals(stack.itemId()) && predicate.test(stack)) {
                    return true;
                }
            }
            return false;
        }
        return optimisticSnapshot.hasMatchingItem(itemId, predicate);
    }

    public int countMatchingItem(
            String itemId,
            InventorySnapshot optimisticSnapshot,
            Predicate<WireItemStack> predicate
    ) {
        if (itemId == null || itemId.isEmpty()) {
            return 0;
        }
        if (enabled) {
            IntArrayList candidates = itemIdToSlotIds.get(itemId);
            if (candidates == null || candidates.isEmpty()) {
                return 0;
            }
            int total = 0;
            for (int i = 0, n = candidates.size(); i < n; i++) {
                SlotRef ref = optimisticSnapshot.resolveSlotRef(candidates.getInt(i));
                if (ref == null) {
                    continue;
                }
                WireItemStack stack = optimisticSnapshot.getStack(ref);
                if (!stack.empty() && itemId.equals(stack.itemId()) && predicate.test(stack)) {
                    total += stack.count();
                }
            }
            return total;
        }
        return optimisticSnapshot.countMatchingItem(itemId, predicate);
    }

    public Optional<SlotRef> findBestSlot(
            String itemId,
            InventorySnapshot optimisticSnapshot,
            Predicate<WireItemStack> predicate,
            int preferredHotbarSlot,
            int minCount
    ) {
        return findBestSlot(itemId, optimisticSnapshot, predicate, null, preferredHotbarSlot, minCount);
    }

    public Optional<SlotRef> findBestSlot(
            String itemId,
            InventorySnapshot optimisticSnapshot,
            Predicate<WireItemStack> predicate,
            @Nullable Predicate<SlotRef> slotFilter,
            int preferredHotbarSlot,
            int minCount
    ) {
        SlotRef hotbarRef = SlotRef.playerSlot(preferredHotbarSlot);
        WireItemStack hotbarStack = optimisticSnapshot.getStack(hotbarRef);
        if ((slotFilter == null || slotFilter.test(hotbarRef)) && matches(hotbarStack, itemId, predicate, minCount)) {
            return Optional.of(hotbarRef);
        }

        if (enabled) {
            IntArrayList candidates = itemIdToSlotIds.get(itemId);
            if (candidates == null || candidates.isEmpty()) {
                return Optional.empty();
            }
            SlotRef best = null;
            for (int i = 0, n = candidates.size(); i < n; i++) {
                SlotRef ref = optimisticSnapshot.resolveSlotRef(candidates.getInt(i));
                if (ref == null || (slotFilter != null && !slotFilter.test(ref))) {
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

        return scanBestSlot(itemId, optimisticSnapshot, predicate, slotFilter, preferredHotbarSlot, minCount);
    }

    public static Optional<SlotRef> scanBestSlot(
            String itemId,
            InventorySnapshot snapshot,
            Predicate<WireItemStack> predicate,
            int preferredHotbarSlot,
            int minCount
    ) {
        return scanBestSlot(itemId, snapshot, predicate, null, preferredHotbarSlot, minCount);
    }

    public static Optional<SlotRef> scanBestSlot(
            String itemId,
            InventorySnapshot snapshot,
            Predicate<WireItemStack> predicate,
            @Nullable Predicate<SlotRef> slotFilter,
            int preferredHotbarSlot,
            int minCount
    ) {
        SlotRef hotbarRef = SlotRef.playerSlot(preferredHotbarSlot);
        WireItemStack hotbarStack = snapshot.getStack(hotbarRef);
        if ((slotFilter == null || slotFilter.test(hotbarRef)) && matches(hotbarStack, itemId, predicate, minCount)) {
            return Optional.of(hotbarRef);
        }

        final SlotRef[] bestHolder = {null};
        snapshot.forEachNonEmptyEntry((slotId, ref, stack) -> {
            if ((slotFilter != null && !slotFilter.test(ref))
                    || !matches(stack, itemId, predicate, minCount)) {
                return;
            }
            if (SlotExtractionOrder.isHigherPriority(ref, bestHolder[0])) {
                bestHolder[0] = ref;
            }
        });
        return Optional.ofNullable(bestHolder[0]);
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
