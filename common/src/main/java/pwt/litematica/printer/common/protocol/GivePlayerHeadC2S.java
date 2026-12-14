package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Client-to-server request to grant a {@code minecraft:player_head} by player name or base64 texture.
 */
public record GivePlayerHeadC2S(
        int requestId,
        PlayerHeadMode mode,
        String value
) {
    public GivePlayerHeadC2S {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("value must not be empty");
        }
        int maxLen = maxLengthFor(mode);
        if (value.length() > maxLen) {
            throw new IllegalArgumentException("value exceeds max length " + maxLen + ": " + value.length());
        }
    }

    public static int maxLengthFor(PlayerHeadMode mode) {
        return switch (mode) {
            case PLAYER_NAME -> PrinterConstants.PLAYER_HEAD_MAX_NAME_LENGTH;
            case TEXTURE -> PrinterConstants.PLAYER_HEAD_MAX_TEXTURE_LENGTH;
        };
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeByte(mode.wireId());
        out.writeUtf(value, maxLengthFor(mode));
    }

    public static GivePlayerHeadC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        PlayerHeadMode mode = PlayerHeadMode.fromWireByte(in.readByte());
        String value = in.readUtf(maxLengthFor(mode));
        return new GivePlayerHeadC2S(requestId, mode, value);
    }
}
