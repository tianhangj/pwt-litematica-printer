package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.logic.IdleMergePlanner;
import pwt.litematica.printer.common.logic.SlotExtractionOrder;
import pwt.litematica.printer.common.wire.SlotRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdleMergeAndExtractionOrderTest {
    @Test
    void extractionOrderPrefersPlayerInvBackToFrontThenShulkersBackToFront() {
        SlotRef main35 = SlotRef.playerSlot(35);
        SlotRef main9 = SlotRef.playerSlot(9);
        SlotRef hotbar8 = SlotRef.playerSlot(8);
        SlotRef hotbar0 = SlotRef.playerSlot(0);
        SlotRef offhand = SlotRef.playerSlot(PrinterConstants.OFFHAND_SLOT);
        SlotRef shulker35Inner26 = SlotRef.shulkerSlot(35, 26);
        SlotRef shulker35Inner0 = SlotRef.shulkerSlot(35, 0);
        SlotRef shulker9Inner26 = SlotRef.shulkerSlot(9, 26);
        SlotRef shulkerOffhandInner26 = SlotRef.shulkerSlot(PrinterConstants.OFFHAND_SLOT, 26);

        assertTrue(SlotExtractionOrder.compare(main35, main9) < 0);
        assertTrue(SlotExtractionOrder.compare(main9, hotbar8) < 0);
        assertTrue(SlotExtractionOrder.compare(hotbar8, hotbar0) < 0);
        assertTrue(SlotExtractionOrder.compare(hotbar0, offhand) < 0);
        assertTrue(SlotExtractionOrder.compare(offhand, shulker35Inner26) < 0);
        assertTrue(SlotExtractionOrder.compare(shulker35Inner26, shulker35Inner0) < 0);
        assertTrue(SlotExtractionOrder.compare(shulker35Inner0, shulker9Inner26) < 0);
        assertTrue(SlotExtractionOrder.compare(shulker9Inner26, shulkerOffhandInner26) < 0);
    }

    @Test
    void idleMergePrefersSameShulkerBackToFrontAndPlayerInvBackToFront() {
        List<IdleMergePlanner.StackCandidate> shulkerCandidates = List.of(
                new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(9, 0), 1, 10, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(9, 5), 1, 12, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(9, 20), 1, 8, 64, true)
        );
        IdleMergePlanner.MergePlan shulkerPlan = IdleMergePlanner.findNextMergePair(
                shulkerCandidates, 0, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD, null
        );
        assertNotNull(shulkerPlan);
        assertEquals(SlotRef.shulkerSlot(9, 20), shulkerPlan.slotA());
        assertEquals(SlotRef.shulkerSlot(9, 0), shulkerPlan.slotB());

        List<IdleMergePlanner.StackCandidate> invCandidates = List.of(
                new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(2), 1, 20, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(12), 1, 10, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(30), 1, 5, 64, true)
        );
        IdleMergePlanner.MergePlan invPlan = IdleMergePlanner.findNextMergePair(
                invCandidates, 0, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD, null
        );
        assertNotNull(invPlan);
        assertEquals(SlotRef.playerSlot(30), invPlan.slotA());
        assertEquals(SlotRef.playerSlot(2), invPlan.slotB());
    }

    @Test
    void idleMergeTopsUpPreferredHotbarCrossShulkerAndMainInvIntoShulker() {
        List<IdleMergePlanner.StackCandidate> hotbarTopUp = List.of(
                new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(0), 1, 40, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(18), 1, 16, 64, true)
        );
        IdleMergePlanner.MergePlan hotbarPlan = IdleMergePlanner.findNextMergePair(
                hotbarTopUp, 0, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD, null
        );
        assertNotNull(hotbarPlan);
        assertEquals(SlotRef.playerSlot(18), hotbarPlan.slotA());
        assertEquals(SlotRef.playerSlot(0), hotbarPlan.slotB());

        List<IdleMergePlanner.StackCandidate> shulkerToHotbar = List.of(
                new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(3), 1, 25, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(10, 4), 1, 15, 64, true)
        );
        IdleMergePlanner.MergePlan shulkerToHotbarPlan = IdleMergePlanner.findNextMergePair(
                shulkerToHotbar, 3, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD, null
        );
        assertNotNull(shulkerToHotbarPlan);
        assertEquals(SlotRef.shulkerSlot(10, 4), shulkerToHotbarPlan.slotA());
        assertEquals(SlotRef.playerSlot(3), shulkerToHotbarPlan.slotB());

        List<IdleMergePlanner.StackCandidate> mainToShulker = List.of(
                new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(20), 1, 12, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(9, 2), 1, 40, 64, true)
        );
        IdleMergePlanner.MergePlan mainToShulkerPlan = IdleMergePlanner.findNextMergePair(
                mainToShulker, 0, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD, null
        );
        assertNotNull(mainToShulkerPlan);
        assertEquals(SlotRef.playerSlot(20), mainToShulkerPlan.slotA());
        assertEquals(SlotRef.shulkerSlot(9, 2), mainToShulkerPlan.slotB());

        List<IdleMergePlanner.StackCandidate> crossShulker = List.of(
                new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(9, 1), 1, 20, 64, true),
                new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(20, 4), 1, 10, 64, true)
        );
        IdleMergePlanner.MergePlan crossPlan = IdleMergePlanner.findNextMergePair(
                crossShulker, 0, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD, null
        );
        assertNotNull(crossPlan);
        assertEquals(SlotRef.shulkerSlot(20, 4), crossPlan.slotA());
        assertEquals(SlotRef.shulkerSlot(9, 1), crossPlan.slotB());
    }

    @Test
    void idleMergeRespectsThresholdsGroupsShulkerSafetyCooldownAndTerminates() {
        // Both stacks >= 32 -> no merge
        assertNull(IdleMergePlanner.findNextMergePair(
                List.of(
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(0), 1, 32, 64, true),
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(10), 1, 40, 64, true)
                ),
                0,
                PrinterConstants.IDLE_MERGE_STACK_THRESHOLD,
                null
        ));

        // 16-stackables: both 8 (< 32, < 16) merge cleanly
        IdleMergePlanner.MergePlan pearlPlan = IdleMergePlanner.findNextMergePair(
                List.of(
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(1), 2, 8, 16, true),
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(12), 2, 8, 16, true)
                ),
                0,
                PrinterConstants.IDLE_MERGE_STACK_THRESHOLD,
                null
        );
        assertNotNull(pearlPlan);
        assertEquals(16, pearlPlan.maxStackSize());

        // Unstackables (maxStackSize == 1) and distinct groups never merge
        assertNull(IdleMergePlanner.findNextMergePair(
                List.of(
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(0), 3, 1, 1, true),
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(1), 3, 1, 1, true),
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(2), 4, 10, 64, true),
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(3), 5, 10, 64, true)
                ),
                0,
                PrinterConstants.IDLE_MERGE_STACK_THRESHOLD,
                null
        ));

        // Item that cannot fit inside shulker cannot target a shulker slot
        IdleMergePlanner.MergePlan extractNonShulkerSafe = IdleMergePlanner.findNextMergePair(
                List.of(
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(15), 6, 4, 64, false),
                        new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(9, 0), 6, 4, 64, false)
                ),
                0,
                PrinterConstants.IDLE_MERGE_STACK_THRESHOLD,
                null
        );
        assertNotNull(extractNonShulkerSafe);
        assertEquals(SlotRef.shulkerSlot(9, 0), extractNonShulkerSafe.slotA());
        assertEquals(SlotRef.playerSlot(15), extractNonShulkerSafe.slotB());

        assertNull(IdleMergePlanner.findNextMergePair(
                List.of(
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(15), 6, 4, 64, false),
                        new IdleMergePlanner.StackCandidate(SlotRef.shulkerSlot(9, 0), 6, 40, 64, false)
                ),
                0,
                PrinterConstants.IDLE_MERGE_STACK_THRESHOLD,
                null
        ));

        // Pair cooldown predicate filters blocked pairs
        Set<String> blocked = new HashSet<>();
        blocked.add("35->9");
        assertNull(IdleMergePlanner.findNextMergePair(
                List.of(
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(9), 1, 40, 64, true),
                        new IdleMergePlanner.StackCandidate(SlotRef.playerSlot(35), 1, 10, 64, true)
                ),
                0,
                PrinterConstants.IDLE_MERGE_STACK_THRESHOLD,
                (a, b) -> !blocked.contains(a.outerSlot() + "->" + b.outerSlot())
        ));

        // Repeatedly applying plans strictly terminates without ping-pong
        Map<SlotRef, Integer> counts = new HashMap<>();
        counts.put(SlotRef.playerSlot(0), 50);
        counts.put(SlotRef.playerSlot(10), 20);
        counts.put(SlotRef.playerSlot(25), 15);
        counts.put(SlotRef.shulkerSlot(9, 0), 10);
        counts.put(SlotRef.shulkerSlot(9, 8), 25);

        int steps = 0;
        while (steps < 20) {
            List<IdleMergePlanner.StackCandidate> state = new ArrayList<>();
            for (Map.Entry<SlotRef, Integer> entry : counts.entrySet()) {
                if (entry.getValue() > 0 && entry.getValue() < 64) {
                    state.add(new IdleMergePlanner.StackCandidate(entry.getKey(), 1, entry.getValue(), 64, true));
                }
            }
            IdleMergePlanner.MergePlan next = IdleMergePlanner.findNextMergePair(
                    state, 0, PrinterConstants.IDLE_MERGE_STACK_THRESHOLD, null
            );
            if (next == null) {
                break;
            }
            int aCount = counts.get(next.slotA());
            int bCount = counts.get(next.slotB());
            int transfer = Math.min(aCount, next.maxStackSize() - bCount);
            assertTrue(transfer > 0);
            counts.put(next.slotA(), aCount - transfer);
            counts.put(next.slotB(), bCount + transfer);
            steps++;
        }
        assertTrue(steps > 0 && steps < 20);
        assertEquals(64, counts.get(SlotRef.playerSlot(0)));
        assertEquals(56, counts.get(SlotRef.shulkerSlot(9, 0)));
    }
}
