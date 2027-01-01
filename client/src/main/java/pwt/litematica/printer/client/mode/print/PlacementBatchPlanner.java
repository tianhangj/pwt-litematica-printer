package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.scheduler.ScheduleMode;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Groups candidate placements by material, topologically orders dependencies
 * (lower Y and already-supported positions before neighbors that depend on them),
 * and dispatches {@code VerifiedMultiPlace} / {@code SwapAndMultiPlace} batches.
 */
public final class PlacementBatchPlanner {
    private static final Direction[] ALL_DIRECTIONS = Direction.values();

    public record Candidate(
            BlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            int expectedDelta,
            boolean requireEmptyShulker
    ) {
    }

    private record GroupKey(String itemId, boolean requireEmptyShulker) {
    }

    private final List<Candidate> candidates = new ArrayList<>();

    public void clear() {
        candidates.clear();
    }

    public boolean isEmpty() {
        return candidates.isEmpty();
    }

    public int size() {
        return candidates.size();
    }

    public void add(Candidate candidate) {
        candidates.add(candidate);
    }

    public void flush(Minecraft mc) {
        if (candidates.isEmpty() || mc.player == null || mc.level == null) {
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.canScheduleNewRequests()) {
            return;
        }

        int serverMaxBatch = PrinterServerGuard.get().serverHello() != null
                ? PrinterServerGuard.get().serverHello().maxBatchSize()
                : PrinterConstants.MAX_BATCH_SIZE;
        int batchLimit = Math.max(1, Math.min(PrinterSettings.get().multiPlaceBatchSize(), serverMaxBatch));

        Map<GroupKey, List<Candidate>> groups = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            groups.computeIfAbsent(new GroupKey(candidate.itemId(), candidate.requireEmptyShulker()), k -> new ArrayList<>())
                    .add(candidate);
        }

        WireItemStack heldStack = engine.optimisticSnapshot().getPlayerStack(engine.printerHotbarSlot());
        String heldItemId = heldStack.empty() ? null : heldStack.itemId();
        List<Map.Entry<GroupKey, List<Candidate>>> orderedGroups = new ArrayList<>(groups.size());
        if (heldItemId != null) {
            for (Map.Entry<GroupKey, List<Candidate>> entry : groups.entrySet()) {
                if (heldItemId.equals(entry.getKey().itemId())) {
                    orderedGroups.add(entry);
                }
            }
        }
        for (Map.Entry<GroupKey, List<Candidate>> entry : groups.entrySet()) {
            if (heldItemId == null || !heldItemId.equals(entry.getKey().itemId())) {
                orderedGroups.add(entry);
            }
        }

        Vec3 eye = mc.player.getEyePosition();
        boolean creative = mc.player.hasInfiniteMaterials();
        for (Map.Entry<GroupKey, List<Candidate>> entry : orderedGroups) {
            if (!engine.canScheduleNewRequests()) {
                break;
            }
            GroupKey key = entry.getKey();
            List<Candidate> ordered = orderTopologically(mc, entry.getValue(), eye);
            Predicate<WireItemStack> filter = key.requireEmptyShulker()
                    ? ItemPredicates.EMPTY_SHULKER
                    : ItemPredicates.ANY_NON_EMPTY;

            int index = 0;
            while (index < ordered.size() && engine.canScheduleNewRequests()) {
                int budget = engine.remainingActionBudgetThisTick();
                if (budget <= 0) {
                    break;
                }
                boolean hotbarReady = engine.isHotbarReadyFor(key.itemId(), filter, 1);
                boolean needsCreativePick = creative && !hotbarReady;
                if (needsCreativePick && budget < 2 && engine.maxInFlightRequests() >= 2) {
                    break;
                }
                boolean mayReserveReturnSwap = !creative
                        && !hotbarReady
                        && engine.scheduleMode() == ScheduleMode.RETURN_FIRST
                        && budget >= 2;
                int effectiveBudget = (needsCreativePick || mayReserveReturnSwap) ? Math.max(1, budget - 1) : budget;
                int remaining = ordered.size() - index;
                int maxEntries = Math.min(batchLimit, Math.min(remaining, effectiveBudget));

                int count;
                if (creative) {
                    count = maxEntries;
                } else {
                    int available = engine.maxAvailableStackCountForMultiPlace(key.itemId(), filter);
                    if (available <= 0) {
                        // Let schedulePlace record missing-block telemetry if applicable.
                        Candidate single = ordered.get(index);
                        engine.schedulePlace(
                                mc,
                                ClientWireConverter.toWireBlockPos(single.pos()),
                                single.itemId(),
                                single.blockId(),
                                single.targetState(),
                                (byte) 0,
                                single.expectedDelta(),
                                filter
                        );
                        break;
                    }
                    int fitting = 0;
                    int deltaSum = 0;
                    while (fitting < maxEntries) {
                        int d = Math.max(1, ordered.get(index + fitting).expectedDelta());
                        if (deltaSum + d > available) {
                            break;
                        }
                        deltaSum += d;
                        fitting++;
                    }
                    count = Math.max(1, fitting);
                }

                if (count == 1) {
                    Candidate single = ordered.get(index);
                    WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(single.pos());
                    if (!engine.schedulePlace(
                            mc,
                            wirePos,
                            single.itemId(),
                            single.blockId(),
                            single.targetState(),
                            (byte) 0,
                            single.expectedDelta(),
                            filter
                    )) {
                        break;
                    }
                    index++;
                } else {
                    List<PlaceEntry> batchEntries = new ArrayList<>(count);
                    int totalDelta = 0;
                    for (int i = 0; i < count; i++) {
                        Candidate c = ordered.get(index + i);
                        batchEntries.add(new PlaceEntry(ClientWireConverter.toWireBlockPos(c.pos()), c.targetState()));
                        totalDelta += c.expectedDelta();
                    }
                    if (!engine.scheduleMultiPlace(mc, key.itemId(), batchEntries, totalDelta, filter)) {
                        Candidate single = ordered.get(index);
                        if (!engine.schedulePlace(
                                mc,
                                ClientWireConverter.toWireBlockPos(single.pos()),
                                single.itemId(),
                                single.blockId(),
                                single.targetState(),
                                (byte) 0,
                                single.expectedDelta(),
                                filter
                        )) {
                            break;
                        }
                        index++;
                    } else {
                        index += count;
                    }
                }
            }
        }
    }

    private static List<Candidate> orderTopologically(Minecraft mc, List<Candidate> raw, Vec3 eye) {
        if (raw.size() <= 1) {
            return raw;
        }
        Map<BlockPos, Candidate> byPos = new HashMap<>(raw.size() * 2);
        for (Candidate c : raw) {
            byPos.putIfAbsent(c.pos(), c);
        }

        List<Candidate> sorted = new ArrayList<>(byPos.values());
        sorted.sort(Comparator
                .comparingInt((Candidate c) -> c.pos().getY())
                .thenComparingDouble(c -> eye.distanceToSqr(
                        c.pos().getX() + 0.5, c.pos().getY() + 0.5, c.pos().getZ() + 0.5
                )));

        // O(N) BFS topological ordering: seed positions that already touch an existing
        // non-air world neighbor, then expand to adjacent candidates in the same batch.
        List<Candidate> ordered = new ArrayList<>(sorted.size());
        ArrayDeque<BlockPos> queue = new ArrayDeque<>(sorted.size());
        Map<BlockPos, Candidate> pending = new HashMap<>(sorted.size() * 2);
        BlockPos.MutableBlockPos neighborCursor = new BlockPos.MutableBlockPos();
        OptimisticBlockPlacementTracker tracker = OptimisticBlockPlacementTracker.get();

        for (Candidate c : sorted) {
            if (hasWorldNeighbor(mc, c.pos(), tracker, neighborCursor)) {
                ordered.add(c);
                queue.add(c.pos());
            } else {
                pending.put(c.pos(), c);
            }
        }

        while (!queue.isEmpty() && !pending.isEmpty()) {
            BlockPos placedPos = queue.poll();
            int px = placedPos.getX();
            int py = placedPos.getY();
            int pz = placedPos.getZ();
            for (Direction dir : ALL_DIRECTIONS) {
                neighborCursor.set(px + dir.getStepX(), py + dir.getStepY(), pz + dir.getStepZ());
                Candidate next = pending.remove(neighborCursor);
                if (next != null) {
                    ordered.add(next);
                    queue.add(next.pos());
                }
            }
        }

        if (!pending.isEmpty()) {
            for (Candidate c : sorted) {
                if (pending.containsKey(c.pos())) {
                    ordered.add(c);
                }
            }
        }
        return ordered;
    }

    private static boolean hasWorldNeighbor(
            Minecraft mc,
            BlockPos pos,
            OptimisticBlockPlacementTracker tracker,
            BlockPos.MutableBlockPos cursor
    ) {
        if (mc.level == null) {
            return true;
        }
        int px = pos.getX();
        int py = pos.getY();
        int pz = pos.getZ();
        for (Direction dir : ALL_DIRECTIONS) {
            cursor.set(px + dir.getStepX(), py + dir.getStepY(), pz + dir.getStepZ());
            if (!tracker.getConfirmedBlockState(mc.level, cursor).isAir()) {
                return true;
            }
        }
        return false;
    }
}
