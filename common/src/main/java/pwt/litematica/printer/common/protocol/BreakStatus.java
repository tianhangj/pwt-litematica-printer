package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for server-verified instant block breaking.
 */
public enum BreakStatus {
    SUCCESS(0),
    NO_PERMISSION(1),
    PLAYER_INVALID(2),
    CONTAINER_OPEN(3),
    RATE_LIMITED(4),
    OUT_OF_RANGE(5),
    OUT_OF_BOUNDS(6),
    PROTECTED(7),
    UNKNOWN_BLOCK(8),
    INVALID_STATE(9),
    STATE_MISMATCH(10),
    NOT_INSTANT_BREAKABLE(11),
    UNSUPPORTED_OPERATION(12);

    private static final BreakStatus[] BY_ID = values();
    private final byte wireId;

    BreakStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static BreakStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid BreakStatus id: " + id);
        }
        return BY_ID[id];
    }
}
