package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Ordered batch instant-break request sharing a single hotbar tool slot, face,
 * expected block state, and break flags (up to {@link PrinterConstants#MAX_BATCH_SIZE} positions).
 */
public record VerifiedMultiInstantBreakC2S(
        int requestId,
        byte hotbarSlot,
        WireDirection face,
        WireBlockState expectedState,
        byte flags,
        List<WireBlockPos> positions
) {
    public VerifiedMultiInstantBreakC2S {
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + hotbarSlot);
        }
        Objects.requireNonNull(face, "face");
        Objects.requireNonNull(expectedState, "expectedState");
        Objects.requireNonNull(positions, "positions");
        if (positions.isEmpty() || positions.size() > PrinterConstants.MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("positions size must be 1.." + PrinterConstants.MAX_BATCH_SIZE + ", got " + positions.size());
        }
        positions = List.copyOf(positions);
    }

    public boolean switchSelectedSlot() {
        return (flags & PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT) != 0;
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(hotbarSlot);
        face.encode(out);
        expectedState.encode(out);
        out.writeByte(flags);
        out.writeVarInt(positions.size());
        for (WireBlockPos pos : positions) {
            pos.encode(out);
        }
    }

    public static VerifiedMultiInstantBreakC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        byte hotbarSlot = in.readByte();
        WireDirection face = WireDirection.decode(in);
        WireBlockState expectedState = WireBlockState.decode(in);
        byte flags = in.readByte();
        int count = in.readVarInt();
        if (count <= 0 || count > PrinterConstants.MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Invalid multi-instant-break batch count: " + count);
        }
        List<WireBlockPos> positions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            positions.add(WireBlockPos.decode(in));
        }
        return new VerifiedMultiInstantBreakC2S(requestId, hotbarSlot, face, expectedState, flags, positions);
    }
}
