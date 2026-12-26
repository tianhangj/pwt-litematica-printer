package pwt.litematica.printer.client.state;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.SlotReturnTracker;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Logical client inventory snapshot with virtual {@code slotId} allocation,
 * shulker-box migration tracking, and {@code RETURN_FIRST} origin tracking.
 * Supports cheap deep copies for deterministic Tail Replay.
 */
public final class InventorySnapshot {
    public static final int[] PLAYER_OUTER_SLOTS;

    static {
        PLAYER_OUTER_SLOTS = new int[PrinterConstants.PLAYER_MAIN_INV_SIZE + 1];
        for (int i = 0; i < PrinterConstants.PLAYER_MAIN_INV_SIZE; i++) {
            PLAYER_OUTER_SLOTS[i] = i;
        }
        PLAYER_OUTER_SLOTS[PrinterConstants.PLAYER_MAIN_INV_SIZE] = PrinterConstants.OFFHAND_SLOT;
    }

    public record SlotEntry(int slotId, SlotRef ref, WireItemStack stack) {
    }

    private final AtomicInteger tokenAllocator;
    private final AtomicInteger slotIdAllocator;

    private final Map<Integer, WireItemStack> playerSlots = new HashMap<>(48);
    private final Map<Integer, Integer> outerSlotToShulkerToken = new HashMap<>();
    private final Map<Integer, int[]> shulkerTokenToSlotIds = new HashMap<>();
    private final Map<Integer, WireItemStack[]> shulkerTokenToItems = new HashMap<>();
    private final Map<Integer, SlotRef> slotIdToCurrentRef = new HashMap<>();
    private final SlotReturnTracker returnTracker;
    private final SlotReturnTracker.SlotView slotView = new SlotReturnTracker.SlotView() {
        @Override
        public WireItemStack getStack(SlotRef ref) {
            return InventorySnapshot.this.getStack(ref);
        }

        @Override
        public @Nullable SlotRef resolveSlotRef(int slotId) {
            return InventorySnapshot.this.resolveSlotRef(slotId);
        }

        @Override
        public boolean isTrackedShulkerOuter(int outerSlot) {
            return outerSlotToShulkerToken.containsKey(outerSlot);
        }

        @Override
        public boolean isShulkerBox(WireItemStack stack) {
            return !stack.empty() && ClientWireConverter.isShulkerBoxItemId(stack.itemId());
        }

        @Override
        public int findEmptySlotInShulkerAt(int outerSlot) {
            return InventorySnapshot.this.findEmptySlotInShulkerAt(outerSlot);
        }

        @Override
        public int findEmptyMainInventorySlot(int excludedOuterSlot) {
            return InventorySnapshot.this.findEmptyMainInventorySlot(excludedOuterSlot);
        }

        @Override
        public @Nullable SlotRef findEmptySlotInMatchingShulker(
                String itemId,
                int excludedOuterSlot,
                int excludedSourceShulkerOuter
        ) {
            return InventorySnapshot.this.findEmptySlotInMatchingShulker(
                    itemId, excludedOuterSlot, excludedSourceShulkerOuter
            );
        }
    };

    public InventorySnapshot() {
        this(new AtomicInteger(1), new AtomicInteger(100), new SlotReturnTracker());
    }

    private InventorySnapshot(
            AtomicInteger tokenAllocator,
            AtomicInteger slotIdAllocator,
            SlotReturnTracker returnTracker
    ) {
        this.tokenAllocator = tokenAllocator;
        this.slotIdAllocator = slotIdAllocator;
        this.returnTracker = returnTracker;
        for (int outer : PLAYER_OUTER_SLOTS) {
            playerSlots.put(outer, WireItemStack.EMPTY);
            slotIdToCurrentRef.put(outer, SlotRef.playerSlot(outer));
        }
    }

    public InventorySnapshot deepCopy() {
        InventorySnapshot copy = new InventorySnapshot(this.tokenAllocator, this.slotIdAllocator, this.returnTracker.deepCopy());
        copy.playerSlots.putAll(this.playerSlots);
        copy.outerSlotToShulkerToken.putAll(this.outerSlotToShulkerToken);
        for (Map.Entry<Integer, int[]> e : this.shulkerTokenToSlotIds.entrySet()) {
            copy.shulkerTokenToSlotIds.put(e.getKey(), e.getValue().clone());
        }
        for (Map.Entry<Integer, WireItemStack[]> e : this.shulkerTokenToItems.entrySet()) {
            copy.shulkerTokenToItems.put(e.getKey(), e.getValue().clone());
        }
        copy.slotIdToCurrentRef.clear();
        copy.slotIdToCurrentRef.putAll(this.slotIdToCurrentRef);
        return copy;
    }

    public void clear() {
        playerSlots.clear();
        outerSlotToShulkerToken.clear();
        shulkerTokenToSlotIds.clear();
        shulkerTokenToItems.clear();
        slotIdToCurrentRef.clear();
        returnTracker.clear();
        for (int outer : PLAYER_OUTER_SLOTS) {
            playerSlots.put(outer, WireItemStack.EMPTY);
            slotIdToCurrentRef.put(outer, SlotRef.playerSlot(outer));
        }
    }

    public void rebuildFromPlayerInventory(Inventory inv) {
        playerSlots.clear();
        outerSlotToShulkerToken.clear();
        shulkerTokenToSlotIds.clear();
        shulkerTokenToItems.clear();
        slotIdToCurrentRef.clear();
        returnTracker.clear();

        for (int outer : PLAYER_OUTER_SLOTS) {
            ItemStack nativeStack = inv.getItem(outer);
            WireItemStack wire = ClientWireConverter.toWireItemStack(nativeStack, true);
            playerSlots.put(outer, wire);
            slotIdToCurrentRef.put(outer, SlotRef.playerSlot(outer));
            if (isTrackedShulker(wire)) {
                registerNewShulkerAt(outer, wire);
            }
        }
    }

    public void reconcileAllFromPlayerInventory(Inventory inv) {
        for (int outer : PLAYER_OUTER_SLOTS) {
            WireItemStack wire = ClientWireConverter.toWireItemStack(inv.getItem(outer), true);
            reconcileOuterSlotAuthoritative(outer, wire);
        }
    }

    public void updateOuterSlotAuthoritative(int outerSlot, WireItemStack wire) {
        updateOuterSlotInternal(outerSlot, wire, false);
    }

    public void reconcileOuterSlotAuthoritative(int outerSlot, WireItemStack wire) {
        updateOuterSlotInternal(outerSlot, wire, true);
    }

    private void updateOuterSlotInternal(int outerSlot, WireItemStack wire, boolean preserveBorrowedIfSameItem) {
        if (!SlotRef.isValidOuterSlot(outerSlot)) {
            return;
        }
        WireItemStack previous = playerSlots.getOrDefault(outerSlot, WireItemStack.EMPTY);
        playerSlots.put(outerSlot, wire);
        returnTracker.onSlotUpdated(outerSlot, previous, wire, preserveBorrowedIfSameItem);

        Integer existingToken = outerSlotToShulkerToken.get(outerSlot);
        if (isTrackedShulker(wire)) {
            if (existingToken != null) {
                WireItemStack[] items = shulkerTokenToItems.get(existingToken);
                if (items != null) {
                    WireItemStack[] prevItems = items.clone();
                    fillShulkerItems(items, wire);
                    int[] ids = shulkerTokenToSlotIds.get(existingToken);
                    if (ids != null) {
                        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                            returnTracker.onSlotUpdated(ids[i], prevItems[i], items[i], preserveBorrowedIfSameItem);
                        }
                    }
                }
            } else {
                registerNewShulkerAt(outerSlot, wire);
            }
        } else if (existingToken != null) {
            unregisterShulkerAt(outerSlot);
        }
    }

    public void updateSlotRefAuthoritative(SlotRef ref, WireItemStack wire) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            updateOuterSlotAuthoritative(ref.outerSlot(), wire);
            return;
        }
        Integer token = outerSlotToShulkerToken.get(ref.outerSlot());
        if (token == null) {
            return;
        }
        WireItemStack[] items = shulkerTokenToItems.get(token);
        if (items != null) {
            WireItemStack prev = items[ref.innerSlot()];
            items[ref.innerSlot()] = wire;
            int[] ids = shulkerTokenToSlotIds.get(token);
            if (ids != null) {
                returnTracker.onSlotUpdated(ids[ref.innerSlot()], prev, wire, true);
            }
            syncShulkerOuterContainerSnapshot(ref.outerSlot(), token);
        }
    }

    public boolean wouldSwapNestShulker(SlotRef slotA, SlotRef slotB) {
        if (slotA.equals(slotB)) {
            return false;
        }
        if (isSelfNestedRef(slotA, slotB) || isSelfNestedRef(slotB, slotA)) {
            return true;
        }
        WireItemStack stackA = getStack(slotA);
        WireItemStack stackB = getStack(slotB);
        if (slotA.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && !ClientWireConverter.canFitInsideShulker(stackB)) {
            return true;
        }
        return slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && !ClientWireConverter.canFitInsideShulker(stackA);
    }

    private static boolean isSelfNestedRef(SlotRef playerSide, SlotRef shulkerSide) {
        return playerSide.kind() == SlotRef.Kind.PLAYER_INV
                && shulkerSide.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && playerSide.outerSlot() == shulkerSide.outerSlot();
    }

    public void applySwap(SlotRef slotA, SlotRef slotB) {
        if (slotA.equals(slotB)) {
            return;
        }
        if (slotA.kind() == SlotRef.Kind.PLAYER_INV && slotB.kind() == SlotRef.Kind.PLAYER_INV) {
            swapPlayerOuterSlots(slotA.outerSlot(), slotB.outerSlot());
            return;
        }
        if (wouldSwapNestShulker(slotA, slotB)) {
            return;
        }
        WireItemStack stackA = getStack(slotA);
        WireItemStack stackB = getStack(slotB);
        Integer idA = getSlotId(slotA);
        Integer idB = getSlotId(slotB);
        boolean emptyA = stackA.empty();
        boolean emptyB = stackB.empty();

        setRawSlotStack(slotA, stackB);
        setRawSlotStack(slotB, stackA);

        if (idA != null && idB != null) {
            returnTracker.onSwap(idA, emptyA, idB, emptyB);
        }
    }

    public void applyMerge(SlotRef slotA, SlotRef slotB, int maxStackSize) {
        if (slotA.equals(slotB) || isSelfNestedRef(slotA, slotB) || isSelfNestedRef(slotB, slotA)) {
            return;
        }
        WireItemStack stackA = getStack(slotA);
        WireItemStack stackB = getStack(slotB);
        if (stackA.empty()) {
            return;
        }
        if (slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && !ClientWireConverter.canFitInsideShulker(stackA)) {
            return;
        }
        if (stackB.empty()) {
            applySwap(slotA, slotB);
            return;
        }
        if (!stackA.itemId().equals(stackB.itemId())
                || stackA.damage() != stackB.damage()
                || !Objects.equals(stackA.potionId(), stackB.potionId())
                || stackA.hasLootOrBeData() != stackB.hasLootOrBeData()
                || stackA.containerItems() != null
                || stackB.containerItems() != null) {
            return;
        }
        int cap = Math.max(1, maxStackSize);
        int transfer = Math.min(stackA.count(), cap - stackB.count());
        if (transfer <= 0) {
            return;
        }
        int newCountA = stackA.count() - transfer;
        int newCountB = stackB.count() + transfer;
        WireItemStack nextA = newCountA <= 0
                ? WireItemStack.EMPTY
                : new WireItemStack(false, stackA.itemId(), newCountA, stackA.damage(), stackA.potionId(), stackA.hasLootOrBeData(), null);
        WireItemStack nextB = new WireItemStack(
                false, stackB.itemId(), newCountB, stackB.damage(), stackB.potionId(), stackB.hasLootOrBeData(), null
        );
        Integer idA = getSlotId(slotA);
        setRawSlotStack(slotA, nextA);
        setRawSlotStack(slotB, nextB);
        if (newCountA <= 0 && idA != null) {
            returnTracker.onMergeEmptiedSource(idA);
        }
    }

    public void applyDecrement(int outerSlot, int delta, boolean creativeMode) {
        if (creativeMode || delta <= 0) {
            return;
        }
        WireItemStack current = getPlayerStack(outerSlot);
        if (current.empty()) {
            return;
        }
        if ("minecraft:powder_snow_bucket".equals(current.itemId())) {
            reconcileOuterSlotAuthoritative(outerSlot, WireItemStack.of("minecraft:bucket", 1));
            return;
        }
        int remaining = current.count() - delta;
        if (remaining <= 0) {
            updateOuterSlotAuthoritative(outerSlot, WireItemStack.EMPTY);
        } else {
            WireItemStack updated = new WireItemStack(
                    false,
                    current.itemId(),
                    remaining,
                    current.damage(),
                    current.potionId(),
                    current.hasLootOrBeData(),
                    current.containerItems()
            );
            playerSlots.put(outerSlot, updated);
        }
    }

    public void applyTransformItem(int outerSlot, String newItemId) {
        if (newItemId == null || newItemId.isEmpty() || "minecraft:air".equals(newItemId)) {
            updateOuterSlotAuthoritative(outerSlot, WireItemStack.EMPTY);
            return;
        }
        WireItemStack current = getPlayerStack(outerSlot);
        int count = current.empty() ? 1 : current.count();
        reconcileOuterSlotAuthoritative(outerSlot, WireItemStack.of(newItemId, count));
    }

    public void applyDamageOne(int outerSlot, boolean creativeMode) {
        applyDamage(outerSlot, 1, creativeMode);
    }

    public void applyDamage(int outerSlot, int damageDelta, boolean creativeMode) {
        if (creativeMode || damageDelta <= 0) {
            return;
        }
        WireItemStack current = getPlayerStack(outerSlot);
        if (current.empty()) {
            return;
        }
        playerSlots.put(outerSlot, new WireItemStack(
                false,
                current.itemId(),
                current.count(),
                current.damage() + damageDelta,
                current.potionId(),
                current.hasLootOrBeData(),
                current.containerItems()
        ));
    }

    public void applyCreativePick(int outerSlot, String itemId, int count, @Nullable String potionId) {
        if (!SlotRef.isValidOuterSlot(outerSlot) || itemId == null || itemId.isEmpty()) {
            return;
        }
        int resolvedCount = Math.max(1, count);
        List<WireItemStack> containerItems = (resolvedCount == 1 && ClientWireConverter.isShulkerBoxItemId(itemId))
                ? Collections.nCopies(PrinterConstants.SHULKER_SLOT_COUNT, WireItemStack.EMPTY)
                : null;
        WireItemStack created = new WireItemStack(
                false,
                itemId,
                resolvedCount,
                0,
                potionId != null && !potionId.isEmpty() ? potionId : null,
                false,
                containerItems
        );
        updateOuterSlotAuthoritative(outerSlot, created);
    }

    public WireItemStack getPlayerStack(int outerSlot) {
        return playerSlots.getOrDefault(outerSlot, WireItemStack.EMPTY);
    }

    public WireItemStack getStack(SlotRef ref) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            return getPlayerStack(ref.outerSlot());
        }
        Integer token = outerSlotToShulkerToken.get(ref.outerSlot());
        if (token == null) {
            return WireItemStack.EMPTY;
        }
        WireItemStack[] items = shulkerTokenToItems.get(token);
        return items != null ? items[ref.innerSlot()] : WireItemStack.EMPTY;
    }

    public WireItemStack getStackBySlotId(int slotId) {
        SlotRef ref = slotIdToCurrentRef.get(slotId);
        return ref != null ? getStack(ref) : WireItemStack.EMPTY;
    }

    public @Nullable SlotRef resolveSlotRef(int slotId) {
        return slotIdToCurrentRef.get(slotId);
    }

    public @Nullable Integer getSlotId(SlotRef ref) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            return ref.outerSlot();
        }
        Integer token = outerSlotToShulkerToken.get(ref.outerSlot());
        if (token == null) {
            return null;
        }
        int[] ids = shulkerTokenToSlotIds.get(token);
        return ids != null ? ids[ref.innerSlot()] : null;
    }

    public @Nullable SlotRef resolveBorrowedOriginForOuterSlot(int outerSlot) {
        Integer originSlotId = returnTracker.getOriginSlotId(outerSlot);
        return originSlotId != null ? slotIdToCurrentRef.get(originSlotId) : null;
    }

    public @Nullable SlotRef resolveReturnTargetForOuterSlot(int outerSlot) {
        return returnTracker.resolveReturnTarget(outerSlot, slotView, true);
    }

    public @Nullable SlotRef resolveActiveReturnTargetForOuterSlot(int outerSlot) {
        return returnTracker.resolveReturnTarget(outerSlot, slotView, false);
    }

    public @Nullable SlotRef resolvePreBorrowStashTargetForOuterSlot(int outerSlot, @Nullable SlotRef nextSource) {
        return returnTracker.resolvePreBorrowStashTarget(outerSlot, nextSource, slotView);
    }

    public @Nullable SlotRef findEmptySlotInMatchingShulker(
            String itemId,
            int excludedOuterSlot,
            int excludedSourceShulkerOuter
    ) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        SlotRef mixedFallback = null;
        for (Map.Entry<Integer, Integer> entry : outerSlotToShulkerToken.entrySet()) {
            int outer = entry.getKey();
            if (outer == excludedOuterSlot || outer == excludedSourceShulkerOuter) {
                continue;
            }
            WireItemStack[] items = shulkerTokenToItems.get(entry.getValue());
            if (items == null) {
                continue;
            }
            int firstEmptySlot = -1;
            boolean hasMatchingItem = false;
            boolean hasOtherItem = false;
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                WireItemStack inner = items[i];
                if (inner.empty()) {
                    if (firstEmptySlot < 0) {
                        firstEmptySlot = i;
                    }
                } else if (itemId.equals(inner.itemId())) {
                    hasMatchingItem = true;
                } else {
                    hasOtherItem = true;
                }
            }
            if (firstEmptySlot >= 0 && hasMatchingItem) {
                SlotRef candidate = SlotRef.shulkerSlot(outer, firstEmptySlot);
                if (!hasOtherItem) {
                    return candidate;
                }
                if (mixedFallback == null) {
                    mixedFallback = candidate;
                }
            }
        }
        return mixedFallback;
    }

    public int findEmptyMainInventorySlot(int excludedOuterSlot) {
        for (int i = PrinterConstants.HOTBAR_SLOT_COUNT; i < PrinterConstants.PLAYER_MAIN_INV_SIZE; i++) {
            if (i != excludedOuterSlot && getPlayerStack(i).empty()) {
                return i;
            }
        }
        return -1;
    }

    public int findEmptySlotInShulkerAt(int outerSlot) {
        Integer token = outerSlotToShulkerToken.get(outerSlot);
        if (token == null) {
            return -1;
        }
        WireItemStack[] items = shulkerTokenToItems.get(token);
        if (items == null) {
            return -1;
        }
        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
            if (items[i].empty()) {
                return i;
            }
        }
        return -1;
    }

    public Set<Integer> trackedShulkerOuterSlots() {
        return Set.copyOf(outerSlotToShulkerToken.keySet());
    }

    public List<SlotEntry> allEntries() {
        List<SlotEntry> entries = new ArrayList<>(slotIdToCurrentRef.size());
        for (int outer : PLAYER_OUTER_SLOTS) {
            WireItemStack stack = getPlayerStack(outer);
            if (!stack.empty()) {
                entries.add(new SlotEntry(outer, SlotRef.playerSlot(outer), stack));
            }
        }
        for (Map.Entry<Integer, Integer> e : outerSlotToShulkerToken.entrySet()) {
            int outer = e.getKey();
            int token = e.getValue();
            int[] ids = shulkerTokenToSlotIds.get(token);
            WireItemStack[] items = shulkerTokenToItems.get(token);
            if (ids == null || items == null) {
                continue;
            }
            for (int inner = 0; inner < PrinterConstants.SHULKER_SLOT_COUNT; inner++) {
                if (!items[inner].empty()) {
                    entries.add(new SlotEntry(ids[inner], SlotRef.shulkerSlot(outer, inner), items[inner]));
                }
            }
        }
        return entries;
    }

    private void swapPlayerOuterSlots(int slotA, int slotB) {
        WireItemStack stackA = getPlayerStack(slotA);
        WireItemStack stackB = getPlayerStack(slotB);
        playerSlots.put(slotA, stackB);
        playerSlots.put(slotB, stackA);

        Integer tokenA = outerSlotToShulkerToken.remove(slotA);
        Integer tokenB = outerSlotToShulkerToken.remove(slotB);
        if (tokenA != null) {
            outerSlotToShulkerToken.put(slotB, tokenA);
            rebindShulkerRefs(tokenA, slotB);
        }
        if (tokenB != null) {
            outerSlotToShulkerToken.put(slotA, tokenB);
            rebindShulkerRefs(tokenB, slotA);
        }

        returnTracker.onSwap(slotA, stackA.empty(), slotB, stackB.empty());
    }

    private void setRawSlotStack(SlotRef ref, WireItemStack stack) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            playerSlots.put(ref.outerSlot(), stack);
            return;
        }
        Integer token = outerSlotToShulkerToken.get(ref.outerSlot());
        if (token == null) {
            return;
        }
        WireItemStack[] items = shulkerTokenToItems.get(token);
        if (items != null) {
            items[ref.innerSlot()] = stack;
            syncShulkerOuterContainerSnapshot(ref.outerSlot(), token);
        }
    }

    private void syncShulkerOuterContainerSnapshot(int outerSlot, int token) {
        WireItemStack outer = getPlayerStack(outerSlot);
        WireItemStack[] items = shulkerTokenToItems.get(token);
        if (outer.empty() || items == null) {
            return;
        }
        List<WireItemStack> list = new ArrayList<>(PrinterConstants.SHULKER_SLOT_COUNT);
        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
            list.add(items[i]);
        }
        playerSlots.put(outerSlot, new WireItemStack(
                false,
                outer.itemId(),
                outer.count(),
                outer.damage(),
                outer.potionId(),
                outer.hasLootOrBeData(),
                list
        ));
    }

    private static boolean isTrackedShulker(WireItemStack wire) {
        return !wire.empty()
                && wire.count() == 1
                && ClientWireConverter.isShulkerBoxItemId(wire.itemId());
    }

    private void registerNewShulkerAt(int outerSlot, WireItemStack wire) {
        int token = tokenAllocator.getAndIncrement();
        int[] ids = new int[PrinterConstants.SHULKER_SLOT_COUNT];
        WireItemStack[] items = new WireItemStack[PrinterConstants.SHULKER_SLOT_COUNT];
        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
            int id = slotIdAllocator.getAndIncrement();
            ids[i] = id;
            slotIdToCurrentRef.put(id, SlotRef.shulkerSlot(outerSlot, i));
        }
        fillShulkerItems(items, wire);
        outerSlotToShulkerToken.put(outerSlot, token);
        shulkerTokenToSlotIds.put(token, ids);
        shulkerTokenToItems.put(token, items);
    }

    private void unregisterShulkerAt(int outerSlot) {
        Integer token = outerSlotToShulkerToken.remove(outerSlot);
        if (token == null) {
            return;
        }
        int[] ids = shulkerTokenToSlotIds.remove(token);
        shulkerTokenToItems.remove(token);
        if (ids != null) {
            for (int id : ids) {
                slotIdToCurrentRef.remove(id);
                returnTracker.onSlotRemoved(id);
            }
        }
    }

    private void rebindShulkerRefs(int token, int newOuterSlot) {
        int[] ids = shulkerTokenToSlotIds.get(token);
        if (ids == null) {
            return;
        }
        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
            slotIdToCurrentRef.put(ids[i], SlotRef.shulkerSlot(newOuterSlot, i));
        }
    }

    private static void fillShulkerItems(WireItemStack[] dst, WireItemStack shulkerWire) {
        List<WireItemStack> src = shulkerWire.containerItems();
        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
            dst[i] = (src != null && i < src.size() && src.get(i) != null) ? src.get(i) : WireItemStack.EMPTY;
        }
    }
}
