package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * C2S atomic same-tick sequence executing 1..{@link PrinterConstants#MAX_ATOMIC_SEQUENCE_SIZE} (4)
 * synchronous mod operations consecutively inside a single server tick.
 */
public record AtomicActionSequenceC2S(
        int requestId,
        boolean stopOnFailure,
        List<AtomicActionOp> actions
) {
    public AtomicActionSequenceC2S {
        Objects.requireNonNull(actions, "actions");
        actions = List.copyOf(actions);
        if (actions.isEmpty() || actions.size() > PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE) {
            throw new IllegalArgumentException(
                    "AtomicActionSequenceC2S action count must be in 1.."
                            + PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE + ", got " + actions.size()
            );
        }
        for (AtomicActionOp op : actions) {
            Objects.requireNonNull(op, "action");
        }
    }

    public int totalActionCost() {
        int total = 0;
        for (AtomicActionOp op : actions) {
            total += Math.max(1, op.actionCost());
        }
        return total;
    }

    public void encode(WireWriter out) {
        out.writeVarInt(requestId);
        out.writeBoolean(stopOnFailure);
        out.writeVarInt(actions.size());
        for (AtomicActionOp op : actions) {
            op.encode(out);
        }
    }

    public static AtomicActionSequenceC2S decode(WireReader in) {
        int requestId = in.readVarInt();
        boolean stopOnFailure = in.readBoolean();
        int count = in.readVarInt();
        if (count < 1 || count > PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE) {
            throw new IllegalArgumentException("Invalid AtomicActionSequenceC2S action count: " + count);
        }
        List<AtomicActionOp> actions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            actions.add(AtomicActionOp.decode(in));
        }
        return new AtomicActionSequenceC2S(requestId, stopOnFailure, actions);
    }
}
