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
import org.jetbrains.annotations.Nullable;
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
    private static final int FINGERPRINT_SLOTS = InventorySnapshot.PLAYER_OUTER_SLOTS.length + 1;
    private static final MissingBlockTracker INSTANCE = new MissingBlockTracker();

    private final MissingItemTrackerCore core = new MissingItemTrackerCore();
    private volatile List<Entry> cachedSnapshot = List.of();

    // Live-inventory fingerprint for zero-allocation unchanged-tick fast path (client main thread only).
    private @Nullable LocalPlayer lastLivePlayer;
    private @Nullable List<Entry> lastLiveTrackedRef;
    private final ItemStack[] lastLiveStacks = new ItemStack[FINGERPRINT_SLOTS];
    private final int[] lastLiveCounts = new int[FINGERPRINT_SLOTS];
    private final @Nullable Object[] lastLiveContainers = new Object[FINGERPRINT_SLOTS];
    private final @Nullable Object[] lastLivePotions = new Object[FINGERPRINT_SLOTS];
    private final @Nullable Object[] lastLiveLoots = new Object[FINGERPRINT_SLOTS];
    private final @Nullable Object[] lastLiveBeData = new Object[FINGERPRINT_SLOTS];
    private final NonNullList<ItemStack> shulkerScratch = NonNullList.withSize(
            PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY
    );

    private MissingBlockTracker() {
    }

    public static MissingBlockTracker get() {
        return INSTANCE;
    }

    public boolean isEmpty() {
        return cachedSnapshot.isEmpty();
    }

    public List<Entry> snapshot() {
        return cachedSnapshot;
    }

    public synchronized boolean clear() {
        boolean cleared = core.clear();
        if (cleared) {
            cachedSnapshot = List.of();
            lastLivePlayer = null;
            lastLiveTrackedRef = null;
        }
        return cleared;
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
        synchronized (this) {
            if (!PrinterSettings.get().missingBlockRecordEnabled()) {
                return;
            }
            if (core.isTrackedAtZero(itemId, effectiveKind)) {
                return;
            }
        }
        int currentCount = countMatchingInSnapshot(optimisticSnapshot, itemId, effectiveKind);
        synchronized (this) {
            if (!PrinterSettings.get().missingBlockRecordEnabled()) {
                return;
            }
            boolean hadSameKind = hasSameEntry(cachedSnapshot, itemId, effectiveKind);
            boolean inserted = core.recordMissing(itemId, effectiveKind, currentCount);
            if (inserted || !hadSameKind) {
                cachedSnapshot = core.snapshot();
                lastLivePlayer = null;
            }
        }
    }

    private static boolean hasSameEntry(List<Entry> entries, String itemId, RequirementKind kind) {
        for (int i = 0, n = entries.size(); i < n; i++) {
            Entry e = entries.get(i);
            if (e.itemId().equals(itemId)) {
                return e.kind() == kind;
            }
        }
        return false;
    }

    /**
     * Reconciles tracked missing items directly against an authoritative/optimistic snapshot.
     * Safe to invoke from {@link ClientPrinterStateEngine} callbacks without re-entering the engine.
     */
    public void reconcileFromSnapshot(InventorySnapshot snapshot) {
        if (!PrinterSettings.get().missingBlockRecordEnabled()) {
            if (!cachedSnapshot.isEmpty()) {
                clear();
            }
            return;
        }
        List<Entry> tracked = this.cachedSnapshot;
        if (snapshot == null || tracked.isEmpty()) {
            return;
        }
        Map<String, Integer> counts = countAllInSnapshot(snapshot, tracked);
        synchronized (this) {
            if (!PrinterSettings.get().missingBlockRecordEnabled()) {
                core.clear();
                cachedSnapshot = List.of();
                lastLivePlayer = null;
                return;
            }
            if (core.reconcile(entry -> counts.getOrDefault(entry.itemId(), 0))) {
                cachedSnapshot = core.snapshot();
                lastLivePlayer = null;
            }
        }
    }

    public void onClientTick(Minecraft mc) {
        onInventoryUpdated(mc);
    }

    public void onInventoryUpdated(Minecraft mc) {
        if (!PrinterSettings.get().missingBlockRecordEnabled()) {
            if (!cachedSnapshot.isEmpty()) {
                clear();
            }
            return;
        }
        List<Entry> tracked = this.cachedSnapshot;
        if (mc == null || mc.player == null || tracked.isEmpty()) {
            return;
        }

        // Read ClientPrinterStateEngine before taking MissingBlockTracker's lock to preserve lock ordering.
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        boolean useOptimistic = engine.state() != ClientPrinterStateEngine.SchedulerState.IDLE
                && engine.hasInFlightRequests();
        InventorySnapshot optimistic = useOptimistic ? engine.optimisticSnapshot() : null;

        Map<String, Integer> counts;
        if (useOptimistic && optimistic != null) {
            lastLivePlayer = null;
            counts = countAllInSnapshot(optimistic, tracked);
        } else {
            LocalPlayer player = mc.player;
            if (player == lastLivePlayer && tracked == lastLiveTrackedRef && matchesLiveFingerprint(player)) {
                return;
            }
            counts = countAllInLivePlayer(player, tracked);
            recordLiveFingerprint(player, tracked);
        }

        synchronized (this) {
            if (!PrinterSettings.get().missingBlockRecordEnabled()) {
                core.clear();
                cachedSnapshot = List.of();
                lastLivePlayer = null;
                return;
            }
            if (core.reconcile(entry -> counts.getOrDefault(entry.itemId(), 0))) {
                cachedSnapshot = core.snapshot();
                lastLiveTrackedRef = cachedSnapshot;
            }
        }
    }

    private boolean matchesLiveFingerprint(LocalPlayer player) {
        Inventory inv = player.getInventory();
        int[] outerSlots = InventorySnapshot.PLAYER_OUTER_SLOTS;
        for (int i = 0; i < outerSlots.length; i++) {
            if (!matchesSlotFingerprint(i, inv.getItem(outerSlots[i]))) {
                return false;
            }
        }
        ItemStack carried = player.containerMenu != null ? player.containerMenu.getCarried() : ItemStack.EMPTY;
        return matchesSlotFingerprint(outerSlots.length, carried);
    }

    private boolean matchesSlotFingerprint(int index, ItemStack stack) {
        if (stack != lastLiveStacks[index]) {
            return false;
        }
        if (stack == null || stack.isEmpty()) {
            return lastLiveCounts[index] == 0;
        }
        if (stack.getCount() != lastLiveCounts[index]) {
            return false;
        }
        if (ClientWireConverter.isShulkerBoxItem(stack)) {
            if (stack.get(DataComponents.CONTAINER) != lastLiveContainers[index]
                    || stack.get(DataComponents.CONTAINER_LOOT) != lastLiveLoots[index]
                    || stack.get(DataComponents.BLOCK_ENTITY_DATA) != lastLiveBeData[index]) {
                return false;
            }
        } else if (lastLiveContainers[index] != null) {
            return false;
        }
        return stack.get(DataComponents.POTION_CONTENTS) == lastLivePotions[index];
    }

    private void recordLiveFingerprint(LocalPlayer player, List<Entry> tracked) {
        Inventory inv = player.getInventory();
        int[] outerSlots = InventorySnapshot.PLAYER_OUTER_SLOTS;
        for (int i = 0; i < outerSlots.length; i++) {
            recordSlotFingerprint(i, inv.getItem(outerSlots[i]));
        }
        ItemStack carried = player.containerMenu != null ? player.containerMenu.getCarried() : ItemStack.EMPTY;
        recordSlotFingerprint(outerSlots.length, carried);
        lastLivePlayer = player;
        lastLiveTrackedRef = tracked;
    }

    private void recordSlotFingerprint(int index, ItemStack stack) {
        lastLiveStacks[index] = stack;
        if (stack == null || stack.isEmpty()) {
            lastLiveCounts[index] = 0;
            lastLiveContainers[index] = null;
            lastLivePotions[index] = null;
            lastLiveLoots[index] = null;
            lastLiveBeData[index] = null;
            return;
        }
        lastLiveCounts[index] = stack.getCount();
        if (ClientWireConverter.isShulkerBoxItem(stack)) {
            lastLiveContainers[index] = stack.get(DataComponents.CONTAINER);
            lastLiveLoots[index] = stack.get(DataComponents.CONTAINER_LOOT);
            lastLiveBeData[index] = stack.get(DataComponents.BLOCK_ENTITY_DATA);
        } else {
            lastLiveContainers[index] = null;
            lastLiveLoots[index] = null;
            lastLiveBeData[index] = null;
        }
        lastLivePotions[index] = stack.get(DataComponents.POTION_CONTENTS);
    }

    private static int countMatchingInSnapshot(
            InventorySnapshot snapshot,
            String itemId,
            RequirementKind kind
    ) {
        Predicate<WireItemStack> pred = switch (kind) {
            case ANY -> ItemPredicates.ANY_NON_EMPTY;
            case EMPTY_SHULKER -> ItemPredicates.EMPTY_SHULKER;
            case WATER_POTION -> ItemPredicates.WATER_POTION;
        };
        return snapshot.countMatchingItem(itemId, pred);
    }

    private static Map<String, Integer> countAllInSnapshot(InventorySnapshot snapshot, List<Entry> tracked) {
        Map<String, RequirementKind> kindById = new HashMap<>(tracked.size() * 2);
        for (int i = 0, n = tracked.size(); i < n; i++) {
            Entry e = tracked.get(i);
            kindById.put(e.itemId(), e.kind());
        }
        Map<String, Integer> counts = new HashMap<>(tracked.size() * 2);
        snapshot.forEachNonEmptyEntry((slotId, ref, stack) -> {
            RequirementKind kind = kindById.get(stack.itemId());
            if (kind != null && matchesKind(stack, kind)) {
                counts.merge(stack.itemId(), stack.count(), Integer::sum);
            }
        });
        return counts;
    }

    private Map<String, Integer> countAllInLivePlayer(LocalPlayer player, List<Entry> tracked) {
        Map<String, RequirementKind> kindById = new HashMap<>(tracked.size() * 2);
        for (int i = 0, n = tracked.size(); i < n; i++) {
            Entry e = tracked.get(i);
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

    private void accumulateLiveStack(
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
                WireItemStack wire = ClientWireConverter.toWireItemStack(stack, kind == RequirementKind.EMPTY_SHULKER);
                if (matchesKind(wire, kind)) {
                    counts.merge(itemId, stack.getCount(), Integer::sum);
                }
            }
        }

        if (ClientWireConverter.isShulkerBoxItem(stack)) {
            ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
            if (contents != null && !contents.equals(ItemContainerContents.EMPTY)) {
                contents.copyInto(shulkerScratch);
                for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                    ItemStack innerStack = shulkerScratch.get(i);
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
