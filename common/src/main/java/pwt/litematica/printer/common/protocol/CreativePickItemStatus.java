package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for confirmed creative-mode item conjuring requests.
 */
public enum CreativePickItemStatus {
    SUCCESS(0),
    NOT_CREATIVE(1),
    NO_PERMISSION(2),
    PLAYER_INVALID(3),
    CONTAINER_OPEN(4),
    RATE_LIMITED(5),
    INVALID_SLOT(6),
    UNKNOWN_ITEM(7),
    UNSUPPORTED_OPERATION(8);

    private static final CreativePickItemStatus[] BY_ID = values();
    private final byte wireId;

    CreativePickItemStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static CreativePickItemStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid CreativePickItemStatus id: " + id);
        }
        return BY_ID[id];
    }
}
