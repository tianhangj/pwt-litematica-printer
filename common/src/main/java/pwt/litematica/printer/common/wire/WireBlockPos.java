package pwt.litematica.printer.common.wire;

/**
 * Version-agnostic integer block coordinates.
 */
public record WireBlockPos(int x, int y, int z) {
    public void encode(WireWriter out) {
        out.writeVarInt(x);
        out.writeVarInt(y);
        out.writeVarInt(z);
    }

    public static WireBlockPos decode(WireReader in) {
        int x = in.readVarInt();
        int y = in.readVarInt();
        int z = in.readVarInt();
        return new WireBlockPos(x, y, z);
    }
}
