package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Server-to-client confirmation for {@link CreativePickItemC2S} returning the authoritative hotbar stack.
 */
public record CreativePickItemS2C(
        int requestId,
        CreativePickItemStatus status,
        WireItemStack afterHotbarStack
) {
    public CreativePickItemS2C {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(afterHotbarStack, "afterHotbarStack");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(status.wireId());
        afterHotbarStack.encode(out);
    }

    public static CreativePickItemS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        CreativePickItemStatus status = CreativePickItemStatus.fromWireByte(in.readByte());
        WireItemStack afterHotbarStack = WireItemStack.decode(in);
        return new CreativePickItemS2C(requestId, status, afterHotbarStack);
    }
}
