package pwt.litematica.printer.common.wire;

/**
 * Version-agnostic interaction hand.
 */
public enum WireHand {
    MAIN_HAND(0),
    OFF_HAND(1);

    private static final WireHand[] BY_ID = values();
    private final byte wireId;

    WireHand(int wireId) {
        this.wireId = (byte) wireId;
    }

    public byte wireId() {
        return wireId;
    }

    public void encode(WireWriter out) {
        out.writeByte(wireId);
    }

    public static WireHand decode(WireReader in) {
        int id = in.readByte() & 0xFF;
        if (id >= BY_ID.length) {
            throw new IllegalArgumentException("Invalid WireHand id: " + id);
        }
        return BY_ID[id];
    }
}
