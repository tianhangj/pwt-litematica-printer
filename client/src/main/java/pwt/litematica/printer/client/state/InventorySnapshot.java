package pwt.litematica.printer.client.state;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.SlotReturnTracker;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

/**
 * Logical client inventory snapshot with virtual {@code slotId} allocation,
 * shulker-box migration tracking, and {@code RETURN_FIRST} origin tracking.
 * Supports cheap deep copies for deterministic Tail Replay.
 */
public final class InventorySnapshot {
    private static final int OUTER_SLOT_ARRAY_LEN = PrinterConstants.OFFHAND_SLOT + 1;
    private static final int NO_SHULKER_TOKEN = -1;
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

    @FunctionalInterface
    public interface SlotEntryConsumer {
        void accept(int slotId, SlotRef ref, WireItemStack stack);
    }

    private final AtomicInteger tokenAllocator;
    private final AtomicInteger slotIdAllocator;

    private final WireItemStack[] playerSlots = new WireItemStack[OUTER_SLOT_ARRAY_LEN];
    private final int[] outerSlotToShulkerToken = new int[OUTER_SLOT_ARRAY_LEN];
    private int trackedShulkerCount;
    private final Int2ObjectOpenHashMap<int[]> shulkerTokenToSlotIds = new Int2ObjectOpenHashMap<>(8);
    private final Int2ObjectOpenHashMap<WireItemStack[]> shulkerTokenToItems = new Int2ObjectOpenHashMap<>(8);
    private final Int2ObjectOpenHashMap<SlotRef> shulkerSlotIdToCurrentRef = new Int2ObjectOpenHashMap<>(16);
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
            return SlotRef.isValidOuterSlot(outerSlot) && outerSlotToShulkerToken[outerSlot] != NO_SHULKER_TOKEN;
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
        this(new AtomicInteger(1), new AtomicInteger(100), new SlotReturnTracker(), true);
    }

    private InventorySnapshot(
            AtomicInteger tokenAllocator,
            AtomicInteger slotIdAllocator,
            SlotReturnTracker returnTracker,
            boolean initDefaults
    ) {
        this.tokenAllocator = tokenAllocator;
        this.slotIdAllocator = slotIdAllocator;
        this.returnTracker = returnTracker;
        if (initDefaults) {
            Arrays.fill(playerSlots, WireItemStack.EMPTY);
            Arrays.fill(outerSlotToShulkerToken, NO_SHULKER_TOKEN);
        }
    }

    public InventorySnapshot deepCopy() {
        InventorySnapshot copy = new InventorySnapshot(this.tokenAllocator, this.slotIdAllocator, this.returnTracker.deepCopy(), false);
        System.arraycopy(this.playerSlots, 0, copy.playerSlots, 0, OUTER_SLOT_ARRAY_LEN);
        System.arraycopy(this.outerSlotToShulkerToken, 0, copy.outerSlotToShulkerToken, 0, OUTER_SLOT_ARRAY_LEN);
        copy.trackedShulkerCount = this.trackedShulkerCount;
        if (this.trackedShulkerCount > 0) {
            // int[] slot IDs for a registered shulker token are immutable after creation.
            copy.shulkerTokenToSlotIds.putAll(this.shulkerTokenToSlotIds);
            for (Int2ObjectMap.Entry<WireItemStack[]> e : this.shulkerTokenToItems.int2ObjectEntrySet()) {
                copy.shulkerTokenToItems.put(e.getIntKey(), e.getValue().clone());
            }
            copy.shulkerSlotIdToCurrentRef.putAll(this.shulkerSlotIdToCurrentRef);
        }
        return copy;
    }

    public void clear() {
        Arrays.fill(playerSlots, WireItemStack.EMPTY);
        Arrays.fill(outerSlotToShulkerToken, NO_SHULKER_TOKEN);
        trackedShulkerCount = 0;
        if (!shulkerTokenToSlotIds.isEmpty()) {
            shulkerTokenToSlotIds.clear();
        }
        if (!shulkerTokenToItems.isEmpty()) {
            shulkerTokenToItems.clear();
        }
        if (!shulkerSlotIdToCurrentRef.isEmpty()) {
            shulkerSlotIdToCurrentRef.clear();
        }
        returnTracker.clear();
    }

    public void rebuildFromPlayerInventory(Inventory inv) {
        clear();

        for (int outer : PLAYER_OUTER_SLOTS) {
            ItemStack nativeStack = inv.getItem(outer);
            WireItemStack wire = ClientWireConverter.toWireItemStack(nativeStack, true);
            playerSlots[outer] = wire;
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
        WireItemStack previous = playerSlots[outerSlot];
        playerSlots[outerSlot] = wire;
        returnTracker.onSlotUpdated(outerSlot, previous, wire, preserveBorrowedIfSameItem);

        int existingToken = outerSlotToShulkerToken[outerSlot];
        if (isTrackedShulker(wire)) {
            if (existingToken != NO_SHULKER_TOKEN) {
                WireItemStack[] items = shulkerTokenToItems.get(existingToken);
                if (items != null) {
                    int[] ids = shulkerTokenToSlotIds.get(existingToken);
                    List<WireItemStack> src = wire.containerItems();
                    for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                        WireItemStack prev = items[i];
                        WireItemStack next = (src != null && i < src.size() && src.get(i) != null) ? src.get(i) : WireItemStack.EMPTY;
                        items[i] = next;
                        if (ids != null) {
                            returnTracker.onSlotUpdated(ids[i], prev, next, preserveBorrowedIfSameItem);
                        }
                    }
                }
            } else {
                registerNewShulkerAt(outerSlot, wire);
            }
        } else if (existingToken != NO_SHULKER_TOKEN) {
            unregisterShulkerAt(outerSlot);
        }
    }

    public void updateSlotRefAuthoritative(SlotRef ref, WireItemStack wire) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            updateOuterSlotAuthoritative(ref.outerSlot(), wire);
            return;
        }
        int token = outerSlotToShulkerToken[ref.outerSlot()];
        if (token == NO_SHULKER_TOKEN) {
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
        int idA = getSlotIdOrNeg(slotA);
        int idB = getSlotIdOrNeg(slotB);
        boolean emptyA = stackA.empty();
        boolean emptyB = stackB.empty();

        setRawSlotStack(slotA, stackB);
        setRawSlotStack(slotB, stackA);

        if (idA >= 0 && idB >= 0) {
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
        int idA = getSlotIdOrNeg(slotA);
        setRawSlotStack(slotA, nextA);
        setRawSlotStack(slotB, nextB);
        if (newCountA <= 0 && idA >= 0) {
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
            playerSlots[outerSlot] = updated;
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
        playerSlots[outerSlot] = new WireItemStack(
                false,
                current.itemId(),
                current.count(),
                current.damage() + damageDelta,
                current.potionId(),
                current.hasLootOrBeData(),
                current.containerItems()
        );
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
        return SlotRef.isValidOuterSlot(outerSlot) ? playerSlots[outerSlot] : WireItemStack.EMPTY;
    }

    public WireItemStack getStack(SlotRef ref) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            return playerSlots[ref.outerSlot()];
        }
        int token = outerSlotToShulkerToken[ref.outerSlot()];
        if (token == NO_SHULKER_TOKEN) {
            return WireItemStack.EMPTY;
        }
        WireItemStack[] items = shulkerTokenToItems.get(token);
        return items != null ? items[ref.innerSlot()] : WireItemStack.EMPTY;
    }

    public WireItemStack getStackBySlotId(int slotId) {
        SlotRef ref = resolveSlotRef(slotId);
        return ref != null ? getStack(ref) : WireItemStack.EMPTY;
    }

    public @Nullable SlotRef resolveSlotRef(int slotId) {
        if (SlotRef.isValidOuterSlot(slotId)) {
            return SlotRef.playerSlot(slotId);
        }
        return trackedShulkerCount > 0 ? shulkerSlotIdToCurrentRef.get(slotId) : null;
    }

    public int getSlotIdOrNeg(SlotRef ref) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            return ref.outerSlot();
        }
        int token = outerSlotToShulkerToken[ref.outerSlot()];
        if (token == NO_SHULKER_TOKEN) {
            return -1;
        }
        int[] ids = shulkerTokenToSlotIds.get(token);
        return ids != null ? ids[ref.innerSlot()] : -1;
    }

    public @Nullable Integer getSlotId(SlotRef ref) {
        int id = getSlotIdOrNeg(ref);
        return id >= 0 ? id : null;
    }

    public @Nullable SlotRef resolveBorrowedOriginForOuterSlot(int outerSlot) {
        Integer originSlotId = returnTracker.getOriginSlotId(outerSlot);
        return originSlotId != null ? resolveSlotRef(originSlotId) : null;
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
        if (trackedShulkerCount == 0 || itemId == null || itemId.isEmpty()) {
            return null;
        }
        SlotRef mixedFallback = null;
        for (int outer : PLAYER_OUTER_SLOTS) {
            int token = outerSlotToShulkerToken[outer];
            if (token == NO_SHULKER_TOKEN || outer == excludedOuterSlot || outer == excludedSourceShulkerOuter) {
                continue;
            }
            WireItemStack[] items = shulkerTokenToItems.get(token);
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
            if (i != excludedOuterSlot && playerSlots[i].empty()) {
                return i;
            }
        }
        return -1;
    }

    public int findEmptySlotInShulkerAt(int outerSlot) {
        if (!SlotRef.isValidOuterSlot(outerSlot)) {
            return -1;
        }
        int token = outerSlotToShulkerToken[outerSlot];
        if (token == NO_SHULKER_TOKEN) {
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

    public boolean hasTrackedShulkers() {
        return trackedShulkerCount > 0;
    }

    public void forEachTrackedShulkerOuterSlot(IntConsumer consumer) {
        if (trackedShulkerCount == 0) {
            return;
        }
        for (int outer : PLAYER_OUTER_SLOTS) {
            if (outerSlotToShulkerToken[outer] != NO_SHULKER_TOKEN) {
                consumer.accept(outer);
            }
        }
    }

    public Set<Integer> trackedShulkerOuterSlots() {
        if (trackedShulkerCount == 0) {
            return Set.of();
        }
        Set<Integer> result = new HashSet<>(trackedShulkerCount * 2);
        for (int outer : PLAYER_OUTER_SLOTS) {
            if (outerSlotToShulkerToken[outer] != NO_SHULKER_TOKEN) {
                result.add(outer);
            }
        }
        return result;
    }

    public void forEachNonEmptyEntry(SlotEntryConsumer consumer) {
        for (int outer : PLAYER_OUTER_SLOTS) {
            WireItemStack stack = playerSlots[outer];
            if (!stack.empty()) {
                consumer.accept(outer, SlotRef.playerSlot(outer), stack);
            }
        }
        if (trackedShulkerCount == 0) {
            return;
        }
        for (int outer : PLAYER_OUTER_SLOTS) {
            int token = outerSlotToShulkerToken[outer];
            if (token == NO_SHULKER_TOKEN) {
                continue;
            }
            int[] ids = shulkerTokenToSlotIds.get(token);
            WireItemStack[] items = shulkerTokenToItems.get(token);
            if (ids == null || items == null) {
                continue;
            }
            for (int inner = 0; inner < PrinterConstants.SHULKER_SLOT_COUNT; inner++) {
                WireItemStack stack = items[inner];
                if (!stack.empty()) {
                    consumer.accept(ids[inner], SlotRef.shulkerSlot(outer, inner), stack);
                }
            }
        }
    }

    public boolean hasMatchingItem(String itemId, Predicate<WireItemStack> predicate) {
        if (itemId == null || itemId.isEmpty()) {
            return false;
        }
        for (int outer : PLAYER_OUTER_SLOTS) {
            WireItemStack stack = playerSlots[outer];
            if (!stack.empty() && itemId.equals(stack.itemId()) && predicate.test(stack)) {
                return true;
            }
        }
        if (trackedShulkerCount == 0) {
            return false;
        }
        for (int outer : PLAYER_OUTER_SLOTS) {
            int token = outerSlotToShulkerToken[outer];
            if (token == NO_SHULKER_TOKEN) {
                continue;
            }
            WireItemStack[] items = shulkerTokenToItems.get(token);
            if (items == null) {
                continue;
            }
            for (int inner = 0; inner < PrinterConstants.SHULKER_SLOT_COUNT; inner++) {
                WireItemStack stack = items[inner];
                if (!stack.empty() && itemId.equals(stack.itemId()) && predicate.test(stack)) {
                    return true;
                }
            }
        }
        return false;
    }

    public int countMatchingItem(String itemId, Predicate<WireItemStack> predicate) {
        if (itemId == null || itemId.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (int outer : PLAYER_OUTER_SLOTS) {
            WireItemStack stack = playerSlots[outer];
            if (!stack.empty() && itemId.equals(stack.itemId()) && predicate.test(stack)) {
                total += stack.count();
            }
        }
        if (trackedShulkerCount == 0) {
            return total;
        }
        for (int outer : PLAYER_OUTER_SLOTS) {
            int token = outerSlotToShulkerToken[outer];
            if (token == NO_SHULKER_TOKEN) {
                continue;
            }
            WireItemStack[] items = shulkerTokenToItems.get(token);
            if (items == null) {
                continue;
            }
            for (int inner = 0; inner < PrinterConstants.SHULKER_SLOT_COUNT; inner++) {
                WireItemStack stack = items[inner];
                if (!stack.empty() && itemId.equals(stack.itemId()) && predicate.test(stack)) {
                    total += stack.count();
                }
            }
        }
        return total;
    }

    public List<SlotEntry> allEntries() {
        List<SlotEntry> entries = new ArrayList<>(PLAYER_OUTER_SLOTS.length + shulkerSlotIdToCurrentRef.size());
        forEachNonEmptyEntry((slotId, ref, stack) -> entries.add(new SlotEntry(slotId, ref, stack)));
        return entries;
    }

    private void swapPlayerOuterSlots(int slotA, int slotB) {
        WireItemStack stackA = playerSlots[slotA];
        WireItemStack stackB = playerSlots[slotB];
        playerSlots[slotA] = stackB;
        playerSlots[slotB] = stackA;

        int tokenA = outerSlotToShulkerToken[slotA];
        int tokenB = outerSlotToShulkerToken[slotB];
        outerSlotToShulkerToken[slotA] = tokenB;
        outerSlotToShulkerToken[slotB] = tokenA;
        if (tokenA != NO_SHULKER_TOKEN) {
            rebindShulkerRefs(tokenA, slotB);
        }
        if (tokenB != NO_SHULKER_TOKEN) {
            rebindShulkerRefs(tokenB, slotA);
        }

        returnTracker.onSwap(slotA, stackA.empty(), slotB, stackB.empty());
    }

    private void setRawSlotStack(SlotRef ref, WireItemStack stack) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            playerSlots[ref.outerSlot()] = stack;
            return;
        }
        int token = outerSlotToShulkerToken[ref.outerSlot()];
        if (token == NO_SHULKER_TOKEN) {
            return;
        }
        WireItemStack[] items = shulkerTokenToItems.get(token);
        if (items != null) {
            items[ref.innerSlot()] = stack;
            syncShulkerOuterContainerSnapshot(ref.outerSlot(), token);
        }
    }

    private void syncShulkerOuterContainerSnapshot(int outerSlot, int token) {
        WireItemStack outer = playerSlots[outerSlot];
        WireItemStack[] items = shulkerTokenToItems.get(token);
        if (outer.empty() || items == null) {
            return;
        }
        playerSlots[outerSlot] = new WireItemStack(
                false,
                outer.itemId(),
                outer.count(),
                outer.damage(),
                outer.potionId(),
                outer.hasLootOrBeData(),
                Arrays.asList(items)
        );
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
            shulkerSlotIdToCurrentRef.put(id, SlotRef.shulkerSlot(outerSlot, i));
        }
        fillShulkerItems(items, wire);
        outerSlotToShulkerToken[outerSlot] = token;
        trackedShulkerCount++;
        shulkerTokenToSlotIds.put(token, ids);
        shulkerTokenToItems.put(token, items);
    }

    private void unregisterShulkerAt(int outerSlot) {
        int token = outerSlotToShulkerToken[outerSlot];
        if (token == NO_SHULKER_TOKEN) {
            return;
        }
        outerSlotToShulkerToken[outerSlot] = NO_SHULKER_TOKEN;
        trackedShulkerCount--;
        int[] ids = shulkerTokenToSlotIds.remove(token);
        shulkerTokenToItems.remove(token);
        if (ids != null) {
            for (int id : ids) {
                shulkerSlotIdToCurrentRef.remove(id);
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
            shulkerSlotIdToCurrentRef.put(ids[i], SlotRef.shulkerSlot(newOuterSlot, i));
        }
    }

    private static void fillShulkerItems(WireItemStack[] dst, WireItemStack shulkerWire) {
        List<WireItemStack> src = shulkerWire.containerItems();
        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
            dst[i] = (src != null && i < src.size() && src.get(i) != null) ? src.get(i) : WireItemStack.EMPTY;
        }
    }
}
