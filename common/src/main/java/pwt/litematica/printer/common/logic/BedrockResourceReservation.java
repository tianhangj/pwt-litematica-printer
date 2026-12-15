package pwt.litematica.printer.common.logic;

/**
 * Per-tick resource reservation ledger preventing concurrent Bedrock tasks from
 * oversubscribing pistons, redstone torches, or temporary support blocks into deadlock.
 */
public final class BedrockResourceReservation {
    private int pistonsRemaining;
    private int torchesRemaining;
    private int supportsRemaining;

    public BedrockResourceReservation(int totalPistons, int totalTorches, int totalSupports) {
        this.pistonsRemaining = Math.max(0, totalPistons);
        this.torchesRemaining = Math.max(0, totalTorches);
        this.supportsRemaining = Math.max(0, totalSupports);
    }

    /**
     * Deducts materials still required by an already-active task.
     */
    public void deductInFlight(int pistonsNeeded, int torchesNeeded, int supportsNeeded) {
        this.pistonsRemaining = Math.max(0, this.pistonsRemaining - Math.max(0, pistonsNeeded));
        this.torchesRemaining = Math.max(0, this.torchesRemaining - Math.max(0, torchesNeeded));
        this.supportsRemaining = Math.max(0, this.supportsRemaining - Math.max(0, supportsNeeded));
    }

    public boolean canReserveNewTask(boolean needsSupport) {
        return pistonsRemaining >= 2
                && torchesRemaining >= 1
                && (!needsSupport || supportsRemaining >= 1);
    }

    public boolean hasSupportAvailable() {
        return supportsRemaining >= 1;
    }

    public boolean tryReserveNewTask(boolean needsSupport) {
        if (!canReserveNewTask(needsSupport)) {
            return false;
        }
        pistonsRemaining -= 2;
        torchesRemaining -= 1;
        if (needsSupport) {
            supportsRemaining -= 1;
        }
        return true;
    }

    public int pistonsRemaining() {
        return pistonsRemaining;
    }

    public int torchesRemaining() {
        return torchesRemaining;
    }

    public int supportsRemaining() {
        return supportsRemaining;
    }
}
