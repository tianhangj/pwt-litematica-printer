package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Verified block/item interaction request (cauldron, stripping, igniting, redstone, etc.).
 */
public record VerifiedInteractC2S(
        int requestId,
        WireHand hand,
        byte hotbarSlot,
        WireBlockPos pos,
        WireDirection face,
        String expectedItemId,
        WireBlockState expectedBefore,
        byte interactFlags
) {
    public VerifiedInteractC2S {
        Objects.requireNonNull(hand, "hand");
        if (hand == WireHand.MAIN_HAND && (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT)) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + hotbarSlot);
        }
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(face, "face");
        Objects.requireNonNull(expectedItemId, "expectedItemId");
        Objects.requireNonNull(expectedBefore, "expectedBefore");
        if (expectedItemId.length() > WireItemStack.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("Invalid expectedItemId length");
        }
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        hand.encode(out);
        out.writeByte(hotbarSlot);
        pos.encode(out);
        face.encode(out);
        out.writeUtf(expectedItemId, WireItemStack.MAX_ID_LENGTH);
        expectedBefore.encode(out);
        out.writeByte(interactFlags);
    }

    public static VerifiedInteractC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        WireHand hand = WireHand.decode(in);
        byte hotbarSlot = in.readByte();
        WireBlockPos pos = WireBlockPos.decode(in);
        WireDirection face = WireDirection.decode(in);
        String expectedItemId = in.readUtf(WireItemStack.MAX_ID_LENGTH);
        WireBlockState expectedBefore = WireBlockState.decode(in);
        byte interactFlags = in.readByte();
        return new VerifiedInteractC2S(requestId, hand, hotbarSlot, pos, face, expectedItemId, expectedBefore, interactFlags);
    }
}
