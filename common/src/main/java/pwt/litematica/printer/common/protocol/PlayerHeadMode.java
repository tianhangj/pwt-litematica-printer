package pwt.litematica.printer.common.protocol;

/**
 * Mode selector for obtaining a {@code minecraft:player_head} item.
 */
public enum PlayerHeadMode {
    PLAYER_NAME(0),
    TEXTURE(1);

    private static final PlayerHeadMode[] BY_ID = values();
    private final byte wireId;

    PlayerHeadMode(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public static PlayerHeadMode fromWireByte(byte b) {
        int id = b & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid PlayerHeadMode id: " + id);
        }
        return BY_ID[id];
    }
}
