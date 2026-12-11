package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link VerifiedPlaceC2S}.
 */
public record VerifiedPlaceS2C(
        int requestId,
        PlaceStatus status,
        WireItemStack afterHotbarStack
) {
    public VerifiedPlaceS2C {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(afterHotbarStack, "afterHotbarStack");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(status.wireId());
        afterHotbarStack.encode(out);
    }

    public static VerifiedPlaceS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        PlaceStatus status = PlaceStatus.fromWireByte(in.readByte());
        WireItemStack afterHotbarStack = WireItemStack.decode(in);
        return new VerifiedPlaceS2C(requestId, status, afterHotbarStack);
    }
}
