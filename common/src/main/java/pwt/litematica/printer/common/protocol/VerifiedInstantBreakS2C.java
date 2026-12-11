package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link VerifiedInstantBreakC2S}.
 */
public record VerifiedInstantBreakS2C(
        int requestId,
        BreakStatus status,
        WireBlockState actualAfter,
        WireItemStack afterHotbarStack
) {
    public VerifiedInstantBreakS2C {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(actualAfter, "actualAfter");
        Objects.requireNonNull(afterHotbarStack, "afterHotbarStack");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(status.wireId());
        actualAfter.encode(out);
        afterHotbarStack.encode(out);
    }

    public static VerifiedInstantBreakS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        BreakStatus status = BreakStatus.fromWireByte(in.readByte());
        WireBlockState actualAfter = WireBlockState.decode(in);
        WireItemStack afterHotbarStack = WireItemStack.decode(in);
        return new VerifiedInstantBreakS2C(requestId, status, actualAfter, afterHotbarStack);
    }
}
