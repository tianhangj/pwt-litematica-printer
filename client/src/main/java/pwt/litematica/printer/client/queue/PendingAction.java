package pwt.litematica.printer.client.queue;

import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireHand;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * In-flight client request metadata used by Tail Replay and S2C reconciliation.
 */
public sealed interface PendingAction permits
        PendingAction.PendingPlace,
        PendingAction.PendingMultiPlace,
        PendingAction.PendingSwap,
        PendingAction.PendingSwapAndPlace,
        PendingAction.PendingSwapAndMultiPlace,
        PendingAction.PendingInteract,
        PendingAction.PendingInstantBreak,
        PendingAction.PendingMultiInstantBreak,
        PendingAction.PendingCreativePick,
        PendingAction.PendingMerge,
        PendingAction.PendingAtomicSequence {

    int requestId();

    long sentAtMs();

    boolean touchesOuterSlot(int outerSlot);

    void forEachTouchedOuterSlot(IntConsumer consumer);

    boolean referencesPos(WireBlockPos pos);

    void forEachPos(Consumer<WireBlockPos> consumer);

    void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode);

    record PendingPlace(
            int requestId,
            long sentAtMs,
            byte hotbarSlot,
            WireBlockPos pos,
            int expectedDelta,
            boolean useOffhand,
            String itemId,
            String blockId
    ) implements PendingAction {
        public int targetOuterSlot() {
            return useOffhand ? PrinterConstants.OFFHAND_SLOT : hotbarSlot;
        }

        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return outerSlot == targetOuterSlot();
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(targetOuterSlot());
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return pos.equals(targetPos);
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            consumer.accept(pos);
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            snapshot.applyDecrement(targetOuterSlot(), expectedDelta, creativeMode);
        }
    }

    record PendingMultiPlace(
            int requestId,
            long sentAtMs,
            byte hotbarSlot,
            List<WireBlockPos> positions,
            int totalExpectedDelta
    ) implements PendingAction {
        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return outerSlot == hotbarSlot;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(hotbarSlot);
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return positions.contains(targetPos);
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            for (WireBlockPos pos : positions) {
                consumer.accept(pos);
            }
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            snapshot.applyDecrement(hotbarSlot, totalExpectedDelta, creativeMode);
        }
    }

    record PendingSwap(
            int requestId,
            long sentAtMs,
            SlotRef slotA,
            SlotRef slotB
    ) implements PendingAction {
        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return slotA.outerSlot() == outerSlot || slotB.outerSlot() == outerSlot;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(slotA.outerSlot());
            if (slotB.outerSlot() != slotA.outerSlot()) {
                consumer.accept(slotB.outerSlot());
            }
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return false;
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            snapshot.applySwap(slotA, slotB);
        }
    }

    record PendingSwapAndPlace(
            int requestId,
            long sentAtMs,
            SlotRef sourceSlot,
            byte hotbarSlot,
            WireBlockPos pos,
            int expectedDelta,
            boolean useOffhand,
            String itemId,
            String blockId
    ) implements PendingAction {
        public int targetOuterSlot() {
            return useOffhand ? PrinterConstants.OFFHAND_SLOT : hotbarSlot;
        }

        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return sourceSlot.outerSlot() == outerSlot || outerSlot == targetOuterSlot();
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            int src = sourceSlot.outerSlot();
            int dst = targetOuterSlot();
            consumer.accept(src);
            if (dst != src) {
                consumer.accept(dst);
            }
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return pos.equals(targetPos);
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            consumer.accept(pos);
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            snapshot.applySwap(sourceSlot, SlotRef.playerSlot(targetOuterSlot()));
            snapshot.applyDecrement(targetOuterSlot(), expectedDelta, creativeMode);
        }
    }

    record PendingSwapAndMultiPlace(
            int requestId,
            long sentAtMs,
            SlotRef sourceSlot,
            byte hotbarSlot,
            List<WireBlockPos> positions,
            int totalExpectedDelta
    ) implements PendingAction {
        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return sourceSlot.outerSlot() == outerSlot || outerSlot == hotbarSlot;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            int src = sourceSlot.outerSlot();
            consumer.accept(src);
            if (hotbarSlot != src) {
                consumer.accept(hotbarSlot);
            }
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return positions.contains(targetPos);
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            for (WireBlockPos pos : positions) {
                consumer.accept(pos);
            }
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            snapshot.applySwap(sourceSlot, SlotRef.playerSlot(hotbarSlot));
            snapshot.applyDecrement(hotbarSlot, totalExpectedDelta, creativeMode);
        }
    }

    enum ExpectedInteractEffect {
        NONE,
        CONSUME_ONE,
        DAMAGE_ONE,
        TRANSFORM_TO_BUCKET,
        TRANSFORM_TO_GLASS_BOTTLE
    }

    record PendingInteract(
            int requestId,
            long sentAtMs,
            WireHand hand,
            byte hotbarSlot,
            WireBlockPos pos,
            ExpectedInteractEffect expectedEffect
    ) implements PendingAction {
        private int targetOuterSlot() {
            return hand == WireHand.OFF_HAND ? PrinterConstants.OFFHAND_SLOT : hotbarSlot;
        }

        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return outerSlot == targetOuterSlot();
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(targetOuterSlot());
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return pos.equals(targetPos);
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            consumer.accept(pos);
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            int slot = targetOuterSlot();
            switch (expectedEffect) {
                case NONE -> {
                }
                case CONSUME_ONE -> snapshot.applyDecrement(slot, 1, creativeMode);
                case DAMAGE_ONE -> snapshot.applyDamageOne(slot, creativeMode);
                case TRANSFORM_TO_BUCKET -> {
                    if (!creativeMode) {
                        snapshot.applyTransformItem(slot, "minecraft:bucket");
                    }
                }
                case TRANSFORM_TO_GLASS_BOTTLE -> {
                    if (!creativeMode) {
                        snapshot.applyTransformItem(slot, "minecraft:glass_bottle");
                    }
                }
            }
        }
    }

    record PendingInstantBreak(
            int requestId,
            long sentAtMs,
            byte hotbarSlot,
            WireBlockPos pos,
            boolean expectsToolDamage
    ) implements PendingAction {
        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return outerSlot == hotbarSlot;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(hotbarSlot);
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return pos.equals(targetPos);
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            consumer.accept(pos);
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            if (expectsToolDamage) {
                snapshot.applyDamageOne(hotbarSlot, creativeMode);
            }
        }
    }

    record PendingMultiInstantBreak(
            int requestId,
            long sentAtMs,
            byte hotbarSlot,
            List<WireBlockPos> positions,
            boolean expectsToolDamage
    ) implements PendingAction {
        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return outerSlot == hotbarSlot;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(hotbarSlot);
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return positions.contains(targetPos);
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            for (WireBlockPos pos : positions) {
                consumer.accept(pos);
            }
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            if (expectsToolDamage && !positions.isEmpty()) {
                snapshot.applyDamage(hotbarSlot, positions.size(), creativeMode);
            }
        }
    }

    record PendingCreativePick(
            int requestId,
            long sentAtMs,
            byte hotbarSlot,
            String itemId,
            int count,
            @Nullable String potionId
    ) implements PendingAction {
        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return outerSlot == hotbarSlot;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(hotbarSlot);
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return false;
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            snapshot.applyCreativePick(hotbarSlot, itemId, count, potionId);
        }
    }

    record PendingMerge(
            int requestId,
            long sentAtMs,
            SlotRef slotA,
            SlotRef slotB,
            int maxStackSize
    ) implements PendingAction {
        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            return slotA.outerSlot() == outerSlot || slotB.outerSlot() == outerSlot;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            consumer.accept(slotA.outerSlot());
            if (slotB.outerSlot() != slotA.outerSlot()) {
                consumer.accept(slotB.outerSlot());
            }
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            return false;
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            snapshot.applyMerge(slotA, slotB, maxStackSize);
        }
    }

    record PendingAtomicSequence(
            int requestId,
            long sentAtMs,
            List<PendingAction> steps
    ) implements PendingAction {
        public PendingAtomicSequence {
            steps = List.copyOf(steps);
        }

        @Override
        public boolean touchesOuterSlot(int outerSlot) {
            for (PendingAction step : steps) {
                if (step.touchesOuterSlot(outerSlot)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void forEachTouchedOuterSlot(IntConsumer consumer) {
            for (PendingAction step : steps) {
                step.forEachTouchedOuterSlot(consumer);
            }
        }

        @Override
        public boolean referencesPos(WireBlockPos targetPos) {
            for (PendingAction step : steps) {
                if (step.referencesPos(targetPos)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void forEachPos(Consumer<WireBlockPos> consumer) {
            for (PendingAction step : steps) {
                step.forEachPos(consumer);
            }
        }

        @Override
        public void applyOptimistic(InventorySnapshot snapshot, boolean creativeMode) {
            for (PendingAction step : steps) {
                step.applyOptimistic(snapshot, creativeMode);
            }
        }
    }
}
