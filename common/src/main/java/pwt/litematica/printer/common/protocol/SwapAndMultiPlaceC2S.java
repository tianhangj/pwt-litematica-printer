package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Atomic swap from {@code sourceSlot} into {@code hotbarSlot} followed by ordered batch placement.
 */
public record SwapAndMultiPlaceC2S(
        int requestId,
        SlotRef sourceSlot,
        byte hotbarSlot,
        String itemId,
        List<PlaceEntry> entries
) {
    public SwapAndMultiPlaceC2S {
        Objects.requireNonNull(sourceSlot, "sourceSlot");
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + hotbarSlot);
        }
        Objects.requireNonNull(itemId, "itemId");
        if (itemId.isEmpty() || itemId.length() > WireItemStack.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("Invalid itemId length");
        }
        Objects.requireNonNull(entries, "entries");
        if (entries.isEmpty() || entries.size() > PrinterConstants.MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("entries size out of range (1..64): " + entries.size());
        }
        entries = List.copyOf(entries);
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        sourceSlot.encode(out);
        out.writeByte(hotbarSlot);
        out.writeUtf(itemId, WireItemStack.MAX_ID_LENGTH);
        out.writeVarInt(entries.size());
        for (PlaceEntry entry : entries) {
            entry.encode(out);
        }
    }

    public static SwapAndMultiPlaceC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        SlotRef sourceSlot = SlotRef.decode(in);
        byte hotbarSlot = in.readByte();
        String itemId = in.readUtf(WireItemStack.MAX_ID_LENGTH);
        int count = in.readVarInt();
        if (count <= 0 || count > PrinterConstants.MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Invalid multi-place entry count: " + count);
        }
        List<PlaceEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(PlaceEntry.decode(in));
        }
        return new SwapAndMultiPlaceC2S(requestId, sourceSlot, hotbarSlot, itemId, entries);
    }
}
