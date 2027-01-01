package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore.Entry;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore.RequirementKind;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MissingItemTrackerCoreTest {
    @Test
    void recordsMissingAtZeroAndRemovesOnceObtained() {
        MissingItemTrackerCore tracker = new MissingItemTrackerCore();

        assertTrue(tracker.recordMissing("minecraft:stone", RequirementKind.ANY, 0));
        assertFalse(tracker.isEmpty());
        assertEquals(List.of(new Entry("minecraft:stone", RequirementKind.ANY)), tracker.snapshot());

        assertFalse(tracker.reconcile(entry -> 0));
        assertEquals(1, tracker.size());

        assertTrue(tracker.reconcile(entry -> 1));
        assertTrue(tracker.isEmpty());
    }

    @Test
    void recordsInsufficientItemAndClearsOnlyWhenCountIncreases() {
        MissingItemTrackerCore tracker = new MissingItemTrackerCore();

        assertTrue(tracker.recordMissing("minecraft:candle", RequirementKind.ANY, 2));
        assertFalse(tracker.reconcile(entry -> 2));
        assertEquals(1, tracker.size());

        // Count increases from 2 -> 3 (e.g., picked up or transferred from chest)
        assertTrue(tracker.reconcile(entry -> 3));
        assertTrue(tracker.isEmpty());
    }

    @Test
    void loweringBaselineStillClearsOnSubsequentAcquisition() {
        MissingItemTrackerCore tracker = new MissingItemTrackerCore();
        tracker.recordMissing("minecraft:candle", RequirementKind.ANY, 2);

        // Player manually drops/uses remaining candles so count drops 2 -> 0
        assertFalse(tracker.reconcile(entry -> 0));
        assertEquals(1, tracker.size());

        // Picking up 1 candle (0 -> 1) should now clear the record
        assertTrue(tracker.reconcile(entry -> 1));
        assertTrue(tracker.isEmpty());
    }

    @Test
    void deduplicatesAndPreservesInsertionOrder() {
        MissingItemTrackerCore tracker = new MissingItemTrackerCore();
        assertTrue(tracker.recordMissing("minecraft:oak_planks", RequirementKind.ANY, 0));
        assertTrue(tracker.recordMissing("minecraft:glass", RequirementKind.ANY, 0));
        assertFalse(tracker.recordMissing("minecraft:oak_planks", RequirementKind.ANY, 0));
        assertFalse(tracker.recordMissing(null, RequirementKind.ANY, 0));
        assertFalse(tracker.recordMissing("minecraft:air", RequirementKind.ANY, 0));

        assertEquals(List.of(
                new Entry("minecraft:oak_planks", RequirementKind.ANY),
                new Entry("minecraft:glass", RequirementKind.ANY)
        ), tracker.snapshot());
    }

    @Test
    void requirementKindFiltersEmptyShulkerAndWaterPotionCorrectly() {
        MissingItemTrackerCore tracker = new MissingItemTrackerCore();
        tracker.recordMissing("minecraft:shulker_box", RequirementKind.EMPTY_SHULKER, 0);
        tracker.recordMissing("minecraft:potion", RequirementKind.WATER_POTION, 0);

        Map<RequirementKind, Integer> counts = Map.of(
                RequirementKind.EMPTY_SHULKER, 0,
                RequirementKind.WATER_POTION, 0
        );
        assertFalse(tracker.reconcile(entry -> counts.getOrDefault(entry.kind(), 0)));
        assertEquals(2, tracker.size());

        // Empty shulker obtained while water potion still missing
        assertTrue(tracker.reconcile(entry -> entry.kind() == RequirementKind.EMPTY_SHULKER ? 1 : 0));
        assertEquals(List.of(new Entry("minecraft:potion", RequirementKind.WATER_POTION)), tracker.snapshot());
    }

    @Test
    void clearEmptiesListAndReportsPreviousState() {
        MissingItemTrackerCore tracker = new MissingItemTrackerCore();
        assertFalse(tracker.clear());

        tracker.recordMissing("minecraft:cobblestone", RequirementKind.ANY, 0);
        assertTrue(tracker.clear());
        assertTrue(tracker.isEmpty());
        assertFalse(tracker.clear());
    }

    @Test
    void reachHelperChecksBlockAabbDistance() {
        // Eye inside/adjacent to block [10..11, 64..65, 10..11]
        assertTrue(MissingItemTrackerCore.isBlockWithinReach(10.5, 64.5, 10.5, 10, 64, 10, 4.5));
        assertTrue(MissingItemTrackerCore.isBlockWithinReach(14.5, 64.5, 10.5, 10, 64, 10, 3.5));

        // Corner distance: eye at (15.0, 64.5, 10.5), nearest point (11.0, 64.5, 10.5) => dist 4.0
        assertTrue(MissingItemTrackerCore.isBlockWithinReach(15.0, 64.5, 10.5, 10, 64, 10, 4.0));
        assertFalse(MissingItemTrackerCore.isBlockWithinReach(15.1, 64.5, 10.5, 10, 64, 10, 4.0));
    }

    @Test
    void isTrackedAtZeroMatchesOnlyExactKindAtZeroBaseline() {
        MissingItemTrackerCore tracker = new MissingItemTrackerCore();
        assertFalse(tracker.isTrackedAtZero("minecraft:stone", RequirementKind.ANY));

        tracker.recordMissing("minecraft:stone", RequirementKind.ANY, 2);
        assertFalse(tracker.isTrackedAtZero("minecraft:stone", RequirementKind.ANY));

        tracker.reconcile(entry -> 0);
        assertTrue(tracker.isTrackedAtZero("minecraft:stone", RequirementKind.ANY));
        assertFalse(tracker.isTrackedAtZero("minecraft:stone", RequirementKind.EMPTY_SHULKER));
    }
}
