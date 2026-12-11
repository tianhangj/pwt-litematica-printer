package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

/**
 * Requests a full vanilla inventory broadcast via {@code player.inventoryMenu.broadcastFullState()}.
 */
public record RequestInventorySyncC2S(int requestId) {
    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
    }

    public static RequestInventorySyncC2S decode(WireReader in) {
        return new RequestInventorySyncC2S(in.readVarInt());
    }
}
