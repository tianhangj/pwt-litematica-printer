package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Verified instant-break request (creative mode or {@code destroyProgress >= 0.7F},
 * see {@link PrinterConstants#INSTANT_BREAK_DESTROY_PROGRESS_THRESHOLD}).
 */
public record VerifiedInstantBreakC2S(
        int requestId,
        byte hotbarSlot,
        WireBlockPos pos,
        WireDirection face,
        WireBlockState expectedState
) {
    public VerifiedInstantBreakC2S {
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + hotbarSlot);
        }
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(face, "face");
        Objects.requireNonNull(expectedState, "expectedState");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(hotbarSlot);
        pos.encode(out);
        face.encode(out);
        expectedState.encode(out);
    }

    public static VerifiedInstantBreakC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        byte hotbarSlot = in.readByte();
        WireBlockPos pos = WireBlockPos.decode(in);
        WireDirection face = WireDirection.decode(in);
        WireBlockState expectedState = WireBlockState.decode(in);
        return new VerifiedInstantBreakC2S(requestId, hotbarSlot, pos, face, expectedState);
    }
}
