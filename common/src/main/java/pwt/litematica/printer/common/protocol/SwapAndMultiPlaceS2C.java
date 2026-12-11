package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Confirmation payload for {@link SwapAndMultiPlaceC2S}.
 */
public record SwapAndMultiPlaceS2C(
        int requestId,
        SwapStatus swapStatus,
        long successMask,
        WireItemStack afterSource,
        WireItemStack afterHotbar
) {
    public SwapAndMultiPlaceS2C {
        Objects.requireNonNull(swapStatus, "swapStatus");
        Objects.requireNonNull(afterSource, "afterSource");
        Objects.requireNonNull(afterHotbar, "afterHotbar");
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(swapStatus.wireId());
        out.writeLong(successMask);
        afterSource.encode(out);
        afterHotbar.encode(out);
    }

    public static SwapAndMultiPlaceS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        SwapStatus swapStatus = SwapStatus.fromWireByte(in.readByte());
        long successMask = in.readLong();
        WireItemStack afterSource = WireItemStack.decode(in);
        WireItemStack afterHotbar = WireItemStack.decode(in);
        return new SwapAndMultiPlaceS2C(requestId, swapStatus, successMask, afterSource, afterHotbar);
    }
}
