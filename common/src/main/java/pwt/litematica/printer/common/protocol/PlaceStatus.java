package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for single placement operations and per-entry batch diagnostics.
 */
public enum PlaceStatus {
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
    INSUFFICIENT_ITEMS(12),
    NOT_REPLACEABLE(13),
    CANNOT_SURVIVE(14),
    OBSTRUCTED(15),
    UNSUPPORTED_OPERATION(16);

    private static final PlaceStatus[] BY_ID = values();
    private final byte wireId;

    PlaceStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static PlaceStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid PlaceStatus id: " + id);
        }
        return BY_ID[id];
    }
}
