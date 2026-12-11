package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Request to swap any two slots in player inventory and/or shulker boxes within player inventory.
 */
public record SwapItemC2S(
        int requestId,
        SlotRef slotA,
        SlotRef slotB
) {
    public SwapItemC2S {
        Objects.requireNonNull(slotA, "slotA");
        Objects.requireNonNull(slotB, "slotB");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        slotA.encode(out);
        slotB.encode(out);
    }

    public static SwapItemC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        SlotRef slotA = SlotRef.decode(in);
        SlotRef slotB = SlotRef.decode(in);
        return new SwapItemC2S(requestId, slotA, slotB);
    }
}
