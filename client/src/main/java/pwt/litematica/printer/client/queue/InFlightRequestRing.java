package pwt.litematica.printer.client.queue;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Dynamic-capacity circular FIFO queue for tracking in-flight printer requests.
 * Supports safe online expansion and deferred contraction without dropping active entries,
 * plus O(1) lookup for in-flight block positions and outer inventory slots.
 */
public final class InFlightRequestRing {
    public static final int MIN_CAPACITY = 1;
    public static final int MAX_CAPACITY = 128;
    public static final int DEFAULT_CAPACITY = 32;

    private PendingAction[] buffer;
    private int head;
    private int size;
    private int pendingShrinkCapacity = -1;
    private final Long2IntOpenHashMap inFlightPackedPosCounts = new Long2IntOpenHashMap(64);
    private @Nullable Map<WireBlockPos, Integer> overflowPosCounts;
    private final int[] outerSlotRefCounts = new int[PrinterConstants.OFFHAND_SLOT + 1];

    public InFlightRequestRing() {
        this(DEFAULT_CAPACITY);
    }

    public InFlightRequestRing(int initialCapacity) {
        int cap = clampCapacity(initialCapacity);
        this.buffer = new PendingAction[cap];
        this.inFlightPackedPosCounts.defaultReturnValue(0);
    }

    private static boolean canPack(int x, int y, int z) {
        return x >= -33_554_432 && x <= 33_554_431
                && z >= -33_554_432 && z <= 33_554_431
                && y >= -2048 && y <= 2047;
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
            action.forEachPos(this::incrementPosCount);
            action.forEachTouchedOuterSlot(slot -> {
                if (SlotRef.isValidOuterSlot(slot)) {
                    outerSlotRefCounts[slot]++;
                }
            });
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
            action.forEachPos(this::decrementPosCount);
            action.forEachTouchedOuterSlot(slot -> {
                if (SlotRef.isValidOuterSlot(slot) && outerSlotRefCounts[slot] > 0) {
                    outerSlotRefCounts[slot]--;
                }
            });
        }
        if (pendingShrinkCapacity > 0 && size <= pendingShrinkCapacity) {
            reallocate(pendingShrinkCapacity);
            pendingShrinkCapacity = -1;
        }
        return action;
    }

    public void clear() {
        Arrays.fill(buffer, null);
        head = 0;
        size = 0;
        inFlightPackedPosCounts.clear();
        if (overflowPosCounts != null) {
            overflowPosCounts.clear();
        }
        Arrays.fill(outerSlotRefCounts, 0);
        if (pendingShrinkCapacity > 0) {
            buffer = new PendingAction[pendingShrinkCapacity];
            pendingShrinkCapacity = -1;
        }
    }

    public boolean referencesOuterSlot(int outerSlot) {
        return size > 0 && SlotRef.isValidOuterSlot(outerSlot) && outerSlotRefCounts[outerSlot] > 0;
    }

    public boolean containsPos(WireBlockPos pos) {
        return pos != null && containsPos(pos.x(), pos.y(), pos.z());
    }

    public boolean containsPos(int x, int y, int z) {
        if (size == 0) {
            return false;
        }
        if (canPack(x, y, z)) {
            return inFlightPackedPosCounts.get(BlockPos.asLong(x, y, z)) > 0;
        }
        return overflowPosCounts != null && overflowPosCounts.containsKey(new WireBlockPos(x, y, z));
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

    private void incrementPosCount(WireBlockPos pos) {
        if (canPack(pos.x(), pos.y(), pos.z())) {
            inFlightPackedPosCounts.addTo(BlockPos.asLong(pos.x(), pos.y(), pos.z()), 1);
        } else {
            if (overflowPosCounts == null) {
                overflowPosCounts = new HashMap<>(4);
            }
            overflowPosCounts.merge(pos, 1, Integer::sum);
        }
    }

    private void decrementPosCount(WireBlockPos pos) {
        if (canPack(pos.x(), pos.y(), pos.z())) {
            long key = BlockPos.asLong(pos.x(), pos.y(), pos.z());
            int prev = inFlightPackedPosCounts.get(key);
            if (prev <= 1) {
                inFlightPackedPosCounts.remove(key);
            } else {
                inFlightPackedPosCounts.put(key, prev - 1);
            }
        } else if (overflowPosCounts != null) {
            overflowPosCounts.computeIfPresent(pos, (k, v) -> v <= 1 ? null : v - 1);
        }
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
