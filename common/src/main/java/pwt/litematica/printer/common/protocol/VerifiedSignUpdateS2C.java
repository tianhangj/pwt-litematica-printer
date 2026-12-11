package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link VerifiedSignUpdateC2S}.
 */
public record VerifiedSignUpdateS2C(
        int requestId,
        WireBlockPos pos,
        boolean frontText,
        SignUpdateStatus status
) {
    public VerifiedSignUpdateS2C {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(status, "status");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        pos.encode(out);
        out.writeBoolean(frontText);
        out.writeByte(status.wireId());
    }

    public static VerifiedSignUpdateS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        WireBlockPos pos = WireBlockPos.decode(in);
        boolean frontText = in.readBoolean();
        SignUpdateStatus status = SignUpdateStatus.fromWireByte(in.readByte());
        return new VerifiedSignUpdateS2C(requestId, pos, frontText, status);
    }
}
