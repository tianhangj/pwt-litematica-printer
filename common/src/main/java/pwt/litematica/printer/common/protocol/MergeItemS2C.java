package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link MergeItemC2S} returning authoritative stacks for both slots.
 */
public record MergeItemS2C(
        int requestId,
        MergeStatus status,
        WireItemStack afterA,
        WireItemStack afterB
) {
    public MergeItemS2C {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(afterA, "afterA");
        Objects.requireNonNull(afterB, "afterB");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(status.wireId());
        afterA.encode(out);
        afterB.encode(out);
    }

    public static MergeItemS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        MergeStatus status = MergeStatus.fromWireByte(in.readByte());
        WireItemStack afterA = WireItemStack.decode(in);
        WireItemStack afterB = WireItemStack.decode(in);
        return new MergeItemS2C(requestId, status, afterA, afterB);
    }
}
