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
    private final LinkedHashMap<Integer, RequestRecord> requests = new LinkedHashMap<>();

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
                CellState<S> cell = cells.computeIfAbsent(
                        pred.pos(),
                        ignored -> new CellState<>(pred.beforeState())
                );
                cell.activeByRequest.put(requestId, pred.predictedState());
                posList.add(pred.pos());
                anyRecorded = true;
            }
            entryCells.add(List.copyOf(posList));
        }

        if (anyRecorded) {
            requests.put(requestId, new RequestRecord(requestId, nowMs, List.copyOf(entryCells)));
        }
    }

    public synchronized void onServerBlockUpdate(WireBlockPos pos, S authoritativeState) {
        if (pos == null || authoritativeState == null) {
            return;
        }
        CellState<S> cell = cells.get(pos);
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
            }
        }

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
    }

    public synchronized List<RollbackOp<S>> completeRequest(int requestId, long successMask) {
        RequestRecord record = requests.remove(requestId);
        if (record == null) {
            return List.of();
        }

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
                        cells.remove(pos);
                    } else if (predictedByThis != null) {
                        cell.knownServerState = predictedByThis;
                    }
                } else {
                    if (cell.activeByRequest.isEmpty()) {
                        cells.remove(pos);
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

    public synchronized boolean hasPendingAt(WireBlockPos pos) {
        return pos != null && cells.containsKey(pos);
    }

    public synchronized S getConfirmedState(WireBlockPos pos) {
        if (pos == null) {
            return null;
        }
        CellState<S> cell = cells.get(pos);
        return cell != null ? cell.knownServerState : null;
    }

    public synchronized int pendingRequestCount() {
        return requests.size();
    }

    public synchronized int pendingCellCount() {
        return cells.size();
    }

    public synchronized void clearWithoutRollback() {
        cells.clear();
        requests.clear();
    }
}
