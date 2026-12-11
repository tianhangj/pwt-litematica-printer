package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Server-verified sign text update request that does not require opening the vanilla sign UI.
 */
public record VerifiedSignUpdateC2S(
        int requestId,
        WireBlockPos pos,
        boolean frontText,
        List<String> lines
) {
    public VerifiedSignUpdateC2S {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(lines, "lines");
        if (lines.size() != PrinterConstants.SIGN_LINE_COUNT) {
            throw new IllegalArgumentException(
                    "lines size must be " + PrinterConstants.SIGN_LINE_COUNT + ": " + lines.size()
            );
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Objects.requireNonNull(line, "line[" + i + "]");
            if (line.length() > PrinterConstants.SIGN_MAX_LINE_LENGTH) {
                throw new IllegalArgumentException(
                        "line[" + i + "] exceeds max length " + PrinterConstants.SIGN_MAX_LINE_LENGTH + ": " + line.length()
                );
            }
        }
        lines = List.copyOf(lines);
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        pos.encode(out);
        out.writeBoolean(frontText);
        for (int i = 0; i < PrinterConstants.SIGN_LINE_COUNT; i++) {
            out.writeUtf(lines.get(i), PrinterConstants.SIGN_MAX_LINE_LENGTH);
        }
    }

    public static VerifiedSignUpdateC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        WireBlockPos pos = WireBlockPos.decode(in);
        boolean frontText = in.readBoolean();
        List<String> lines = new ArrayList<>(PrinterConstants.SIGN_LINE_COUNT);
        for (int i = 0; i < PrinterConstants.SIGN_LINE_COUNT; i++) {
            lines.add(in.readUtf(PrinterConstants.SIGN_MAX_LINE_LENGTH));
        }
        return new VerifiedSignUpdateC2S(requestId, pos, frontText, lines);
    }
}
