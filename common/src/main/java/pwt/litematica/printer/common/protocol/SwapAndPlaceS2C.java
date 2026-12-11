package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link SwapAndPlaceC2S}.
 */
public record SwapAndPlaceS2C(
        int requestId,
        SwapStatus swapStatus,
        PlaceStatus placeStatus,
        WireItemStack afterSource,
        WireItemStack afterHotbar
) {
    public SwapAndPlaceS2C {
        Objects.requireNonNull(swapStatus, "swapStatus");
        Objects.requireNonNull(placeStatus, "placeStatus");
        Objects.requireNonNull(afterSource, "afterSource");
        Objects.requireNonNull(afterHotbar, "afterHotbar");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(swapStatus.wireId());
        out.writeByte(placeStatus.wireId());
        afterSource.encode(out);
        afterHotbar.encode(out);
    }

    public static SwapAndPlaceS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        SwapStatus swapStatus = SwapStatus.fromWireByte(in.readByte());
        PlaceStatus placeStatus = PlaceStatus.fromWireByte(in.readByte());
        WireItemStack afterSource = WireItemStack.decode(in);
        WireItemStack afterHotbar = WireItemStack.decode(in);
        return new SwapAndPlaceS2C(requestId, swapStatus, placeStatus, afterSource, afterHotbar);
    }
}
