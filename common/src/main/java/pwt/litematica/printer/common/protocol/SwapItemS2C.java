package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link SwapItemC2S} returning authoritative stacks for both slots.
 */
public record SwapItemS2C(
        int requestId,
        SwapStatus status,
        WireItemStack afterA,
        WireItemStack afterB
) {
    public SwapItemS2C {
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

    public static SwapItemS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        SwapStatus status = SwapStatus.fromWireByte(in.readByte());
        WireItemStack afterA = WireItemStack.decode(in);
        WireItemStack afterB = WireItemStack.decode(in);
        return new SwapItemS2C(requestId, status, afterA, afterB);
    }
}
