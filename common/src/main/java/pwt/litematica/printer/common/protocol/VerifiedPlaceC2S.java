package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Single verified block placement request.
 */
public record VerifiedPlaceC2S(
        int requestId,
        byte hotbarSlot,
        WireBlockPos pos,
        String itemId,
        String blockId,
        WireBlockState targetState,
        byte flags
) {
    public VerifiedPlaceC2S {
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + hotbarSlot);
        }
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(itemId, "itemId");
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(targetState, "targetState");
        if (itemId.isEmpty() || itemId.length() > WireItemStack.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("Invalid itemId length");
        }
        if (blockId.isEmpty() || blockId.length() > WireBlockState.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("Invalid blockId length");
        }
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(hotbarSlot);
        pos.encode(out);
        out.writeUtf(itemId, WireItemStack.MAX_ID_LENGTH);
        out.writeUtf(blockId, WireBlockState.MAX_ID_LENGTH);
        targetState.encode(out);
        out.writeByte(flags);
    }

    public static VerifiedPlaceC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        byte hotbarSlot = in.readByte();
        WireBlockPos pos = WireBlockPos.decode(in);
        String itemId = in.readUtf(WireItemStack.MAX_ID_LENGTH);
        String blockId = in.readUtf(WireBlockState.MAX_ID_LENGTH);
        WireBlockState targetState = WireBlockState.decode(in);
        byte flags = in.readByte();
        return new VerifiedPlaceC2S(requestId, hotbarSlot, pos, itemId, blockId, targetState, flags);
    }
}
