package pwt.litematica.printer.common.protocol;

/**
 * Outcome codes for {@link GivePlayerHeadC2S}.
 */
public enum PlayerHeadStatus {
    SUCCESS(0),
    PLAYER_INVALID(1),
    RATE_LIMITED(2),
    INVALID_VALUE(3);

    private static final PlayerHeadStatus[] BY_ID = values();
    private final byte wireId;

    PlayerHeadStatus(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static PlayerHeadStatus fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid PlayerHeadStatus id: " + id);
        }
        return BY_ID[id];
    }
}
