package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Atomic swap from {@code sourceSlot} into {@code hotbarSlot} followed by single placement.
 */
public record SwapAndPlaceC2S(
        int requestId,
        SlotRef sourceSlot,
        byte hotbarSlot,
        WireBlockPos pos,
        String itemId,
        WireBlockState targetState,
        byte flags
) {
    public SwapAndPlaceC2S {
        Objects.requireNonNull(sourceSlot, "sourceSlot");
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + hotbarSlot);
        }
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(itemId, "itemId");
        Objects.requireNonNull(targetState, "targetState");
        if (itemId.isEmpty() || itemId.length() > WireItemStack.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("Invalid itemId length");
        }
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        sourceSlot.encode(out);
        out.writeByte(hotbarSlot);
        pos.encode(out);
        out.writeUtf(itemId, WireItemStack.MAX_ID_LENGTH);
        targetState.encode(out);
        out.writeByte(flags);
    }

    public static SwapAndPlaceC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        SlotRef sourceSlot = SlotRef.decode(in);
        byte hotbarSlot = in.readByte();
        WireBlockPos pos = WireBlockPos.decode(in);
        String itemId = in.readUtf(WireItemStack.MAX_ID_LENGTH);
        WireBlockState targetState = WireBlockState.decode(in);
        byte flags = in.readByte();
        return new SwapAndPlaceC2S(requestId, sourceSlot, hotbarSlot, pos, itemId, targetState, flags);
    }
}
