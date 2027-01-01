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

    private static final SlotRef[] PLAYER_SLOT_CACHE = new SlotRef[PrinterConstants.OFFHAND_SLOT + 1];
    private static final SlotRef[][] SHULKER_SLOT_CACHE = new SlotRef[PrinterConstants.OFFHAND_SLOT + 1][];

    static {
        for (int outer = 0; outer < PrinterConstants.PLAYER_MAIN_INV_SIZE; outer++) {
            initCachedOuterSlot(outer);
        }
        initCachedOuterSlot(PrinterConstants.OFFHAND_SLOT);
    }

    private static void initCachedOuterSlot(int outer) {
        PLAYER_SLOT_CACHE[outer] = new SlotRef(Kind.PLAYER_INV, outer, -1);
        SlotRef[] inner = new SlotRef[PrinterConstants.SHULKER_SLOT_COUNT];
        for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
            inner[i] = new SlotRef(Kind.SHULKER_IN_PLAYER, outer, i);
        }
        SHULKER_SLOT_CACHE[outer] = inner;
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
        if (isValidOuterSlot(outerSlot)) {
            return PLAYER_SLOT_CACHE[outerSlot];
        }
        return new SlotRef(Kind.PLAYER_INV, outerSlot, -1);
    }

    public static SlotRef shulkerSlot(int outerSlot, int innerSlot) {
        if (isValidOuterSlot(outerSlot) && innerSlot >= 0 && innerSlot < PrinterConstants.SHULKER_SLOT_COUNT) {
            return SHULKER_SLOT_CACHE[outerSlot][innerSlot];
        }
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
        if (kind == Kind.SHULKER_IN_PLAYER) {
            int innerSlot = in.readByte() & 0xFF;
            return shulkerSlot(outerSlot, innerSlot);
        }
        return playerSlot(outerSlot);
    }
}
