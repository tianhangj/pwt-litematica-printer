package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.logic.EasyPlacePendingTracker;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.SwapAndPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.wire.ByteArrayWireBuf;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EasyPlacePendingTrackerTest {
    @Test
    void negativeRequestIdsNeverCollideWithPositiveAndWrapCleanly() throws Exception {
        EasyPlacePendingTracker tracker = new EasyPlacePendingTracker();
        assertEquals(-1, tracker.nextRequestId());
        assertEquals(-2, tracker.nextRequestId());
        assertEquals(-3, tracker.nextRequestId());

        Field seqField = EasyPlacePendingTracker.class.getDeclaredField("nextNegativeRequestId");
        seqField.setAccessible(true);
        seqField.setInt(tracker, Integer.MIN_VALUE);

        assertEquals(Integer.MIN_VALUE, tracker.nextRequestId());
        assertEquals(-1, tracker.nextRequestId());
        assertEquals(-2, tracker.nextRequestId());
    }

    @Test
    void tracksInFlightAndSuccessVsFailureCooldowns() {
        EasyPlacePendingTracker tracker = new EasyPlacePendingTracker();
        WireBlockPos pos = new WireBlockPos(10, 64, -5);
        int reqId = tracker.nextRequestId();
        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                reqId, pos, 2, -1, 1, false, "minecraft:stone", "minecraft:stone", 1000L
        ));

        assertEquals(1, tracker.inFlightCount());
        assertTrue(tracker.isPosInFlightOrCooldown(pos, 1010L));
        assertNull(tracker.complete(9999, true, 1050L));

        var completed = tracker.complete(reqId, true, 1100L);
        assertNotNull(completed);
        assertEquals(0, tracker.inFlightCount());
        assertTrue(tracker.isPosInFlightOrCooldown(pos, 1249L));
        assertFalse(tracker.isPosInFlightOrCooldown(pos, 1250L));

        int reqId2 = tracker.nextRequestId();
        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                reqId2, pos, 2, -1, 1, false, "minecraft:stone", "minecraft:stone", 2000L
        ));
        tracker.complete(reqId2, false, 2050L);
        assertTrue(tracker.isPosInFlightOrCooldown(pos, 2449L));
        assertFalse(tracker.isPosInFlightOrCooldown(pos, 2450L));

        int reqId3 = tracker.nextRequestId();
        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                reqId3, pos, 2, -1, 1, false, "minecraft:stone", "minecraft:stone", 3000L
        ));
        tracker.complete(reqId3, false, 3050L, 250L);
        assertTrue(tracker.isPosInFlightOrCooldown(pos, 3299L));
        assertFalse(tracker.isPosInFlightOrCooldown(pos, 3300L));

        int reqId4 = tracker.nextRequestId();
        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                reqId4, pos, 2, -1, 1, false, "minecraft:stone", "minecraft:stone", 4000L
        ));
        tracker.complete(reqId4, false, 4050L, 0L);
        assertFalse(tracker.isPosInFlightOrCooldown(pos, 4050L));
    }

    @Test
    void tracksSlotConsumptionSwapBusyStateAndTimeoutPrune() {
        EasyPlacePendingTracker tracker = new EasyPlacePendingTracker();
        WireBlockPos p1 = new WireBlockPos(1, 70, 1);
        WireBlockPos p2 = new WireBlockPos(2, 70, 1);
        int id1 = tracker.nextRequestId();
        int id2 = tracker.nextRequestId();

        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                id1, p1, 3, -1, 2, false, "minecraft:oak_slab", "minecraft:oak_slab", 1000L
        ));
        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                id2, p2, 4, 15, 1, true, "minecraft:stone", "minecraft:stone", 2000L
        ));

        assertEquals(2, tracker.pendingConsumptionForOuterSlot(3));
        assertEquals(1, tracker.pendingConsumptionForOuterSlot(4));
        assertTrue(tracker.hasPendingSwap());
        assertTrue(tracker.isOuterSlotBusy(3));
        assertTrue(tracker.isOuterSlotBusy(4));
        assertTrue(tracker.isOuterSlotBusy(15));
        assertFalse(tracker.isOuterSlotBusy(5));

        List<Integer> expiredIds = tracker.pruneExpiredAndReturnIds(6100L, 5000L);
        assertEquals(List.of(id1), expiredIds);
        assertEquals(1, tracker.inFlightCount());
        assertFalse(tracker.isPosInFlightOrCooldown(p1, 6100L));
        assertTrue(tracker.isPosInFlightOrCooldown(p2, 6100L));
        assertEquals(0, tracker.pendingConsumptionForOuterSlot(3));
        assertTrue(tracker.hasPendingSwap());

        tracker.clear();
        assertEquals(0, tracker.inFlightCount());
        assertFalse(tracker.hasPendingSwap());
        assertFalse(tracker.isOuterSlotBusy(4));
    }

    @Test
    void negativeRequestIdsRoundTripThroughPlaceAndSwapPlaceCodecs() {
        WireBlockPos pos = new WireBlockPos(12, 65, -34);
        WireBlockState state = WireBlockState.of("minecraft:stone");
        WireItemStack stack = new WireItemStack(false, "minecraft:stone", 63, 0, null, false, null);

        VerifiedPlaceC2S vpC2S = new VerifiedPlaceC2S(-42, (byte) 3, pos, "minecraft:stone", "minecraft:stone", state, (byte) 0);
        ByteArrayWireBuf vpC2SBuf = new ByteArrayWireBuf();
        vpC2S.encode(vpC2SBuf);
        ByteArrayWireBuf vpC2SIn = new ByteArrayWireBuf(vpC2SBuf.toByteArray());
        assertEquals(vpC2S, VerifiedPlaceC2S.decode(vpC2SIn));
        assertEquals(0, vpC2SIn.readableBytes());

        VerifiedPlaceS2C vpS2C = new VerifiedPlaceS2C(Integer.MIN_VALUE, PlaceStatus.SUCCESS, stack);
        ByteArrayWireBuf vpS2CBuf = new ByteArrayWireBuf();
        vpS2C.encode(vpS2CBuf);
        ByteArrayWireBuf vpS2CIn = new ByteArrayWireBuf(vpS2CBuf.toByteArray());
        assertEquals(vpS2C, VerifiedPlaceS2C.decode(vpS2CIn));
        assertEquals(0, vpS2CIn.readableBytes());

        SwapAndPlaceC2S spC2S = new SwapAndPlaceC2S(-1, SlotRef.shulkerSlot(10, 5), (byte) 0, pos, "minecraft:stone", state, (byte) 0);
        ByteArrayWireBuf spC2SBuf = new ByteArrayWireBuf();
        spC2S.encode(spC2SBuf);
        ByteArrayWireBuf spC2SIn = new ByteArrayWireBuf(spC2SBuf.toByteArray());
        assertEquals(spC2S, SwapAndPlaceC2S.decode(spC2SIn));
        assertEquals(0, spC2SIn.readableBytes());

        SwapAndPlaceS2C spS2C = new SwapAndPlaceS2C(-999999, SwapStatus.SUCCESS, PlaceStatus.SUCCESS, WireItemStack.EMPTY, stack);
        ByteArrayWireBuf spS2CBuf = new ByteArrayWireBuf();
        spS2C.encode(spS2CBuf);
        ByteArrayWireBuf spS2CIn = new ByteArrayWireBuf(spS2CBuf.toByteArray());
        assertEquals(spS2C, SwapAndPlaceS2C.decode(spS2CIn));
        assertEquals(0, spS2CIn.readableBytes());
    }
}
