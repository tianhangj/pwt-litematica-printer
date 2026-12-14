package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

/**
 * Client-to-server request in Creative mode to place a specific item into a hotbar slot
 * with confirmation and authoritative slot snapshot feedback.
 */
public record CreativePickItemC2S(
        int requestId,
        byte hotbarSlot,
        String itemId,
        int count,
        String potionId
) {
    private static final int MAX_ID_LENGTH = 256;

    public CreativePickItemC2S {
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + hotbarSlot);
        }
        if (itemId == null || itemId.isEmpty() || itemId.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("itemId must be 1.." + MAX_ID_LENGTH + " chars");
        }
        if (count < 1 || count > PrinterConstants.CREATIVE_PICK_MAX_COUNT) {
            throw new IllegalArgumentException("count out of range (1.." + PrinterConstants.CREATIVE_PICK_MAX_COUNT + "): " + count);
        }
        if (potionId != null && potionId.isEmpty()) {
            potionId = null;
        }
        if (potionId != null && potionId.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("potionId exceeds max length " + MAX_ID_LENGTH);
        }
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(hotbarSlot);
        out.writeUtf(itemId, MAX_ID_LENGTH);
        out.writeVarInt(count);
        boolean hasPotion = potionId != null;
        out.writeBoolean(hasPotion);
        if (hasPotion) {
            out.writeUtf(potionId, MAX_ID_LENGTH);
        }
    }

    public static CreativePickItemC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        byte hotbarSlot = in.readByte();
        String itemId = in.readUtf(MAX_ID_LENGTH);
        int count = in.readVarInt();
        boolean hasPotion = in.readBoolean();
        String potionId = hasPotion ? in.readUtf(MAX_ID_LENGTH) : null;
        return new CreativePickItemC2S(requestId, hotbarSlot, itemId, count, potionId);
    }
}
