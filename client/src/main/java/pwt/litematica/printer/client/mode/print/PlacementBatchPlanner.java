package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Groups candidate placements by material, topologically orders dependencies
 * (lower Y and already-supported positions before neighbors that depend on them),
 * and dispatches {@code VerifiedMultiPlace} / {@code SwapAndMultiPlace} batches.
 */
public final class PlacementBatchPlanner {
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
                boolean needsCreativePick = creative && !engine.isHotbarReadyFor(key.itemId(), filter, 1);
                if (needsCreativePick && budget < 2 && engine.maxInFlightRequests() >= 2) {
                    break;
                }
                int effectiveBudget = needsCreativePick ? Math.max(1, budget - 1) : budget;
                int remaining = ordered.size() - index;
                int count = Math.min(batchLimit, Math.min(remaining, effectiveBudget));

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
                        // Fall back to single placement in case optimistic slot only has enough for a smaller prefix.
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

        // Emit positions that already have at least one solid/existing neighbor before
        // positions that only touch other candidates in the same batch.
        List<Candidate> ordered = new ArrayList<>(sorted.size());
        Set<BlockPos> placed = new HashSet<>(sorted.size() * 2);
        List<Candidate> deferred = new ArrayList<>();

        for (Candidate c : sorted) {
            if (hasWorldOrPlacedNeighbor(mc, c.pos(), placed)) {
                ordered.add(c);
                placed.add(c.pos());
            } else {
                deferred.add(c);
            }
        }

        // Second pass over deferred entries after earlier batch items have been scheduled.
        boolean progressed = true;
        while (!deferred.isEmpty() && progressed) {
            progressed = false;
            List<Candidate> stillDeferred = new ArrayList<>();
            for (Candidate c : deferred) {
                if (hasWorldOrPlacedNeighbor(mc, c.pos(), placed)) {
                    ordered.add(c);
                    placed.add(c.pos());
                    progressed = true;
                } else {
                    stillDeferred.add(c);
                }
            }
            deferred = stillDeferred;
        }
        ordered.addAll(deferred);
        return ordered;
    }

    private static boolean hasWorldOrPlacedNeighbor(Minecraft mc, BlockPos pos, Set<BlockPos> batchPlaced) {
        if (mc.level == null) {
            return true;
        }
        for (Direction dir : Direction.values()) {
            BlockPos neighbor = pos.relative(dir);
            if (batchPlaced.contains(neighbor) || !mc.level.getBlockState(neighbor).isAir()) {
                return true;
            }
        }
        return false;
    }
}
