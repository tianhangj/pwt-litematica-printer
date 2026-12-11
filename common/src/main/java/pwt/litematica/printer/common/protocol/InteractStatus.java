package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for server-verified block/item interactions.
 */
public enum InteractStatus {
    SUCCESS(0),
    NO_PERMISSION(1),
    PLAYER_INVALID(2),
    CONTAINER_OPEN(3),
    RATE_LIMITED(4),
    OUT_OF_RANGE(5),
    OUT_OF_BOUNDS(6),
    PROTECTED(7),
    UNKNOWN_BLOCK(8),
    UNKNOWN_ITEM(9),
    INVALID_STATE(10),
    ITEM_MISMATCH(11),
    STATE_MISMATCH(12),
    UNSAFE_EXPLOSION_BLOCKED(13),
    NO_EFFECT(14),
    UNSUPPORTED_OPERATION(15);

    private static final InteractStatus[] BY_ID = values();
    private final byte wireId;

    InteractStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static InteractStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid InteractStatus id: " + id);
        }
        return BY_ID[id];
    }
}
