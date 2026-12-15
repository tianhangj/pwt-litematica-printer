package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * S2C per-step confirmation list for {@link AtomicActionSequenceC2S}.
 */
public record AtomicActionSequenceS2C(
        int requestId,
        List<AtomicActionResult> results
) {
    public AtomicActionSequenceS2C {
        Objects.requireNonNull(results, "results");
        results = List.copyOf(results);
        if (results.size() > PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE) {
            throw new IllegalArgumentException(
                    "AtomicActionSequenceS2C result count exceeds max "
                            + PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE + ": " + results.size()
            );
        }
        for (AtomicActionResult res : results) {
            Objects.requireNonNull(res, "result");
        }
    }

    public boolean allSucceeded() {
        if (results.isEmpty()) {
            return false;
        }
        for (AtomicActionResult res : results) {
            if (!res.succeeded()) {
                return false;
            }
        }
        return true;
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeVarInt(results.size());
        for (AtomicActionResult res : results) {
            res.encode(out);
        }
    }

    public static AtomicActionSequenceS2C decode(WireReader in) {
        int requestId = in.readVarInt();
        int count = in.readVarInt();
        if (count < 0 || count > PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE) {
            throw new IllegalArgumentException("Invalid AtomicActionSequenceS2C result count: " + count);
        }
        List<AtomicActionResult> results = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            results.add(AtomicActionResult.decode(in));
        }
        return new AtomicActionSequenceS2C(requestId, results);
    }
}
