package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for inventory / shulker slot merge operations.
 */
public enum MergeStatus {
    SUCCESS(0),
    NO_PERMISSION(1),
    PLAYER_INVALID(2),
    CONTAINER_OPEN(3),
    RATE_LIMITED(4),
    INVALID_SLOT(5),
    NOT_SHULKER_BOX(6),
    NESTED_SHULKER_FORBIDDEN(7),
    INCOMPATIBLE_ITEMS(8),
    TARGET_FULL(9),
    NO_OP(10);

    private static final MergeStatus[] BY_ID = values();
    private final byte wireId;

    MergeStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static MergeStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid MergeStatus id: " + id);
        }
        return BY_ID[id];
    }
}
