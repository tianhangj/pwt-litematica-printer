package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for inventory / shulker slot swap operations.
 */
public enum SwapStatus {
    SUCCESS(0),
    NO_PERMISSION(1),
    PLAYER_INVALID(2),
    CONTAINER_OPEN(3),
    RATE_LIMITED(4),
    INVALID_SLOT(5),
    NOT_SHULKER_BOX(6),
    NESTED_SHULKER_FORBIDDEN(7),
    UNSUPPORTED_OPERATION(8);

    private static final SwapStatus[] BY_ID = values();
    private final byte wireId;

    SwapStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static SwapStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid SwapStatus id: " + id);
        }
        return BY_ID[id];
    }
}
