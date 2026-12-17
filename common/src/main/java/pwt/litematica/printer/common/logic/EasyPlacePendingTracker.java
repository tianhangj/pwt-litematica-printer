package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java in-flight and cooldown tracker for Easy Place requests sent directly
 * while the auto-printer state engine is {@code IDLE}.
 * Allocates strictly negative {@code requestId}s ({@code -1, -2, ...}) so they never
 * collide with the positive {@code requestId}s used by {@code ClientPrinterStateEngine}.
 */
public final class EasyPlacePendingTracker {
    public static final long SUCCESS_COOLDOWN_MS = 150L;
    public static final long FAILURE_COOLDOWN_MS = 400L;
    public static final long DEFAULT_TIMEOUT_MS = 5000L;

    public record PendingRequest(
            int requestId,
            WireBlockPos pos,
            int targetOuterSlot,
            int sourceOuterSlot,
            int effectiveDelta,
            boolean usedSwap,
            String itemId,
            String blockId,
            long sentAtMs
    ) {
        public PendingRequest {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(itemId, "itemId");
            Objects.requireNonNull(blockId, "blockId");
        }
    }

    private final Map<Integer, PendingRequest> pendingByRequestId = new HashMap<>();
    private final Map<WireBlockPos, Integer> inFlightByPos = new HashMap<>();
    private final Map<WireBlockPos, Long> cooldownUntilMs = new HashMap<>();
    private int nextNegativeRequestId = -1;

    public synchronized int nextRequestId() {
        int id = nextNegativeRequestId;
        if (id >= 0) {
            id = -1;
        }
        nextNegativeRequestId = (id == Integer.MIN_VALUE) ? -1 : (id - 1);
        return id;
    }

    public synchronized boolean isPosInFlightOrCooldown(WireBlockPos pos, long nowMs) {
        if (pos == null) {
            return false;
        }
        if (inFlightByPos.getOrDefault(pos, 0) > 0) {
            return true;
        }
        Long until = cooldownUntilMs.get(pos);
        if (until == null) {
            return false;
        }
        if (nowMs >= until) {
            cooldownUntilMs.remove(pos);
            return false;
        }
        return true;
    }

    public synchronized boolean hasPendingSwap() {
        for (PendingRequest req : pendingByRequestId.values()) {
            if (req.usedSwap()) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean isOuterSlotBusy(int outerSlot) {
        for (PendingRequest req : pendingByRequestId.values()) {
            if (req.targetOuterSlot() == outerSlot || req.sourceOuterSlot() == outerSlot) {
                return true;
            }
        }
        return false;
    }

    public synchronized int pendingConsumptionForOuterSlot(int outerSlot) {
        int total = 0;
        for (PendingRequest req : pendingByRequestId.values()) {
            if (req.targetOuterSlot() == outerSlot && req.effectiveDelta() > 0) {
                total += req.effectiveDelta();
            }
        }
        return total;
    }

    public synchronized void register(PendingRequest req) {
        Objects.requireNonNull(req, "req");
        PendingRequest previous = pendingByRequestId.put(req.requestId(), req);
        if (previous != null) {
            decrementInFlightPos(previous.pos());
        }
        inFlightByPos.merge(req.pos(), 1, Integer::sum);
    }

    /**
     * Marks a tracked request as completed, clears its in-flight position entry,
     * and applies a short cooldown before the same block position can be targeted again.
     *
     * @return the removed {@link PendingRequest}, or {@code null} if {@code requestId} is unknown
     */
    public synchronized PendingRequest complete(int requestId, boolean success, long nowMs) {
        return complete(requestId, success, nowMs, FAILURE_COOLDOWN_MS);
    }

    /**
     * Marks a tracked request as completed with a custom failure cooldown (in ms),
     * clears its in-flight position entry, and applies cooldown when positive.
     *
     * @return the removed {@link PendingRequest}, or {@code null} if {@code requestId} is unknown
     */
    public synchronized PendingRequest complete(int requestId, boolean success, long nowMs, long failureCooldownMs) {
        PendingRequest removed = pendingByRequestId.remove(requestId);
        if (removed == null) {
            return null;
        }
        decrementInFlightPos(removed.pos());
        long cooldownMs = success ? SUCCESS_COOLDOWN_MS : Math.max(0L, failureCooldownMs);
        if (cooldownMs > 0L) {
            cooldownUntilMs.put(removed.pos(), nowMs + cooldownMs);
        } else {
            cooldownUntilMs.remove(removed.pos());
        }
        return removed;
    }

    public synchronized void pruneExpired(long nowMs, long timeoutMs) {
        pruneExpiredAndReturnIds(nowMs, timeoutMs);
    }

    public synchronized List<Integer> pruneExpiredAndReturnIds(long nowMs, long timeoutMs) {
        List<Integer> expiredIds = List.of();
        if (timeoutMs > 0L && !pendingByRequestId.isEmpty()) {
            Iterator<Map.Entry<Integer, PendingRequest>> it = pendingByRequestId.entrySet().iterator();
            while (it.hasNext()) {
                PendingRequest req = it.next().getValue();
                if (nowMs - req.sentAtMs() >= timeoutMs) {
                    if (expiredIds.isEmpty()) {
                        expiredIds = new ArrayList<>();
                    }
                    expiredIds.add(req.requestId());
                    it.remove();
                    decrementInFlightPos(req.pos());
                }
            }
        }
        if (!cooldownUntilMs.isEmpty()) {
            cooldownUntilMs.entrySet().removeIf(entry -> nowMs >= entry.getValue());
        }
        return expiredIds;
    }

    public synchronized void clear() {
        pendingByRequestId.clear();
        inFlightByPos.clear();
        cooldownUntilMs.clear();
    }

    public synchronized int inFlightCount() {
        return pendingByRequestId.size();
    }

    private void decrementInFlightPos(WireBlockPos pos) {
        Integer count = inFlightByPos.get(pos);
        if (count == null || count <= 1) {
            inFlightByPos.remove(pos);
        } else {
            inFlightByPos.put(pos, count - 1);
        }
    }
}
