package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link VerifiedInteractC2S}.
 * {@code actualAfter} is omitted ({@code null}) when the request is rejected before accessing the world.
 */
public record VerifiedInteractS2C(
        int requestId,
        InteractStatus status,
        WireBlockState actualAfter,
        WireItemStack afterHandStack
) {
    public VerifiedInteractS2C {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(afterHandStack, "afterHandStack");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(status.wireId());
        out.writeBoolean(actualAfter != null);
        if (actualAfter != null) {
            actualAfter.encode(out);
        }
        afterHandStack.encode(out);
    }

    public static VerifiedInteractS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        InteractStatus status = InteractStatus.fromWireByte(in.readByte());
        WireBlockState actualAfter = in.readBoolean() ? WireBlockState.decode(in) : null;
        WireItemStack afterHandStack = WireItemStack.decode(in);
        return new VerifiedInteractS2C(requestId, status, actualAfter, afterHandStack);
    }
}
