package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for server-verified sign text updates without opening the sign UI.
 */
public enum SignUpdateStatus {
    SUCCESS(0),
    NO_PERMISSION(1),
    PLAYER_INVALID(2),
    CONTAINER_OPEN(3),
    RATE_LIMITED(4),
    OUT_OF_RANGE(5),
    OUT_OF_BOUNDS(6),
    PROTECTED(7),
    NOT_A_SIGN(8),
    WAXED(9),
    LOCKED_BY_OTHER(10),
    NOT_EDITABLE(11),
    NO_CHANGE(12);

    private static final SignUpdateStatus[] BY_ID = values();
    private final byte wireId;

    SignUpdateStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static SignUpdateStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid SignUpdateStatus id: " + id);
        }
        return BY_ID[id];
    }
}
