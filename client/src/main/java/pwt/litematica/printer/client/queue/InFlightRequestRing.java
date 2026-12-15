package pwt.litematica.printer.client.queue;

import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Dynamic-capacity circular FIFO queue for tracking in-flight printer requests.
 * Supports safe online expansion and deferred contraction without dropping active entries,
 * plus O(1) lookup for in-flight block positions.
 */
public final class InFlightRequestRing {
    public static final int MIN_CAPACITY = 1;
    public static final int MAX_CAPACITY = 128;
    public static final int DEFAULT_CAPACITY = 32;

    private PendingAction[] buffer;
    private int head;
    private int size;
    private int pendingShrinkCapacity = -1;
    private final Map<WireBlockPos, Integer> inFlightPosCounts = new HashMap<>(64);

    public InFlightRequestRing() {
        this(DEFAULT_CAPACITY);
    }

    public InFlightRequestRing(int initialCapacity) {
        int cap = clampCapacity(initialCapacity);
        this.buffer = new PendingAction[cap];
    }

    public static int clampCapacity(int capacity) {
        return Math.max(MIN_CAPACITY, Math.min(MAX_CAPACITY, capacity));
    }

    public int capacity() {
        return buffer.length;
    }

    public int targetCapacity() {
        return pendingShrinkCapacity > 0 ? pendingShrinkCapacity : buffer.length;
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public boolean isShrinkPending() {
        return pendingShrinkCapacity > 0;
    }

    public boolean canEnqueue() {
        return canEnqueue(1);
    }

    public boolean canEnqueue(int count) {
        if (count <= 0) {
            return true;
        }
        if (pendingShrinkCapacity > 0) {
            return false;
        }
        return size + count <= buffer.length;
    }

    public int remainingCapacity() {
        if (pendingShrinkCapacity > 0) {
            return 0;
        }
        return Math.max(0, buffer.length - size);
    }

    public void setCapacity(int requestedCapacity) {
        int newCap = clampCapacity(requestedCapacity);
        if (newCap == buffer.length && pendingShrinkCapacity < 0) {
            return;
        }
        if (size <= newCap) {
            reallocate(newCap);
            pendingShrinkCapacity = -1;
        } else {
            pendingShrinkCapacity = newCap;
        }
    }

    public void enqueue(PendingAction action) {
        if (size >= buffer.length) {
            throw new IllegalStateException("InFlightRequestRing is full (capacity=" + buffer.length + ")");
        }
        int tail = (head + size) % buffer.length;
        buffer[tail] = action;
        size++;
        if (action != null) {
            action.forEachPos(pos -> inFlightPosCounts.merge(pos, 1, Integer::sum));
        }
    }

    public @Nullable PendingAction peekHead() {
        return size == 0 ? null : buffer[head];
    }

    public @Nullable PendingAction pollHead() {
        if (size == 0) {
            return null;
        }
        PendingAction action = buffer[head];
        buffer[head] = null;
        head = (head + 1) % buffer.length;
        size--;
        if (action != null) {
            action.forEachPos(pos -> inFlightPosCounts.computeIfPresent(pos, (k, v) -> v <= 1 ? null : v - 1));
        }
        if (pendingShrinkCapacity > 0 && size <= pendingShrinkCapacity) {
            reallocate(pendingShrinkCapacity);
            pendingShrinkCapacity = -1;
        }
        return action;
    }

    public void clear() {
        for (int i = 0; i < buffer.length; i++) {
            buffer[i] = null;
        }
        head = 0;
        size = 0;
        inFlightPosCounts.clear();
        if (pendingShrinkCapacity > 0) {
            buffer = new PendingAction[pendingShrinkCapacity];
            pendingShrinkCapacity = -1;
        }
    }

    public boolean referencesOuterSlot(int outerSlot) {
        for (int i = 0; i < size; i++) {
            PendingAction action = buffer[(head + i) % buffer.length];
            if (action != null && action.touchesOuterSlot(outerSlot)) {
                return true;
            }
        }
        return false;
    }

    public boolean containsPos(WireBlockPos pos) {
        return inFlightPosCounts.containsKey(pos);
    }

    public void forEachInOrder(Consumer<PendingAction> consumer) {
        for (int i = 0; i < size; i++) {
            PendingAction action = buffer[(head + i) % buffer.length];
            if (action != null) {
                consumer.accept(action);
            }
        }
    }

    public boolean isHeadTimedOut(long nowMs, long timeoutMs) {
        PendingAction action = peekHead();
        return action != null && (nowMs - action.sentAtMs()) > timeoutMs;
    }

    private void reallocate(int newCapacity) {
        PendingAction[] next = new PendingAction[newCapacity];
        for (int i = 0; i < size; i++) {
            next[i] = buffer[(head + i) % buffer.length];
        }
        this.buffer = next;
        this.head = 0;
    }
}
