package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link VerifiedInteractC2S}.
 */
public record VerifiedInteractS2C(
        int requestId,
        InteractStatus status,
        WireBlockState actualAfter,
        WireItemStack afterHandStack
) {
    public VerifiedInteractS2C {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(actualAfter, "actualAfter");
        Objects.requireNonNull(afterHandStack, "afterHandStack");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(status.wireId());
        actualAfter.encode(out);
        afterHandStack.encode(out);
    }

    public static VerifiedInteractS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        InteractStatus status = InteractStatus.fromWireByte(in.readByte());
        WireBlockState actualAfter = WireBlockState.decode(in);
        WireItemStack afterHandStack = WireItemStack.decode(in);
        return new VerifiedInteractS2C(requestId, status, actualAfter, afterHandStack);
    }
}
