package pwt.litematica.printer.common.wire;

/**
 * Version-agnostic block face direction matching {@code net.minecraft.core.Direction} order.
 */
public enum WireDirection {
    DOWN(0),
    UP(1),
    NORTH(2),
    SOUTH(3),
    WEST(4),
    EAST(5);

    private static final WireDirection[] BY_ID = values();
    private final byte wireId;

    WireDirection(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public void encode(WireWriter out) {
        out.writeByte(wireId);
    }

    public static WireDirection decode(WireReader in) {
        int id = in.readByte() & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid WireDirection id: " + id);
        }
        return BY_ID[id];
    }
}
