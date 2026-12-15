package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.logic.SlotReturnTracker;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlotReturnTrackerTest {
    private static final class TestInventoryModel implements SlotReturnTracker.SlotView {
        private final SlotReturnTracker tracker = new SlotReturnTracker();
        private final Map<Integer, WireItemStack> outer = new HashMap<>();
        private final Map<Integer, WireItemStack[]> shulkers = new HashMap<>();
        private final Map<Integer, Integer> shulkerOuterToBaseId = new HashMap<>();
        private final Map<Integer, SlotRef> idToRef = new HashMap<>();
        private int nextInnerId = 100;

        TestInventoryModel() {
            for (int i = 0; i < PrinterConstants.PLAYER_MAIN_INV_SIZE; i++) {
                outer.put(i, WireItemStack.EMPTY);
                idToRef.put(i, SlotRef.playerSlot(i));
            }
            outer.put(PrinterConstants.OFFHAND_SLOT, WireItemStack.EMPTY);
            idToRef.put(PrinterConstants.OFFHAND_SLOT, SlotRef.playerSlot(PrinterConstants.OFFHAND_SLOT));
        }

        void setOuter(int slot, WireItemStack stack) {
            outer.put(slot, stack);
        }

        void addShulker(int outerSlot, WireItemStack... initialItems) {
            outer.put(outerSlot, WireItemStack.of("minecraft:shulker_box", 1));
            WireItemStack[] items = new WireItemStack[PrinterConstants.SHULKER_SLOT_COUNT];
            int baseId = nextInnerId;
            nextInnerId += PrinterConstants.SHULKER_SLOT_COUNT;
            shulkers.put(outerSlot, items);
            shulkerOuterToBaseId.put(outerSlot, baseId);
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                items[i] = i < initialItems.length && initialItems[i] != null ? initialItems[i] : WireItemStack.EMPTY;
                idToRef.put(baseId + i, SlotRef.shulkerSlot(outerSlot, i));
            }
        }

        void removeShulker(int outerSlot) {
            outer.put(outerSlot, WireItemStack.EMPTY);
            shulkers.remove(outerSlot);
            Integer baseId = shulkerOuterToBaseId.remove(outerSlot);
            if (baseId != null) {
                for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                    idToRef.remove(baseId + i);
                    tracker.onSlotRemoved(baseId + i);
                }
            }
        }

        int slotId(SlotRef ref) {
            if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
                return ref.outerSlot();
            }
            return shulkerOuterToBaseId.get(ref.outerSlot()) + ref.innerSlot();
        }

        void swap(SlotRef a, SlotRef b) {
            WireItemStack sa = getStack(a);
            WireItemStack sb = getStack(b);
            setRaw(a, sb);
            setRaw(b, sa);
            tracker.onSwap(slotId(a), sa.empty(), slotId(b), sb.empty());
        }

        private void setRaw(SlotRef ref, WireItemStack stack) {
            if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
                outer.put(ref.outerSlot(), stack);
            } else {
                shulkers.get(ref.outerSlot())[ref.innerSlot()] = stack;
            }
        }

        @Override
        public WireItemStack getStack(SlotRef ref) {
            if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
                return outer.getOrDefault(ref.outerSlot(), WireItemStack.EMPTY);
            }
            WireItemStack[] items = shulkers.get(ref.outerSlot());
            return items != null ? items[ref.innerSlot()] : WireItemStack.EMPTY;
        }

        @Override
        public SlotRef resolveSlotRef(int slotId) {
            return idToRef.get(slotId);
        }

        @Override
        public boolean isTrackedShulkerOuter(int outerSlot) {
            return shulkers.containsKey(outerSlot);
        }

        @Override
        public boolean isShulkerBox(WireItemStack stack) {
            return !stack.empty() && stack.itemId().contains("shulker_box");
        }

        @Override
        public int findEmptySlotInShulkerAt(int outerSlot) {
            WireItemStack[] items = shulkers.get(outerSlot);
            if (items == null) {
                return -1;
            }
            for (int i = 0; i < items.length; i++) {
                if (items[i].empty()) {
                    return i;
                }
            }
            return -1;
        }

        @Override
        public int findEmptyMainInventorySlot(int excludedOuterSlot) {
            for (int i = PrinterConstants.HOTBAR_SLOT_COUNT; i < PrinterConstants.PLAYER_MAIN_INV_SIZE; i++) {
                if (i != excludedOuterSlot && outer.getOrDefault(i, WireItemStack.EMPTY).empty()) {
                    return i;
                }
            }
            return -1;
        }

        @Override
        public SlotRef findEmptySlotInMatchingShulker(
                String itemId,
                int excludedOuterSlot,
                int excludedSourceShulkerOuter
        ) {
            SlotRef mixedFallback = null;
            for (Map.Entry<Integer, WireItemStack[]> entry : shulkers.entrySet()) {
                int outerSlot = entry.getKey();
                if (outerSlot == excludedOuterSlot || outerSlot == excludedSourceShulkerOuter) {
                    continue;
                }
                WireItemStack[] items = entry.getValue();
                int firstEmpty = -1;
                boolean hasMatch = false;
                boolean hasOther = false;
                for (int i = 0; i < items.length; i++) {
                    if (items[i].empty()) {
                        if (firstEmpty < 0) {
                            firstEmpty = i;
                        }
                    } else if (itemId.equals(items[i].itemId())) {
                        hasMatch = true;
                    } else {
                        hasOther = true;
                    }
                }
                if (firstEmpty >= 0 && hasMatch) {
                    SlotRef candidate = SlotRef.shulkerSlot(outerSlot, firstEmpty);
                    if (!hasOther) {
                        return candidate;
                    }
                    if (mixedFallback == null) {
                        mixedFallback = candidate;
                    }
                }
            }
            return mixedFallback;
        }
    }

    @Test
    void borrowFromShulkerIntoEmptyHotbarAndReturn() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 2);
        inv.addShulker(9, WireItemStack.EMPTY, WireItemStack.EMPTY, WireItemStack.of("minecraft:stone", 64));

        inv.swap(shulkerSlot, SlotRef.playerSlot(0));
        assertTrue(inv.tracker.isDisplaced(0));
        assertEquals(shulkerSlot, inv.tracker.resolveReturnTarget(0, inv));

        inv.swap(SlotRef.playerSlot(0), shulkerSlot);
        assertFalse(inv.tracker.isDisplaced(0));
        assertTrue(inv.getStack(SlotRef.playerSlot(0)).empty());
        assertEquals("minecraft:stone", inv.getStack(shulkerSlot).itemId());
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void borrowFromShulkerIntoNonEmptyHotbarReturnsDisplacedPickaxe() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 0);
        inv.setOuter(0, WireItemStack.of("minecraft:diamond_pickaxe", 1));
        inv.addShulker(9, WireItemStack.of("minecraft:stone", 64), WireItemStack.EMPTY);

        inv.swap(shulkerSlot, SlotRef.playerSlot(0));
        assertEquals("minecraft:stone", inv.getStack(SlotRef.playerSlot(0)).itemId());
        assertEquals("minecraft:diamond_pickaxe", inv.getStack(shulkerSlot).itemId());

        // Must target original shulkerSlot (NOT inner slot 1!) so pickaxe returns to hotbar.
        assertEquals(shulkerSlot, inv.tracker.resolveReturnTarget(0, inv));

        inv.swap(SlotRef.playerSlot(0), shulkerSlot);
        assertEquals("minecraft:diamond_pickaxe", inv.getStack(SlotRef.playerSlot(0)).itemId());
        assertEquals("minecraft:stone", inv.getStack(shulkerSlot).itemId());
        assertFalse(inv.tracker.isDisplaced(0));
        assertFalse(inv.tracker.isDisplaced(inv.slotId(shulkerSlot)));
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void borrowFromPlayerMainInventoryReturnsCleanly() {
        TestInventoryModel inv = new TestInventoryModel();
        inv.setOuter(0, WireItemStack.of("minecraft:diamond_pickaxe", 1));
        inv.setOuter(10, WireItemStack.of("minecraft:oak_planks", 64));

        inv.swap(SlotRef.playerSlot(10), SlotRef.playerSlot(0));
        assertEquals(SlotRef.playerSlot(10), inv.tracker.resolveReturnTarget(0, inv));

        inv.swap(SlotRef.playerSlot(0), SlotRef.playerSlot(10));
        assertEquals("minecraft:diamond_pickaxe", inv.getStack(SlotRef.playerSlot(0)).itemId());
        assertEquals("minecraft:oak_planks", inv.getStack(SlotRef.playerSlot(10)).itemId());
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void depletedBorrowedStackRestoresDisplacedOriginalHotbarItem() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 0);
        inv.setOuter(0, WireItemStack.of("minecraft:diamond_pickaxe", 1));
        inv.addShulker(9, WireItemStack.of("minecraft:stone", 1));

        inv.swap(shulkerSlot, SlotRef.playerSlot(0));
        // Simulate placing the last stone in hotbar 0
        WireItemStack prev = inv.getStack(SlotRef.playerSlot(0));
        inv.setOuter(0, WireItemStack.EMPTY);
        inv.tracker.onSlotUpdated(0, prev, WireItemStack.EMPTY, false);

        assertEquals(shulkerSlot, inv.tracker.resolveReturnTarget(0, inv));
        inv.swap(SlotRef.playerSlot(0), shulkerSlot);
        assertEquals("minecraft:diamond_pickaxe", inv.getStack(SlotRef.playerSlot(0)).itemId());
        assertTrue(inv.getStack(shulkerSlot).empty());
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void unwindsMultiSwapChainWithoutPingPong() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 0);
        inv.setOuter(0, WireItemStack.of("minecraft:diamond_pickaxe", 1));
        inv.setOuter(10, WireItemStack.of("minecraft:stone", 64));
        inv.setOuter(11, WireItemStack.of("minecraft:granite", 64));
        inv.addShulker(9, WireItemStack.of("minecraft:sand", 64));

        // Simulate SWAP mode borrowing sequentially through hotbar 0
        inv.swap(SlotRef.playerSlot(10), SlotRef.playerSlot(0));
        inv.swap(SlotRef.playerSlot(11), SlotRef.playerSlot(0));
        inv.swap(shulkerSlot, SlotRef.playerSlot(0));

        int steps = 0;
        SlotRef target;
        while ((target = inv.tracker.resolveReturnTarget(0, inv)) != null && steps < 10) {
            inv.swap(SlotRef.playerSlot(0), target);
            steps++;
        }

        assertEquals(3, steps);
        assertEquals("minecraft:diamond_pickaxe", inv.getStack(SlotRef.playerSlot(0)).itemId());
        assertEquals("minecraft:stone", inv.getStack(SlotRef.playerSlot(10)).itemId());
        assertEquals("minecraft:granite", inv.getStack(SlotRef.playerSlot(11)).itemId());
        assertEquals("minecraft:sand", inv.getStack(shulkerSlot).itemId());
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void occupiedNonDisplacedOriginFallsBackToEmptySlotWithoutPingPong() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot0 = SlotRef.shulkerSlot(9, 0);
        SlotRef shulkerSlot1 = SlotRef.shulkerSlot(9, 1);
        inv.addShulker(9, WireItemStack.of("minecraft:stone", 64), WireItemStack.EMPTY);

        inv.swap(shulkerSlot0, SlotRef.playerSlot(0));
        // Something unrelated (non-displaced) is placed into shulkerSlot0 externally
        inv.shulkers.get(9)[0] = WireItemStack.of("minecraft:dirt", 16);
        inv.tracker.onSlotUpdated(inv.slotId(shulkerSlot0), WireItemStack.EMPTY, WireItemStack.of("minecraft:dirt", 16), false);

        // Must fall back to empty slot in same shulker, not ping-pong with dirt
        assertEquals(shulkerSlot1, inv.tracker.resolveReturnTarget(0, inv));
        inv.swap(SlotRef.playerSlot(0), shulkerSlot1);
        assertTrue(inv.getStack(SlotRef.playerSlot(0)).empty());
        assertEquals("minecraft:stone", inv.getStack(shulkerSlot1).itemId());
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void shulkerRemovalCleansUpDeadOriginReferences() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 0);
        inv.addShulker(9, WireItemStack.of("minecraft:stone", 64));

        inv.swap(shulkerSlot, SlotRef.playerSlot(0));
        assertTrue(inv.tracker.isDisplaced(0));

        inv.removeShulker(9);
        assertFalse(inv.tracker.isDisplaced(0));
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void bucketAndPotionTransformPreservesOriginWhileReplacementClearsIt() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 0);
        inv.addShulker(9, WireItemStack.of("minecraft:water_bucket", 1));
        inv.swap(shulkerSlot, SlotRef.playerSlot(0));

        WireItemStack waterBucket = inv.getStack(SlotRef.playerSlot(0));
        WireItemStack emptyBucket = WireItemStack.of("minecraft:bucket", 1);
        inv.setOuter(0, emptyBucket);
        inv.tracker.onSlotUpdated(0, waterBucket, emptyBucket, true);
        assertEquals(shulkerSlot, inv.tracker.resolveReturnTarget(0, inv));

        // Unrelated replacement clears origin
        WireItemStack dirt = WireItemStack.of("minecraft:dirt", 1);
        inv.setOuter(0, dirt);
        inv.tracker.onSlotUpdated(0, emptyBucket, dirt, true);
        assertNull(inv.tracker.resolveReturnTarget(0, inv));

        // Potion -> glass_bottle also preserves origin
        SlotRef potionOrigin = SlotRef.playerSlot(12);
        inv.setOuter(12, WireItemStack.of("minecraft:potion", 1));
        inv.setOuter(0, WireItemStack.EMPTY);
        inv.swap(potionOrigin, SlotRef.playerSlot(0));
        WireItemStack bottle = WireItemStack.of("minecraft:glass_bottle", 1);
        inv.setOuter(0, bottle);
        inv.tracker.onSlotUpdated(0, WireItemStack.of("minecraft:potion", 1), bottle, true);
        assertEquals(potionOrigin, inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void preventsReturningShulkerBoxIntoShulkerSlot() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerInner = SlotRef.shulkerSlot(9, 0);
        inv.addShulker(9, WireItemStack.of("minecraft:stone", 64));

        // Borrow stone from shulker 9 into hotbar 0
        inv.swap(shulkerInner, SlotRef.playerSlot(0));
        // If hotbar 0 is somehow replaced by a shulker box while still retaining origin (synthetic guard test)
        inv.setOuter(0, WireItemStack.of("minecraft:shulker_box", 1));
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }

    @Test
    void pullHomeWhenEmptyFalseSkipsEmptyHotbarWhileTrueRestoresOnDisable() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 0);
        inv.setOuter(0, WireItemStack.of("minecraft:diamond_pickaxe", 1));
        inv.addShulker(9, WireItemStack.of("minecraft:stone", 1));

        inv.swap(shulkerSlot, SlotRef.playerSlot(0));
        WireItemStack prev = inv.getStack(SlotRef.playerSlot(0));
        inv.setOuter(0, WireItemStack.EMPTY);
        inv.tracker.onSlotUpdated(0, prev, WireItemStack.EMPTY, false);

        assertNull(inv.tracker.resolveReturnTarget(0, inv, false));
        assertEquals(shulkerSlot, inv.tracker.resolveReturnTarget(0, inv, true));
    }

    @Test
    void preBorrowStashReturnsUntrackedCarpetToPureMatchingShulker() {
        TestInventoryModel inv = new TestInventoryModel();
        inv.setOuter(0, WireItemStack.of("minecraft:white_carpet", 19));
        // Shulker 9 has white_carpet with slot 0 empty
        inv.addShulker(9, WireItemStack.EMPTY, WireItemStack.of("minecraft:white_carpet", 64));
        // Shulker 10 has pink_carpet (next source)
        inv.addShulker(10, WireItemStack.of("minecraft:pink_carpet", 64));

        SlotRef pinkSource = SlotRef.shulkerSlot(10, 0);
        SlotRef stashTarget = inv.tracker.resolvePreBorrowStashTarget(0, pinkSource, inv);
        assertEquals(SlotRef.shulkerSlot(9, 0), stashTarget);

        inv.swap(SlotRef.playerSlot(0), stashTarget);
        assertTrue(inv.getStack(SlotRef.playerSlot(0)).empty());
        assertEquals("minecraft:white_carpet", inv.getStack(SlotRef.shulkerSlot(9, 0)).itemId());
        // Pink shulker remains uncontaminated when borrowing next
        inv.swap(pinkSource, SlotRef.playerSlot(0));
        assertEquals("minecraft:pink_carpet", inv.getStack(SlotRef.playerSlot(0)).itemId());
        assertTrue(inv.getStack(pinkSource).empty());
    }

    @Test
    void preBorrowStashMovesUntrackedPickaxeToBackpackAndRestoresOnDisable() {
        TestInventoryModel inv = new TestInventoryModel();
        inv.setOuter(0, WireItemStack.of("minecraft:diamond_pickaxe", 1));
        inv.addShulker(9, WireItemStack.of("minecraft:pink_carpet", 64));

        SlotRef pinkSource = SlotRef.shulkerSlot(9, 0);
        SlotRef stashTarget = inv.tracker.resolvePreBorrowStashTarget(0, pinkSource, inv);
        assertEquals(SlotRef.playerSlot(10), stashTarget);
        inv.swap(SlotRef.playerSlot(0), stashTarget);
        assertEquals("minecraft:diamond_pickaxe", inv.getStack(SlotRef.playerSlot(10)).itemId());

        // Borrow pink_carpet into empty hotbar 0
        inv.swap(pinkSource, SlotRef.playerSlot(0));
        assertEquals("minecraft:pink_carpet", inv.getStack(SlotRef.playerSlot(0)).itemId());

        // Disable-time restoration unwinds pink_carpet back to shulker 9 and pickaxe back to hotbar 0
        int steps = 0;
        SlotRef target;
        while ((target = inv.tracker.resolveReturnTarget(0, inv, true)) != null && steps < 10) {
            inv.swap(SlotRef.playerSlot(0), target);
            steps++;
        }
        assertEquals(2, steps);
        assertEquals("minecraft:diamond_pickaxe", inv.getStack(SlotRef.playerSlot(0)).itemId());
        assertEquals("minecraft:pink_carpet", inv.getStack(pinkSource).itemId());
    }

    @Test
    void preBorrowStashReturnsNullWhenBackpackFullAndNoMatchingShulkerEmptySlot() {
        TestInventoryModel inv = new TestInventoryModel();
        inv.setOuter(0, WireItemStack.of("minecraft:diamond_pickaxe", 1));
        inv.addShulker(9, WireItemStack.of("minecraft:pink_carpet", 64));
        for (int i = PrinterConstants.HOTBAR_SLOT_COUNT; i < PrinterConstants.PLAYER_MAIN_INV_SIZE; i++) {
            if (i != 9) {
                inv.setOuter(i, WireItemStack.of("minecraft:cobblestone", 64));
            }
        }
        assertNull(inv.tracker.resolvePreBorrowStashTarget(0, SlotRef.shulkerSlot(9, 0), inv));
    }

    @Test
    void mergeEmptiedSourceClearsDisplacementOrigin() {
        TestInventoryModel inv = new TestInventoryModel();
        SlotRef shulkerSlot = SlotRef.shulkerSlot(9, 0);
        inv.addShulker(9, WireItemStack.of("minecraft:stone", 16));

        inv.swap(shulkerSlot, SlotRef.playerSlot(0));
        assertTrue(inv.tracker.isDisplaced(0));

        inv.setOuter(0, WireItemStack.EMPTY);
        inv.tracker.onMergeEmptiedSource(0);
        assertFalse(inv.tracker.isDisplaced(0));
        assertNull(inv.tracker.resolveReturnTarget(0, inv));
    }
}
