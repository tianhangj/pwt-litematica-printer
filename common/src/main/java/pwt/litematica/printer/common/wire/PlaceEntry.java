package pwt.litematica.printer.common.wire;

import java.util.Objects;

/**
 * Single placement coordinate and desired state within a {@code VerifiedMultiPlace} batch.
 */
public record PlaceEntry(WireBlockPos pos, WireBlockState targetState) {
    public PlaceEntry {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(targetState, "targetState");
    }

    public void encode(WireWriter out) {
        pos.encode(out);
        targetState.encode(out);
    }

    public static PlaceEntry decode(WireReader in) {
        WireBlockPos pos = WireBlockPos.decode(in);
        WireBlockState state = WireBlockState.decode(in);
        return new PlaceEntry(pos, state);
    }
}
