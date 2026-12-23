package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Arrays;
import java.util.Objects;

/**
 * Confirmation payload for {@link VerifiedMultiInstantBreakC2S}, returning a 64-bit success mask.
 * When all entries succeed, {@code perEntryFailReasons} is sent as an empty array to avoid redundant bytes.
 */
public record VerifiedMultiInstantBreakS2C(
        int requestId,
        long successMask,
        byte[] perEntryFailReasons,
        WireItemStack afterHotbarStack
) {
    public VerifiedMultiInstantBreakS2C {
        if (perEntryFailReasons == null) {
            perEntryFailReasons = new byte[0];
        } else {
            if (perEntryFailReasons.length > PrinterConstants.MAX_BATCH_SIZE) {
                throw new IllegalArgumentException("perEntryFailReasons exceeds max batch size: " + perEntryFailReasons.length);
            }
            perEntryFailReasons = Arrays.copyOf(perEntryFailReasons, perEntryFailReasons.length);
        }
        Objects.requireNonNull(afterHotbarStack, "afterHotbarStack");
    }

    @Override
    public byte[] perEntryFailReasons() {
        return Arrays.copyOf(perEntryFailReasons, perEntryFailReasons.length);
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeLong(successMask);
        out.writeByteArray(perEntryFailReasons);
        afterHotbarStack.encode(out);
    }

    public static VerifiedMultiInstantBreakS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        long successMask = in.readLong();
        byte[] reasons = in.readByteArray(PrinterConstants.MAX_BATCH_SIZE);
        WireItemStack afterHotbarStack = WireItemStack.decode(in);
        return new VerifiedMultiInstantBreakS2C(requestId, successMask, reasons, afterHotbarStack);
    }
}
