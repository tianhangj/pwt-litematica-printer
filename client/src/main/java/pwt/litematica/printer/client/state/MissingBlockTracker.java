package pwt.litematica.printer.client.state;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.phys.Vec3;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore.Entry;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore.RequirementKind;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Client-side manager for the Missing Block Record feature.
 *
 * <p>Records missing or insufficient item types for targets within reach and automatically
 * removes entries as soon as matching items are acquired (picked up, transferred from any
 * container, moved into/within shulker boxes, or crafted).
 *
 * <p>Lock ordering invariant: never acquire {@link ClientPrinterStateEngine}'s monitor while
 * holding {@code this} monitor.
 */
public final class MissingBlockTracker {
    private static final MissingBlockTracker INSTANCE = new MissingBlockTracker();

    private final MissingItemTrackerCore core = new MissingItemTrackerCore();

    private MissingBlockTracker() {
    }

    public static MissingBlockTracker get() {
        return INSTANCE;
    }

    public synchronized boolean isEmpty() {
        return core.isEmpty();
    }

    public synchronized List<Entry> snapshot() {
        return core.snapshot();
    }

    public synchronized boolean clear() {
        return core.clear();
    }

    public boolean isWithinReach(LocalPlayer player, WireBlockPos pos) {
        if (player == null || pos == null) {
            return false;
        }
        return isWithinReach(player, pos.x(), pos.y(), pos.z());
    }

    public boolean isWithinReach(LocalPlayer player, BlockPos pos) {
        if (player == null || pos == null) {
            return false;
        }
        return isWithinReach(player, pos.getX(), pos.getY(), pos.getZ());
    }

    private static boolean isWithinReach(LocalPlayer player, int blockX, int blockY, int blockZ) {
        Vec3 eye = player.getEyePosition();
        return MissingItemTrackerCore.isBlockWithinReach(
                eye.x, eye.y, eye.z,
                blockX, blockY, blockZ,
                PrinterSettings.get().reachDistance()
        );
    }

    public static RequirementKind kindFromPredicate(Predicate<WireItemStack> filter) {
        if (filter == ItemPredicates.EMPTY_SHULKER) {
            return RequirementKind.EMPTY_SHULKER;
        }
        if (filter == ItemPredicates.WATER_POTION) {
            return RequirementKind.WATER_POTION;
        }
        return RequirementKind.ANY;
    }

    public void recordMissingFromOptimistic(String itemId, RequirementKind kind, InventorySnapshot optimisticSnapshot) {
        if (!PrinterSettings.get().missingBlockRecordEnabled() || optimisticSnapshot == null) {
            return;
        }
        RequirementKind effectiveKind = kind == null ? RequirementKind.ANY : kind;
        int currentCount = countMatchingInSnapshot(optimisticSnapshot, itemId, effectiveKind);
        synchronized (this) {
            if (!PrinterSettings.get().missingBlockRecordEnabled()) {
                return;
            }
            core.recordMissing(itemId, effectiveKind, currentCount);
        }
    }

    /**
     * Reconciles tracked missing items directly against an authoritative/optimistic snapshot.
     * Safe to invoke from {@link ClientPrinterStateEngine} callbacks without re-entering the engine.
     */
    public void reconcileFromSnapshot(InventorySnapshot snapshot) {
        if (!PrinterSettings.get().missingBlockRecordEnabled()) {
            clear();
            return;
        }
        if (snapshot == null) {
            return;
        }
        List<Entry> tracked = snapshot();
        if (tracked.isEmpty()) {
            return;
        }
        Map<String, Integer> counts = countAllInSnapshot(snapshot, tracked);
        synchronized (this) {
            if (!PrinterSettings.get().missingBlockRecordEnabled()) {
                core.clear();
                return;
            }
            core.reconcile(entry -> counts.getOrDefault(entry.itemId(), 0));
        }
    }

    public void onClientTick(Minecraft mc) {
        onInventoryUpdated(mc);
    }

    public void onInventoryUpdated(Minecraft mc) {
        if (!PrinterSettings.get().missingBlockRecordEnabled()) {
            clear();
            return;
        }
        if (mc == null || mc.player == null) {
            return;
        }
        List<Entry> tracked = snapshot();
        if (tracked.isEmpty()) {
            return;
        }

        // Read ClientPrinterStateEngine before taking MissingBlockTracker's lock to preserve lock ordering.
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        boolean useOptimistic = engine.state() != ClientPrinterStateEngine.SchedulerState.IDLE
                && engine.hasInFlightRequests();
        InventorySnapshot optimistic = useOptimistic ? engine.optimisticSnapshot() : null;

        Map<String, Integer> counts = (useOptimistic && optimistic != null)
                ? countAllInSnapshot(optimistic, tracked)
                : countAllInLivePlayer(mc.player, tracked);

        synchronized (this) {
            if (!PrinterSettings.get().missingBlockRecordEnabled()) {
                core.clear();
                return;
            }
            core.reconcile(entry -> counts.getOrDefault(entry.itemId(), 0));
        }
    }

    private static int countMatchingInSnapshot(
            InventorySnapshot snapshot,
            String itemId,
            RequirementKind kind
    ) {
        if (itemId == null || itemId.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (InventorySnapshot.SlotEntry entry : snapshot.allEntries()) {
            WireItemStack stack = entry.stack();
            if (!stack.empty() && itemId.equals(stack.itemId()) && matchesKind(stack, kind)) {
                total += stack.count();
            }
        }
        return total;
    }

    private static Map<String, Integer> countAllInSnapshot(InventorySnapshot snapshot, List<Entry> tracked) {
        Map<String, RequirementKind> kindById = new HashMap<>(tracked.size() * 2);
        for (Entry e : tracked) {
            kindById.put(e.itemId(), e.kind());
        }
        Map<String, Integer> counts = new HashMap<>(tracked.size() * 2);
        for (InventorySnapshot.SlotEntry slotEntry : snapshot.allEntries()) {
            WireItemStack stack = slotEntry.stack();
            if (stack.empty()) {
                continue;
            }
            RequirementKind kind = kindById.get(stack.itemId());
            if (kind != null && matchesKind(stack, kind)) {
                counts.merge(stack.itemId(), stack.count(), Integer::sum);
            }
        }
        return counts;
    }

    private static Map<String, Integer> countAllInLivePlayer(LocalPlayer player, List<Entry> tracked) {
        Map<String, RequirementKind> kindById = new HashMap<>(tracked.size() * 2);
        for (Entry e : tracked) {
            kindById.put(e.itemId(), e.kind());
        }
        Map<String, Integer> counts = new HashMap<>(tracked.size() * 2);
        Inventory inv = player.getInventory();
        for (int outer : InventorySnapshot.PLAYER_OUTER_SLOTS) {
            accumulateLiveStack(inv.getItem(outer), kindById, counts);
        }
        if (player.containerMenu != null) {
            accumulateLiveStack(player.containerMenu.getCarried(), kindById, counts);
        }
        return counts;
    }

    private static void accumulateLiveStack(
            ItemStack stack,
            Map<String, RequirementKind> kindById,
            Map<String, Integer> counts
    ) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        String itemId = ClientWireConverter.getItemId(stack.getItem());
        RequirementKind kind = kindById.get(itemId);
        if (kind != null) {
            if (kind == RequirementKind.ANY) {
                counts.merge(itemId, stack.getCount(), Integer::sum);
            } else {
                WireItemStack wire = ClientWireConverter.toWireItemStack(stack, false);
                if (matchesKind(wire, kind)) {
                    counts.merge(itemId, stack.getCount(), Integer::sum);
                }
            }
        }

        if (ClientWireConverter.isShulkerBoxItem(stack)) {
            ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
            if (contents != null) {
                NonNullList<ItemStack> inner = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
                contents.copyInto(inner);
                for (ItemStack innerStack : inner) {
                    if (innerStack.isEmpty()) {
                        continue;
                    }
                    String innerId = ClientWireConverter.getItemId(innerStack.getItem());
                    RequirementKind innerKind = kindById.get(innerId);
                    if (innerKind != null) {
                        if (innerKind == RequirementKind.ANY) {
                            counts.merge(innerId, innerStack.getCount(), Integer::sum);
                        } else {
                            WireItemStack wire = ClientWireConverter.toWireItemStack(innerStack, false);
                            if (matchesKind(wire, innerKind)) {
                                counts.merge(innerId, innerStack.getCount(), Integer::sum);
                            }
                        }
                    }
                }
            }
        }
    }

    private static boolean matchesKind(WireItemStack stack, RequirementKind kind) {
        return switch (kind) {
            case ANY -> !stack.empty();
            case EMPTY_SHULKER -> stack.isContainerEmpty();
            case WATER_POTION -> ItemPredicates.WATER_POTION.test(stack);
        };
    }
}
