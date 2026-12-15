package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Request to merge stack in {@code slotA} into {@code slotB} across player inventory
 * and/or shulker boxes within player inventory.
 */
public record MergeItemC2S(
        int requestId,
        SlotRef slotA,
        SlotRef slotB
) {
    public MergeItemC2S {
        Objects.requireNonNull(slotA, "slotA");
        Objects.requireNonNull(slotB, "slotB");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        slotA.encode(out);
        slotB.encode(out);
    }

    public static MergeItemC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        SlotRef slotA = SlotRef.decode(in);
        SlotRef slotB = SlotRef.decode(in);
        return new MergeItemC2S(requestId, slotA, slotB);
    }
}
