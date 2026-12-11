package pwt.litematica.printer.common.wire;

import pwt.litematica.printer.common.PrinterConstants;

import java.util.Objects;

/**
 * Unified inventory slot addressing using {@code Inventory} outer indices (0..35, 40 for offhand)
 * and optional shulker inner indices (0..26).
 */
public record SlotRef(Kind kind, int outerSlot, int innerSlot) {
    public enum Kind {
        PLAYER_INV(0),
        SHULKER_IN_PLAYER(1);

        private static final Kind[] BY_ID = values();
        private final byte wireId;

        Kind(int wireId) {
            this.wireId = (byte) wireId;
        }

        public byte wireId() {
            return wireId;
        }

        public static Kind fromWireByte(byte b) {
            int idx = b & 0xFF;
            if (idx >= BY_ID.length) {
                throw new IllegalArgumentException("Invalid SlotRef.Kind id: " + idx);
            }
            return BY_ID[idx];
        }
    }

    public SlotRef {
        Objects.requireNonNull(kind, "kind");
        if (!isValidOuterSlot(outerSlot)) {
            throw new IllegalArgumentException("outerSlot out of range (expected 0..35 or 40): " + outerSlot);
        }
        if (kind == Kind.PLAYER_INV) {
            innerSlot = -1;
        } else if (innerSlot < 0 || innerSlot >= PrinterConstants.SHULKER_SLOT_COUNT) {
            throw new IllegalArgumentException("innerSlot out of range (expected 0..26): " + innerSlot);
        }
    }

    public static SlotRef playerSlot(int outerSlot) {
        return new SlotRef(Kind.PLAYER_INV, outerSlot, -1);
    }

    public static SlotRef shulkerSlot(int outerSlot, int innerSlot) {
        return new SlotRef(Kind.SHULKER_IN_PLAYER, outerSlot, innerSlot);
    }

    public static boolean isValidOuterSlot(int outerSlot) {
        return (outerSlot >= 0 && outerSlot < PrinterConstants.PLAYER_MAIN_INV_SIZE)
                || outerSlot == PrinterConstants.OFFHAND_SLOT;
    }

    public void encode(WireWriter out) {
        out.writeByte(kind.wireId());
        out.writeVarInt(outerSlot);
        if (kind == Kind.SHULKER_IN_PLAYER) {
            out.writeByte(innerSlot);
        }
    }

    public static SlotRef decode(WireReader in) {
        Kind kind = Kind.fromWireByte(in.readByte());
        int outerSlot = in.readVarInt();
        int innerSlot = kind == Kind.SHULKER_IN_PLAYER ? (in.readByte() & 0xFF) : -1;
        return new SlotRef(kind, outerSlot, innerSlot);
    }
}
