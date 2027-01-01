package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntPredicate;

/**
 * Pure-Java state tracker for optimistic client block predictions and deterministic
 * server-response / timeout rollbacks.
 *
 * @param <S> block state representation
 */
public final class OptimisticPlacementTrackerCore<S> {
    public record CellPrediction<S>(WireBlockPos pos, S beforeState, S predictedState) {
        public CellPrediction {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(beforeState, "beforeState");
            Objects.requireNonNull(predictedState, "predictedState");
        }
    }

    public record RollbackOp<S>(WireBlockPos pos, S restoreState) {
        public RollbackOp {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(restoreState, "restoreState");
        }
    }

    private static final class CellState<S> {
        S knownServerState;
        final LinkedHashMap<Integer, S> activeByRequest = new LinkedHashMap<>();

        CellState(S knownServerState) {
            this.knownServerState = knownServerState;
        }
    }

    private record RequestRecord(
            int requestId,
            long createdAtMs,
            List<List<WireBlockPos>> entryCells
    ) {
    }

    private final Map<WireBlockPos, CellState<S>> cells = new HashMap<>();
    private final PackedLongCellTable<S> packedCells = new PackedLongCellTable<>();
    private final LinkedHashMap<Integer, RequestRecord> requests = new LinkedHashMap<>();
    private volatile int cachedCellCount;
    private volatile int cachedRequestCount;

    private static boolean canPack(int x, int y, int z) {
        return x >= -33_554_432 && x <= 33_554_431
                && z >= -33_554_432 && z <= 33_554_431
                && y >= -2048 && y <= 2047;
    }

    private static long pack(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) z & 0x3FFFFFFL) << 12)
                | ((long) y & 0xFFFL);
    }

    private void putCell(WireBlockPos pos, CellState<S> cell) {
        cells.put(pos, cell);
        if (canPack(pos.x(), pos.y(), pos.z())) {
            packedCells.put(pack(pos.x(), pos.y(), pos.z()), cell);
        }
        cachedCellCount = cells.size();
    }

    private void removeCell(WireBlockPos pos) {
        if (cells.remove(pos) != null && canPack(pos.x(), pos.y(), pos.z())) {
            packedCells.remove(pack(pos.x(), pos.y(), pos.z()));
        }
        cachedCellCount = cells.size();
    }

    private static final class PackedLongCellTable<S> {
        private long[] keys = new long[32];
        @SuppressWarnings("unchecked")
        private CellState<S>[] values = (CellState<S>[]) new CellState<?>[32];
        private int mask = 31;
        private int size;

        private static int mix(long k) {
            k ^= (k >>> 33);
            k *= 0xff51afd7ed558ccdL;
            k ^= (k >>> 33);
            k *= 0xc4ceb9fe1a85ec53L;
            k ^= (k >>> 33);
            return (int) k;
        }

        CellState<S> get(long key) {
            if (size == 0) {
                return null;
            }
            int slot = mix(key) & mask;
            while (true) {
                CellState<S> v = values[slot];
                if (v == null) {
                    return null;
                }
                if (keys[slot] == key) {
                    return v;
                }
                slot = (slot + 1) & mask;
            }
        }

        void put(long key, CellState<S> value) {
            if ((size + 1) * 2 >= keys.length) {
                rehash(keys.length << 1);
            }
            int slot = mix(key) & mask;
            while (true) {
                CellState<S> v = values[slot];
                if (v == null) {
                    keys[slot] = key;
                    values[slot] = value;
                    size++;
                    return;
                }
                if (keys[slot] == key) {
                    values[slot] = value;
                    return;
                }
                slot = (slot + 1) & mask;
            }
        }

        void remove(long key) {
            if (size == 0) {
                return;
            }
            int slot = mix(key) & mask;
            while (true) {
                CellState<S> v = values[slot];
                if (v == null) {
                    return;
                }
                if (keys[slot] == key) {
                    shiftDelete(slot);
                    size--;
                    return;
                }
                slot = (slot + 1) & mask;
            }
        }

        void clear() {
            if (size == 0) {
                return;
            }
            for (int i = 0; i < values.length; i++) {
                values[i] = null;
            }
            size = 0;
        }

        private void shiftDelete(int pos) {
            int last;
            while (true) {
                last = pos;
                pos = (pos + 1) & mask;
                while (true) {
                    CellState<S> cur = values[pos];
                    if (cur == null) {
                        values[last] = null;
                        return;
                    }
                    int ideal = mix(keys[pos]) & mask;
                    if (last <= pos ? (last >= ideal || ideal > pos) : (last >= ideal && ideal > pos)) {
                        break;
                    }
                    pos = (pos + 1) & mask;
                }
                keys[last] = keys[pos];
                values[last] = values[pos];
            }
        }

        @SuppressWarnings("unchecked")
        private void rehash(int newCap) {
            long[] oldKeys = this.keys;
            CellState<S>[] oldVals = this.values;
            this.keys = new long[newCap];
            this.values = (CellState<S>[]) new CellState<?>[newCap];
            this.mask = newCap - 1;
            this.size = 0;
            for (int i = 0; i < oldVals.length; i++) {
                CellState<S> v = oldVals[i];
                if (v != null) {
                    put(oldKeys[i], v);
                }
            }
        }
    }

    public synchronized void recordPlacement(
            int requestId,
            List<List<CellPrediction<S>>> entryPredictions,
            long nowMs
    ) {
        Objects.requireNonNull(entryPredictions, "entryPredictions");
        if (entryPredictions.isEmpty()) {
            return;
        }

        List<List<WireBlockPos>> entryCells = new ArrayList<>(entryPredictions.size());
        boolean anyRecorded = false;
        for (List<CellPrediction<S>> predictions : entryPredictions) {
            if (predictions == null || predictions.isEmpty()) {
                entryCells.add(List.of());
                continue;
            }
            List<WireBlockPos> posList = new ArrayList<>(predictions.size());
            for (CellPrediction<S> pred : predictions) {
                CellState<S> cell = cells.get(pred.pos());
                if (cell == null) {
                    cell = new CellState<>(pred.beforeState());
                    putCell(pred.pos(), cell);
                }
                cell.activeByRequest.put(requestId, pred.predictedState());
                posList.add(pred.pos());
                anyRecorded = true;
            }
            entryCells.add(List.copyOf(posList));
        }

        if (anyRecorded) {
            requests.put(requestId, new RequestRecord(requestId, nowMs, List.copyOf(entryCells)));
            cachedRequestCount = requests.size();
        }
    }

    public synchronized void onServerBlockUpdate(WireBlockPos pos, S authoritativeState) {
        if (pos == null || authoritativeState == null || cachedCellCount == 0) {
            return;
        }
        CellState<S> cell = lookupCell(pos.x(), pos.y(), pos.z(), pos);
        if (cell != null) {
            cell.knownServerState = authoritativeState;
        }
    }

    public synchronized void onServerBlockUpdate(int x, int y, int z, S authoritativeState) {
        if (authoritativeState == null || cachedCellCount == 0) {
            return;
        }
        CellState<S> cell = canPack(x, y, z) ? packedCells.get(pack(x, y, z)) : cells.get(new WireBlockPos(x, y, z));
        if (cell != null) {
            cell.knownServerState = authoritativeState;
        }
    }

    public synchronized void onServerChunkLoad(int chunkX, int chunkZ) {
        if (cells.isEmpty() && requests.isEmpty()) {
            return;
        }

        Iterator<Map.Entry<WireBlockPos, CellState<S>>> cellIt = cells.entrySet().iterator();
        while (cellIt.hasNext()) {
            WireBlockPos pos = cellIt.next().getKey();
            if ((pos.x() >> 4) == chunkX && (pos.z() >> 4) == chunkZ) {
                cellIt.remove();
                if (canPack(pos.x(), pos.y(), pos.z())) {
                    packedCells.remove(pack(pos.x(), pos.y(), pos.z()));
                }
            }
        }
        cachedCellCount = cells.size();

        Iterator<Map.Entry<Integer, RequestRecord>> reqIt = requests.entrySet().iterator();
        while (reqIt.hasNext()) {
            Map.Entry<Integer, RequestRecord> entry = reqIt.next();
            RequestRecord record = entry.getValue();
            List<List<WireBlockPos>> filteredEntries = new ArrayList<>(record.entryCells().size());
            boolean anyRemaining = false;
            for (List<WireBlockPos> posList : record.entryCells()) {
                if (posList.isEmpty()) {
                    filteredEntries.add(List.of());
                    continue;
                }
                List<WireBlockPos> kept = new ArrayList<>(posList.size());
                for (WireBlockPos pos : posList) {
                    if ((pos.x() >> 4) != chunkX || (pos.z() >> 4) != chunkZ) {
                        kept.add(pos);
                        anyRemaining = true;
                    }
                }
                filteredEntries.add(kept.isEmpty() ? List.of() : List.copyOf(kept));
            }
            if (!anyRemaining) {
                reqIt.remove();
            } else {
                entry.setValue(new RequestRecord(record.requestId(), record.createdAtMs(), List.copyOf(filteredEntries)));
            }
        }
        cachedRequestCount = requests.size();
    }

    public synchronized List<RollbackOp<S>> completeRequest(int requestId, long successMask) {
        RequestRecord record = requests.remove(requestId);
        if (record == null) {
            return List.of();
        }
        cachedRequestCount = requests.size();

        LinkedHashMap<WireBlockPos, S> rollbacks = new LinkedHashMap<>();
        List<List<WireBlockPos>> entryCells = record.entryCells();
        for (int i = 0; i < entryCells.size(); i++) {
            boolean succeeded = i < 64 && ((successMask & (1L << i)) != 0L);
            for (WireBlockPos pos : entryCells.get(i)) {
                CellState<S> cell = cells.get(pos);
                if (cell == null) {
                    continue;
                }
                S predictedByThis = cell.activeByRequest.remove(requestId);
                if (succeeded) {
                    if (cell.activeByRequest.isEmpty()) {
                        removeCell(pos);
                    } else if (predictedByThis != null) {
                        cell.knownServerState = predictedByThis;
                    }
                } else {
                    if (cell.activeByRequest.isEmpty()) {
                        removeCell(pos);
                        rollbacks.put(pos, cell.knownServerState);
                    }
                }
            }
        }

        if (rollbacks.isEmpty()) {
            return List.of();
        }
        List<RollbackOp<S>> result = new ArrayList<>(rollbacks.size());
        for (Map.Entry<WireBlockPos, S> entry : rollbacks.entrySet()) {
            result.add(new RollbackOp<>(entry.getKey(), entry.getValue()));
        }
        return result;
    }

    public synchronized List<RollbackOp<S>> rollbackRequest(int requestId) {
        return completeRequest(requestId, 0L);
    }

    public synchronized List<RollbackOp<S>> rollbackMatchingRequests(IntPredicate requestIdPredicate) {
        Objects.requireNonNull(requestIdPredicate, "requestIdPredicate");
        if (requests.isEmpty()) {
            return List.of();
        }
        List<Integer> matchingIds = new ArrayList<>();
        for (Integer reqId : requests.keySet()) {
            if (requestIdPredicate.test(reqId)) {
                matchingIds.add(reqId);
            }
        }
        if (matchingIds.isEmpty()) {
            return List.of();
        }
        LinkedHashMap<WireBlockPos, S> merged = new LinkedHashMap<>();
        for (int reqId : matchingIds) {
            for (RollbackOp<S> op : completeRequest(reqId, 0L)) {
                merged.put(op.pos(), op.restoreState());
            }
        }
        if (merged.isEmpty()) {
            return List.of();
        }
        List<RollbackOp<S>> result = new ArrayList<>(merged.size());
        for (Map.Entry<WireBlockPos, S> entry : merged.entrySet()) {
            result.add(new RollbackOp<>(entry.getKey(), entry.getValue()));
        }
        return result;
    }

    public synchronized List<RollbackOp<S>> pruneExpired(long nowMs, long timeoutMs) {
        if (timeoutMs <= 0L || requests.isEmpty()) {
            return List.of();
        }
        List<Integer> expiredIds = new ArrayList<>();
        for (RequestRecord record : requests.values()) {
            if (nowMs - record.createdAtMs() >= timeoutMs) {
                expiredIds.add(record.requestId());
            }
        }
        if (expiredIds.isEmpty()) {
            return List.of();
        }
        LinkedHashMap<WireBlockPos, S> merged = new LinkedHashMap<>();
        for (int reqId : expiredIds) {
            for (RollbackOp<S> op : completeRequest(reqId, 0L)) {
                merged.put(op.pos(), op.restoreState());
            }
        }
        if (merged.isEmpty()) {
            return List.of();
        }
        List<RollbackOp<S>> result = new ArrayList<>(merged.size());
        for (Map.Entry<WireBlockPos, S> entry : merged.entrySet()) {
            result.add(new RollbackOp<>(entry.getKey(), entry.getValue()));
        }
        return result;
    }

    private CellState<S> lookupCell(int x, int y, int z, WireBlockPos fallbackPos) {
        if (canPack(x, y, z)) {
            return packedCells.get(pack(x, y, z));
        }
        return cells.get(fallbackPos != null ? fallbackPos : new WireBlockPos(x, y, z));
    }

    public boolean hasPending() {
        return cachedCellCount > 0 || cachedRequestCount > 0;
    }

    public boolean hasPendingCells() {
        return cachedCellCount > 0;
    }

    public boolean hasPendingAt(WireBlockPos pos) {
        if (pos == null || cachedCellCount == 0) {
            return false;
        }
        synchronized (this) {
            return cachedCellCount != 0 && lookupCell(pos.x(), pos.y(), pos.z(), pos) != null;
        }
    }

    public boolean hasPendingAt(int x, int y, int z) {
        if (cachedCellCount == 0) {
            return false;
        }
        synchronized (this) {
            return cachedCellCount != 0 && lookupCell(x, y, z, null) != null;
        }
    }

    public S getConfirmedState(WireBlockPos pos) {
        if (pos == null || cachedCellCount == 0) {
            return null;
        }
        synchronized (this) {
            if (cachedCellCount == 0) {
                return null;
            }
            CellState<S> cell = lookupCell(pos.x(), pos.y(), pos.z(), pos);
            return cell != null ? cell.knownServerState : null;
        }
    }

    public S getConfirmedState(int x, int y, int z) {
        if (cachedCellCount == 0) {
            return null;
        }
        synchronized (this) {
            if (cachedCellCount == 0) {
                return null;
            }
            CellState<S> cell = lookupCell(x, y, z, null);
            return cell != null ? cell.knownServerState : null;
        }
    }

    public int pendingRequestCount() {
        return cachedRequestCount;
    }

    public int pendingCellCount() {
        return cachedCellCount;
    }

    public synchronized void clearWithoutRollback() {
        cells.clear();
        packedCells.clear();
        requests.clear();
        cachedCellCount = 0;
        cachedRequestCount = 0;
    }
}
