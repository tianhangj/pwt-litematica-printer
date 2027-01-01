package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.logic.OptimisticPlacementTrackerCore;
import pwt.litematica.printer.common.logic.OptimisticPlacementTrackerCore.CellPrediction;
import pwt.litematica.printer.common.logic.OptimisticPlacementTrackerCore.RollbackOp;
import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptimisticPlacementTrackerCoreTest {
    @Test
    void singlePlacementSuccessClearsWithoutRollbackAndFailureRestoresBeforeState() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos p1 = new WireBlockPos(10, 64, 10);
        WireBlockPos p2 = new WireBlockPos(11, 64, 10);

        tracker.recordPlacement(1, List.of(List.of(new CellPrediction<>(p1, "air", "stone"))), 1000L);
        tracker.recordPlacement(2, List.of(List.of(new CellPrediction<>(p2, "water", "glass"))), 1000L);

        assertTrue(tracker.hasPendingAt(p1));
        assertTrue(tracker.hasPendingAt(p2));

        List<RollbackOp<String>> successOps = tracker.completeRequest(1, 1L);
        assertTrue(successOps.isEmpty());
        assertFalse(tracker.hasPendingAt(p1));

        List<RollbackOp<String>> failureOps = tracker.completeRequest(2, 0L);
        assertEquals(List.of(new RollbackOp<>(p2, "water")), failureOps);
        assertFalse(tracker.hasPendingAt(p2));
        assertEquals(0, tracker.pendingRequestCount());
        assertEquals(0, tracker.pendingCellCount());
    }

    @Test
    void batchPlacementRespectsSuccessMaskAndEmptyEntryAlignment() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos p0 = new WireBlockPos(0, 64, 0);
        WireBlockPos p2 = new WireBlockPos(2, 64, 0);
        WireBlockPos p3 = new WireBlockPos(3, 64, 0);

        tracker.recordPlacement(10, List.of(
                List.of(new CellPrediction<>(p0, "air", "oak_planks")),
                List.of(), // skipped entry at index 1
                List.of(new CellPrediction<>(p2, "air", "oak_planks")),
                List.of(new CellPrediction<>(p3, "short_grass", "oak_planks"))
        ), 1000L);

        // Bits 0 and 3 succeeded (1 | 8 = 9); bit 2 failed
        List<RollbackOp<String>> rollbacks = tracker.completeRequest(10, 0b1001L);
        assertEquals(List.of(new RollbackOp<>(p2, "air")), rollbacks);
        assertEquals(0, tracker.pendingRequestCount());
        assertEquals(0, tracker.pendingCellCount());
    }

    @Test
    void multiCellEntryRollsBackOrCommitsAllCellsTogether() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos foot = new WireBlockPos(5, 64, 5);
        WireBlockPos head = new WireBlockPos(5, 64, 6);

        tracker.recordPlacement(1, List.of(List.of(
                new CellPrediction<>(foot, "air", "red_bed[part=foot]"),
                new CellPrediction<>(head, "air", "red_bed[part=head]")
        )), 1000L);
        assertTrue(tracker.completeRequest(1, 1L).isEmpty());
        assertEquals(0, tracker.pendingCellCount());

        tracker.recordPlacement(2, List.of(List.of(
                new CellPrediction<>(foot, "air", "blue_bed[part=foot]"),
                new CellPrediction<>(head, "short_grass", "blue_bed[part=head]")
        )), 1050L);
        List<RollbackOp<String>> rollbacks = tracker.completeRequest(2, 0L);
        assertEquals(List.of(
                new RollbackOp<>(foot, "air"),
                new RollbackOp<>(head, "short_grass")
        ), rollbacks);
    }

    @Test
    void serverBlockUpdateRefreshesKnownBaselineForPendingRollback() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos pos = new WireBlockPos(8, 70, -3);

        tracker.recordPlacement(5, List.of(List.of(new CellPrediction<>(pos, "air", "cobblestone"))), 1000L);
        tracker.onServerBlockUpdate(pos, "obsidian");

        List<RollbackOp<String>> rollbacks = tracker.completeRequest(5, 0L);
        assertEquals(List.of(new RollbackOp<>(pos, "obsidian")), rollbacks);
    }

    @Test
    void chunkLoadClearsChunkCellsWithoutRollingBackOtherChunks() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos inChunk = new WireBlockPos(16, 64, 31); // chunk (1, 1)
        WireBlockPos otherChunk = new WireBlockPos(32, 64, 32); // chunk (2, 2)

        tracker.recordPlacement(7, List.of(
                List.of(new CellPrediction<>(inChunk, "air", "stone")),
                List.of(new CellPrediction<>(otherChunk, "air", "stone"))
        ), 1000L);

        tracker.onServerChunkLoad(1, 1);
        assertFalse(tracker.hasPendingAt(inChunk));
        assertTrue(tracker.hasPendingAt(otherChunk));

        List<RollbackOp<String>> rollbacks = tracker.completeRequest(7, 0L);
        assertEquals(List.of(new RollbackOp<>(otherChunk, "air")), rollbacks);
    }

    @Test
    void overlappingRequestsPreserveAndAdvanceBaselineSafely() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos pos = new WireBlockPos(4, 65, 4);

        // Case A: first succeeds -> updates knownServerState for second -> second fails -> rolls back to first's confirmed state
        tracker.recordPlacement(1, List.of(List.of(new CellPrediction<>(pos, "air", "slab[type=bottom]"))), 1000L);
        tracker.recordPlacement(2, List.of(List.of(new CellPrediction<>(pos, "slab[type=bottom]", "slab[type=double]"))), 1010L);

        assertTrue(tracker.completeRequest(1, 1L).isEmpty());
        assertTrue(tracker.hasPendingAt(pos));
        assertEquals(List.of(new RollbackOp<>(pos, "slab[type=bottom]")), tracker.completeRequest(2, 0L));

        // Case B: first fails while second is still pending -> defers rollback until second fails
        tracker.recordPlacement(3, List.of(List.of(new CellPrediction<>(pos, "air", "candle[candles=1]"))), 2000L);
        tracker.recordPlacement(4, List.of(List.of(new CellPrediction<>(pos, "candle[candles=1]", "candle[candles=2]"))), 2010L);

        assertTrue(tracker.completeRequest(3, 0L).isEmpty());
        assertTrue(tracker.hasPendingAt(pos));
        assertEquals(List.of(new RollbackOp<>(pos, "air")), tracker.completeRequest(4, 0L));
    }

    @Test
    void selectiveRollbackAndTimeoutPruneWorkDeterministically() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos enginePos = new WireBlockPos(1, 64, 1);
        WireBlockPos easyPlacePos = new WireBlockPos(2, 64, 2);

        tracker.recordPlacement(100, List.of(List.of(new CellPrediction<>(enginePos, "air", "stone"))), 1000L);
        tracker.recordPlacement(-1, List.of(List.of(new CellPrediction<>(easyPlacePos, "dirt", "grass_block"))), 5000L);

        List<RollbackOp<String>> engineRollbacks = tracker.rollbackMatchingRequests(id -> id > 0);
        assertEquals(List.of(new RollbackOp<>(enginePos, "air")), engineRollbacks);
        assertFalse(tracker.hasPendingAt(enginePos));
        assertTrue(tracker.hasPendingAt(easyPlacePos));

        assertTrue(tracker.pruneExpired(11499L, 6500L).isEmpty());
        List<RollbackOp<String>> expired = tracker.pruneExpired(11500L, 6500L);
        assertEquals(List.of(new RollbackOp<>(easyPlacePos, "dirt")), expired);
        assertEquals(0, tracker.pendingRequestCount());
        assertEquals(0, tracker.pendingCellCount());
    }

    @Test
    void confirmedStateReturnsAuthoritativeBaselineWhilePending() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        WireBlockPos pos = new WireBlockPos(9, 70, 9);

        assertEquals(null, tracker.getConfirmedState(pos));
        tracker.recordPlacement(1, List.of(List.of(new CellPrediction<>(pos, "air", "stone"))), 1000L);
        assertEquals("air", tracker.getConfirmedState(pos));

        tracker.onServerBlockUpdate(pos, "cobblestone");
        assertEquals("cobblestone", tracker.getConfirmedState(pos));

        tracker.completeRequest(1, 1L);
        assertEquals(null, tracker.getConfirmedState(pos));
    }

    @Test
    void primitiveCoordinateLookupsRehashAndOutOfPackRangeWorkEquivalently() {
        OptimisticPlacementTrackerCore<String> tracker = new OptimisticPlacementTrackerCore<>();
        // Insert enough cells to force multiple rehashes and backward-shift deletions in PackedLongCellTable.
        for (int i = 0; i < 120; i++) {
            WireBlockPos p = new WireBlockPos(-50 + i * 3, -64 + (i % 200), 100 - i * 5);
            tracker.recordPlacement(i + 1, List.of(List.of(new CellPrediction<>(p, "before_" + i, "after_" + i))), 1000L);
        }
        assertTrue(tracker.hasPending());
        assertEquals(120, tracker.pendingCellCount());

        for (int i = 0; i < 120; i += 2) {
            int x = -50 + i * 3;
            int y = -64 + (i % 200);
            int z = 100 - i * 5;
            assertTrue(tracker.hasPendingAt(x, y, z));
            assertEquals("before_" + i, tracker.getConfirmedState(x, y, z));
            tracker.onServerBlockUpdate(x, y, z, "server_" + i);
            assertEquals("server_" + i, tracker.getConfirmedState(x, y, z));
            assertTrue(tracker.completeRequest(i + 1, 1L).isEmpty());
            assertFalse(tracker.hasPendingAt(x, y, z));
            assertEquals(null, tracker.getConfirmedState(x, y, z));
        }
        for (int i = 1; i < 120; i += 2) {
            int x = -50 + i * 3;
            int y = -64 + (i % 200);
            int z = 100 - i * 5;
            assertTrue(tracker.hasPendingAt(x, y, z));
            assertEquals("before_" + i, tracker.getConfirmedState(x, y, z));
        }

        // Also test coordinates outside 26-bit/12-bit pack range (fallback map path).
        WireBlockPos far = new WireBlockPos(40_000_000, 3000, -40_000_000);
        tracker.recordPlacement(999, List.of(List.of(new CellPrediction<>(far, "far_before", "far_after"))), 1000L);
        assertTrue(tracker.hasPendingAt(far.x(), far.y(), far.z()));
        assertEquals("far_before", tracker.getConfirmedState(far.x(), far.y(), far.z()));
        tracker.onServerBlockUpdate(far.x(), far.y(), far.z(), "far_server");
        assertEquals("far_server", tracker.getConfirmedState(far.x(), far.y(), far.z()));
        assertEquals(List.of(new RollbackOp<>(far, "far_server")), tracker.completeRequest(999, 0L));
        assertFalse(tracker.hasPendingAt(far.x(), far.y(), far.z()));
    }
}
