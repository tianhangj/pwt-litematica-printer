package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Server-to-client confirmation payload for {@link GivePlayerHeadC2S}.
 */
public record GivePlayerHeadS2C(
        int requestId,
        PlayerHeadStatus status
) {
    public GivePlayerHeadS2C {
        Objects.requireNonNull(status, "status");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(status.wireId());
    }

    public static GivePlayerHeadS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        PlayerHeadStatus status = PlayerHeadStatus.fromWireByte(in.readByte());
        return new GivePlayerHeadS2C(requestId, status);
    }
}
