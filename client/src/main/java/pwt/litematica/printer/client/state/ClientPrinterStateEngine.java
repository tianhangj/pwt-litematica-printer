package pwt.litematica.printer.client.state;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.queue.InFlightRequestRing;
import pwt.litematica.printer.client.queue.PendingAction;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.scheduler.ItemSlotCache;
import pwt.litematica.printer.client.scheduler.ScheduleMode;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.IdleMergePlanner;
import pwt.litematica.printer.common.protocol.AtomicActionOp;
import pwt.litematica.printer.common.protocol.AtomicActionResult;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceC2S;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.CreativePickItemC2S;
import pwt.litematica.printer.common.protocol.CreativePickItemS2C;
import pwt.litematica.printer.common.protocol.CreativePickItemStatus;
import pwt.litematica.printer.common.protocol.InteractStatus;
import pwt.litematica.printer.common.protocol.MergeItemC2S;
import pwt.litematica.printer.common.protocol.MergeItemS2C;
import pwt.litematica.printer.common.protocol.MergeStatus;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.RequestInventorySyncC2S;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapAndPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapItemC2S;
import pwt.litematica.printer.common.protocol.SwapItemS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedInteractC2S;
import pwt.litematica.printer.common.protocol.VerifiedInteractS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.mcnet.PrinterPayloads;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Central Phase 3 client state machine implementing:
 * - Confirmed Baseline + Tail Replay dual snapshots
 * - Dynamic-capacity {@link InFlightRequestRing}
 * - Single hotbar slot scheduling ({@link ScheduleMode#SWAP} and {@link ScheduleMode#RETURN_FIRST})
 * - O(1) {@code itemId -> slotId} cache with component predicate filtering
 * - Dual-branch external inventory change handling (Fast Path vs Drain-and-Resync Barrier)
 * - Safe disable-time full inventory refresh via {@link RequestInventorySyncC2S}
 */
public final class ClientPrinterStateEngine {
    public enum EnsureResult {
        READY_IN_HOTBAR,
        SWAPPED_ENQUEUED,
        UNAVAILABLE
    }

    public record AtomicSequenceStep(AtomicActionOp op, PendingAction pendingAction) {
    }

    public enum FloatingCandleDispatchResult {
        COMPLETED_ATOMIC,
        STEP_DISPATCHED,
        NOT_DISPATCHED
    }

    public enum SchedulerState {
        IDLE,
        ACTIVE,
        DRAINING_FOR_RESYNC,
        DRAINING_FOR_DISABLE,
        WAITING_EXTERNAL_END
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(PrinterConstants.MOD_ID + "/engine");
    private static final long HEAD_TIMEOUT_MS = 5000L;
    private static final long MERGE_FAILURE_COOLDOWN_MS = 2000L;
    private static final int MAX_DISABLE_RETURN_SWAPS = 36;
    private static final int MAX_DISABLE_RATE_LIMIT_RETRIES = 5;
    private static final ClientPrinterStateEngine INSTANCE = new ClientPrinterStateEngine();

    private final AtomicInteger requestIdSeq = new AtomicInteger(1);
    private final InFlightRequestRing ring = new InFlightRequestRing();
    private final InventorySnapshot confirmedSnapshot = new InventorySnapshot();
    private InventorySnapshot optimisticSnapshot = new InventorySnapshot();
    private final ItemSlotCache itemSlotCache = new ItemSlotCache();
    private final Long2LongOpenHashMap packedPosCooldownStartTick = new Long2LongOpenHashMap(64);
    private @Nullable Map<WireBlockPos, Long> overflowPosCooldownStartTick;
    private final Map<String, Long> mergePairCooldownUntilMs = new ConcurrentHashMap<>();
    private long clientTickCounter;
    private long optimisticGeneration;
    private long lastIdleMergeEmptyGen = -1L;
    private byte lastIdleMergeEmptyHotbar = -1;
    private long nextMergeCooldownExpiryMs = Long.MAX_VALUE;
    private final ItemStack[] lastIdleMergeStacks = new ItemStack[PrinterConstants.PLAYER_MAIN_INV_SIZE];
    private final int[] lastIdleMergeCounts = new int[PrinterConstants.PLAYER_MAIN_INV_SIZE];
    private final int[] lastIdleMergeDamages = new int[PrinterConstants.PLAYER_MAIN_INV_SIZE];
    private final @Nullable Object[] lastIdleMergeContainers = new Object[PrinterConstants.PLAYER_MAIN_INV_SIZE];

    private volatile SchedulerState state = SchedulerState.IDLE;
    private volatile byte printerHotbarSlot = 0;
    private volatile byte toolHotbarSlot = 0;
    private volatile ScheduleMode scheduleMode = ScheduleMode.SWAP;
    private volatile boolean refreshInventoryOnDisable = true;
    private volatile boolean returnHeldItemOnDisable = false;

    private @Nullable Runnable deferredExternalAction;
    private boolean resyncAfterExternalEnd;
    private boolean fullRebuildAfterResync;
    private boolean suppressUseItemOpen;
    private boolean pendingReturnOnDisable;
    private int disableReturnSwapsRemaining;
    private int disableReturnRetryDelayTicks;
    private int disableReturnRateLimitRetries;
    private int actionsDispatchedThisTick;
    private int dynamicTickBudgetCap = Integer.MAX_VALUE;
    private boolean hitRateLimitThisTick;
    private volatile int blockedHotbarShulkerSlot = -1;
    private volatile int creativePickedShulkerSlot = -1;

    private ClientPrinterStateEngine() {
        packedPosCooldownStartTick.defaultReturnValue(Long.MIN_VALUE);
    }

    private static boolean canPackPos(int x, int y, int z) {
        return x >= -33_554_432 && x <= 33_554_431
                && z >= -33_554_432 && z <= 33_554_431
                && y >= -2048 && y <= 2047;
    }

    private void clearPosCooldowns() {
        packedPosCooldownStartTick.clear();
        if (overflowPosCooldownStartTick != null) {
            overflowPosCooldownStartTick.clear();
        }
    }

    private void clearMergeCooldowns() {
        mergePairCooldownUntilMs.clear();
        nextMergeCooldownExpiryMs = Long.MAX_VALUE;
        lastIdleMergeEmptyGen = -1L;
    }

    public static ClientPrinterStateEngine get() {
        return INSTANCE;
    }

    public synchronized SchedulerState state() {
        return state;
    }

    public synchronized boolean isActive() {
        return state == SchedulerState.ACTIVE;
    }

    public synchronized boolean canScheduleNewRequests() {
        return state == SchedulerState.ACTIVE
                && blockedHotbarShulkerSlot < 0
                && PrinterServerGuard.get().isReady()
                && ring.canEnqueue()
                && canAffordActionCost(1);
    }

    public synchronized int blockedHotbarShulkerSlot() {
        return blockedHotbarShulkerSlot;
    }

    public synchronized void clearBlockedHotbarShulkerSlot() {
        blockedHotbarShulkerSlot = -1;
    }

    public synchronized void onShulkerSlotCleared(Minecraft mc) {
        blockedHotbarShulkerSlot = -1;
        if (state == SchedulerState.ACTIVE
                && ring.isEmpty()
                && mc != null
                && mc.player != null
                && mc.player.containerMenu == mc.player.inventoryMenu) {
            reconcileSnapshotsFromPlayer(mc.player);
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
        }
    }

    public synchronized boolean isCreativePickedEmptyShulkerSlot(int outerSlot, ItemStack liveStack) {
        if (creativePickedShulkerSlot != outerSlot || !ClientWireConverter.isShulkerBoxItem(liveStack)) {
            return false;
        }
        WireItemStack wire = ClientWireConverter.toWireItemStack(liveStack, true);
        if (!wire.isContainerEmpty()) {
            creativePickedShulkerSlot = -1;
            return false;
        }
        return true;
    }

    public synchronized int remainingActionBudgetThisTick() {
        return Math.max(0, effectiveMaxActionsPerTick() - actionsDispatchedThisTick);
    }

    private int maxActionsPerTick() {
        var hello = PrinterServerGuard.get().serverHello();
        return hello != null && hello.maxActionsPerTick() > 0
                ? hello.maxActionsPerTick()
                : PrinterConstants.DEFAULT_MAX_ACTIONS_PER_TICK;
    }

    private int effectiveMaxActionsPerTick() {
        int serverLimit = maxActionsPerTick();
        return Math.max(1, Math.min(serverLimit, dynamicTickBudgetCap));
    }

    private void onRateLimitedFeedback() {
        hitRateLimitThisTick = true;
        int serverLimit = maxActionsPerTick();
        int current = Math.min(serverLimit, dynamicTickBudgetCap);
        int floor = Math.min(serverLimit, Math.max(16, serverLimit / 4));
        dynamicTickBudgetCap = Math.max(floor, current / 2);
    }

    private boolean canAffordActionCost(int cost) {
        return actionsDispatchedThisTick + Math.max(1, cost) <= effectiveMaxActionsPerTick();
    }

    public synchronized boolean hasInFlightRequests() {
        return !ring.isEmpty();
    }

    public synchronized int inFlightCount() {
        return ring.size();
    }

    public synchronized int maxInFlightRequests() {
        return ring.targetCapacity();
    }

    public synchronized int remainingRingCapacity() {
        return ring.remainingCapacity();
    }

    public synchronized boolean canEnqueueCount(int count) {
        return state == SchedulerState.ACTIVE && PrinterServerGuard.get().isReady() && ring.canEnqueue(count);
    }

    public synchronized void setMaxInFlightRequests(int capacity) {
        ring.setCapacity(capacity);
    }

    public byte printerHotbarSlot() {
        return printerHotbarSlot;
    }

    public synchronized void setPrinterHotbarSlot(int slot) {
        if (slot < 0 || slot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("hotbarSlot out of range (0..8): " + slot);
        }
        if (this.printerHotbarSlot != (byte) slot) {
            this.printerHotbarSlot = (byte) slot;
            this.blockedHotbarShulkerSlot = -1;
            this.creativePickedShulkerSlot = -1;
        }
    }

    public byte toolHotbarSlot() {
        return toolHotbarSlot;
    }

    public synchronized void setToolHotbarSlot(int slot) {
        if (slot < 0 || slot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            throw new IllegalArgumentException("toolHotbarSlot out of range (0..8): " + slot);
        }
        if (this.toolHotbarSlot != (byte) slot) {
            this.toolHotbarSlot = (byte) slot;
            this.blockedHotbarShulkerSlot = -1;
            this.creativePickedShulkerSlot = -1;
        }
    }

    public ScheduleMode scheduleMode() {
        return scheduleMode;
    }

    public void setScheduleMode(ScheduleMode mode) {
        this.scheduleMode = mode == null ? ScheduleMode.SWAP : mode;
    }

    public synchronized boolean isCacheEnabled() {
        return itemSlotCache.isEnabled();
    }

    public synchronized void setCacheEnabled(boolean enabled) {
        itemSlotCache.setEnabled(enabled);
        if (enabled && state != SchedulerState.IDLE) {
            itemSlotCache.rebuild(optimisticSnapshot);
        }
    }

    public boolean refreshInventoryOnDisable() {
        return refreshInventoryOnDisable;
    }

    public void setRefreshInventoryOnDisable(boolean refresh) {
        this.refreshInventoryOnDisable = refresh;
    }

    public boolean returnHeldItemOnDisable() {
        return returnHeldItemOnDisable;
    }

    public void setReturnHeldItemOnDisable(boolean returnHeldItem) {
        this.returnHeldItemOnDisable = returnHeldItem;
    }

    public boolean isSuppressingUseItemOpen() {
        return suppressUseItemOpen;
    }

    public void setSuppressUseItemOpen(boolean suppress) {
        this.suppressUseItemOpen = suppress;
    }

    public synchronized InventorySnapshot optimisticSnapshot() {
        return optimisticSnapshot;
    }

    public synchronized boolean hasItemAvailable(String itemId) {
        return itemSlotCache.hasMatchingItem(itemId, optimisticSnapshot, ItemPredicates.ANY_NON_EMPTY);
    }

    public synchronized boolean hasMatchingItemAvailable(String itemId, Predicate<WireItemStack> filter) {
        return itemSlotCache.hasMatchingItem(itemId, optimisticSnapshot, filter);
    }

    public synchronized int countItemAvailable(String itemId) {
        return itemSlotCache.countMatchingItem(itemId, optimisticSnapshot, ItemPredicates.ANY_NON_EMPTY);
    }

    public synchronized int remainingInFlightCapacity() {
        return ring.remainingCapacity();
    }

    public synchronized int targetInFlightCapacity() {
        return ring.targetCapacity();
    }

    public synchronized @Nullable String hotbarItemId() {
        WireItemStack stack = optimisticSnapshot.getPlayerStack(printerHotbarSlot);
        return (stack == null || stack.empty()) ? null : stack.itemId();
    }

    public synchronized boolean isPosOnCooldown(WireBlockPos pos) {
        return pos != null && isPosOnCooldown(pos.x(), pos.y(), pos.z());
    }

    public synchronized boolean isPosOnCooldown(int x, int y, int z) {
        int cooldownTicks = PrinterSettings.get().placeCooldownTicks();
        if (cooldownTicks <= 0) {
            return false;
        }
        if (canPackPos(x, y, z)) {
            if (packedPosCooldownStartTick.isEmpty()) {
                return false;
            }
            long key = BlockPos.asLong(x, y, z);
            long startTick = packedPosCooldownStartTick.get(key);
            if (startTick == Long.MIN_VALUE) {
                return false;
            }
            if ((clientTickCounter - startTick) >= cooldownTicks) {
                packedPosCooldownStartTick.remove(key);
                return false;
            }
            return true;
        }
        if (overflowPosCooldownStartTick == null || overflowPosCooldownStartTick.isEmpty()) {
            return false;
        }
        WireBlockPos pos = new WireBlockPos(x, y, z);
        Long startTick = overflowPosCooldownStartTick.get(pos);
        if (startTick == null) {
            return false;
        }
        if ((clientTickCounter - startTick) >= cooldownTicks) {
            overflowPosCooldownStartTick.remove(pos);
            return false;
        }
        return true;
    }

    public synchronized boolean isPosPendingOrCooldown(WireBlockPos pos) {
        return pos != null && isPosPendingOrCooldown(pos.x(), pos.y(), pos.z());
    }

    public synchronized boolean isPosPendingOrCooldown(int x, int y, int z) {
        return isPosOnCooldown(x, y, z) || ring.containsPos(x, y, z);
    }

    public synchronized boolean enable(Minecraft mc) {
        if (!PrinterServerGuard.get().ensureReadyOrNotify(mc) || mc.player == null) {
            return false;
        }
        clearDisableReturnState();
        blockedHotbarShulkerSlot = -1;
        creativePickedShulkerSlot = -1;
        itemSlotCache.clear();
        clearPosCooldowns();
        clearMergeCooldowns();
        actionsDispatchedThisTick = 0;
        dynamicTickBudgetCap = Integer.MAX_VALUE;
        hitRateLimitThisTick = false;
        if (state == SchedulerState.DRAINING_FOR_DISABLE && !ring.isEmpty()) {
            deferredExternalAction = null;
            resyncAfterExternalEnd = true;
            fullRebuildAfterResync = true;
            state = SchedulerState.DRAINING_FOR_RESYNC;
            return true;
        }
        ring.clear();
        deferredExternalAction = null;
        resyncAfterExternalEnd = false;
        fullRebuildAfterResync = false;
        rebuildSnapshotsFromPlayer(mc.player);
        if (mc.player.containerMenu != mc.player.inventoryMenu || mc.player.isUsingItem()) {
            state = SchedulerState.WAITING_EXTERNAL_END;
            resyncAfterExternalEnd = true;
            fullRebuildAfterResync = true;
        } else {
            state = SchedulerState.ACTIVE;
        }
        return true;
    }

    public synchronized void disable(Minecraft mc) {
        deferredExternalAction = null;
        if (state == SchedulerState.IDLE) {
            return;
        }
        pendingReturnOnDisable = returnHeldItemOnDisable;
        disableReturnSwapsRemaining = MAX_DISABLE_RETURN_SWAPS;
        disableReturnRetryDelayTicks = 0;
        disableReturnRateLimitRetries = 0;
        state = SchedulerState.DRAINING_FOR_DISABLE;
        advanceDisable(mc);
    }

    public synchronized void reset() {
        ring.clear();
        OptimisticBlockPlacementTracker.get().clearWithoutRollback();
        confirmedSnapshot.clear();
        optimisticSnapshot = new InventorySnapshot();
        optimisticGeneration++;
        itemSlotCache.clear();
        clearPosCooldowns();
        clearMergeCooldowns();
        deferredExternalAction = null;
        resyncAfterExternalEnd = false;
        fullRebuildAfterResync = false;
        suppressUseItemOpen = false;
        actionsDispatchedThisTick = 0;
        dynamicTickBudgetCap = Integer.MAX_VALUE;
        hitRateLimitThisTick = false;
        clearDisableReturnState();
        blockedHotbarShulkerSlot = -1;
        creativePickedShulkerSlot = -1;
        state = SchedulerState.IDLE;
    }

    public synchronized void onRespawnKeepActive(Minecraft mc) {
        if (state == SchedulerState.IDLE) {
            return;
        }
        ring.clear();
        OptimisticBlockPlacementTracker.get().clearWithoutRollback();
        itemSlotCache.clear();
        clearPosCooldowns();
        clearMergeCooldowns();
        deferredExternalAction = null;
        resyncAfterExternalEnd = false;
        fullRebuildAfterResync = false;
        suppressUseItemOpen = false;
        actionsDispatchedThisTick = 0;
        dynamicTickBudgetCap = Integer.MAX_VALUE;
        hitRateLimitThisTick = false;
        clearDisableReturnState();
        blockedHotbarShulkerSlot = -1;
        creativePickedShulkerSlot = -1;
        if (mc.player == null) {
            confirmedSnapshot.clear();
            optimisticSnapshot = new InventorySnapshot();
            state = SchedulerState.IDLE;
            return;
        }
        rebuildSnapshotsFromPlayer(mc.player);
        state = (mc.player.containerMenu == mc.player.inventoryMenu && !mc.player.isUsingItem())
                ? SchedulerState.ACTIVE
                : SchedulerState.WAITING_EXTERNAL_END;
    }

    public synchronized boolean isHotbarReadyFor(
            String itemId,
            Predicate<WireItemStack> itemFilter,
            int minCount
    ) {
        return matchesSlotStack(optimisticSnapshot.getPlayerStack(printerHotbarSlot), itemId, itemFilter, minCount);
    }

    public synchronized boolean schedulePlace(
            Minecraft mc,
            WireBlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            byte flags,
            int expectedDelta,
            Predicate<WireItemStack> itemFilter
    ) {
        return schedulePlace(mc, pos, itemId, blockId, targetState, flags, expectedDelta, itemFilter, true);
    }

    public synchronized boolean schedulePlace(
            Minecraft mc,
            WireBlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            byte flags,
            int expectedDelta,
            Predicate<WireItemStack> itemFilter,
            boolean allowOptimisticPrediction
    ) {
        if (mc.player == null || !canScheduleNewRequests() || isPosOnCooldown(pos)) {
            return false;
        }
        if (!PrinterServerGuard.get().compatFilter().isBlockSupportedById(blockId)
                || !PrinterServerGuard.get().compatFilter().isItemSupportedById(itemId)) {
            return false;
        }
        byte hotbar = printerHotbarSlot;
        boolean creative = mc.player.hasInfiniteMaterials();
        int minCount = creative ? 1 : Math.max(1, expectedDelta);
        long now = System.currentTimeMillis();
        Predicate<SlotRef> slotFilter = placementSlotFilter(itemId);

        if (creative) {
            if ((slotFilter == null || slotFilter.test(SlotRef.playerSlot(hotbar)))
                    && matchesSlotStack(optimisticSnapshot.getPlayerStack(hotbar), itemId, itemFilter, 1)) {
                return enqueueDirectPlace(
                        mc, hotbar, pos, itemId, blockId, targetState, flags, expectedDelta, false, true, now, allowOptimisticPrediction
                );
            }
            if (canCreativePickForFilter(itemId, itemFilter)) {
                ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
                if (prep != ReturnPrepResult.NO_ACTION) {
                    return false;
                }
                String potionId = resolveCreativePotionId(itemFilter);
                if (ring.canEnqueue(2) && canAffordActionCost(2)) {
                    enqueueCreativePick(mc, hotbar, itemId, potionId, now);
                    return enqueueDirectPlace(
                            mc, hotbar, pos, itemId, blockId, targetState, flags, expectedDelta, false, true, now, allowOptimisticPrediction
                    );
                }
                if (ring.targetCapacity() < 2 && ring.canEnqueue(1) && canAffordActionCost(1)) {
                    enqueueCreativePick(mc, hotbar, itemId, potionId, now);
                }
                return false;
            }
        }

        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(
                itemId, optimisticSnapshot, itemFilter, slotFilter, hotbar, minCount
        );
        if (slotOpt.isEmpty()) {
            if (!creative && MissingBlockTracker.get().isWithinReach(mc.player, pos)
                    && (slotFilter == null || itemSlotCache.findBestSlot(itemId, optimisticSnapshot, itemFilter, hotbar, minCount).isEmpty())) {
                MissingBlockTracker.get().recordMissingFromOptimistic(
                        itemId, MissingBlockTracker.kindFromPredicate(itemFilter), optimisticSnapshot
                );
            }
            return false;
        }
        SlotRef source = slotOpt.get();

        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == hotbar) {
            return enqueueDirectPlace(
                    mc, hotbar, pos, itemId, blockId, targetState, flags, expectedDelta, false, creative, now, allowOptimisticPrediction
            );
        }

        if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
            return false;
        }
        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, hotbar, source, creative, now);
        if (prep != ReturnPrepResult.NO_ACTION) {
            return false;
        }
        if (checkAndBlockHotbarShulkerBeforeSwap(hotbar, source)) {
            return false;
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingSwapAndPlace(
                reqId, now, source, hotbar, pos, expectedDelta, false, itemId, blockId
        );
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.SwapAndPlaceC2SPayload(
                new SwapAndPlaceC2S(reqId, source, hotbar, pos, itemId, targetState, flags)
        ));
        if (allowOptimisticPrediction) {
            OptimisticBlockPlacementTracker.get().predictSingle(mc, reqId, itemId, pos, targetState, now);
        }
        return true;
    }

    public synchronized boolean scheduleOffhandPlace(
            Minecraft mc,
            WireBlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            int expectedDelta,
            Predicate<WireItemStack> itemFilter
    ) {
        return scheduleOffhandPlace(mc, pos, itemId, blockId, targetState, expectedDelta, itemFilter, true);
    }

    public synchronized boolean scheduleOffhandPlace(
            Minecraft mc,
            WireBlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            int expectedDelta,
            Predicate<WireItemStack> itemFilter,
            boolean allowOptimisticPrediction
    ) {
        if (mc.player == null || !canScheduleNewRequests() || isPosOnCooldown(pos)) {
            return false;
        }
        if (!PrinterServerGuard.get().compatFilter().isBlockSupportedById(blockId)
                || !PrinterServerGuard.get().compatFilter().isItemSupportedById(itemId)) {
            return false;
        }
        byte hotbar = printerHotbarSlot;
        int offhand = PrinterConstants.OFFHAND_SLOT;
        boolean creative = mc.player.hasInfiniteMaterials();
        int minCount = creative ? 1 : Math.max(1, expectedDelta);
        Predicate<SlotRef> slotFilter = placementSlotFilter(itemId);
        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(
                itemId, optimisticSnapshot, itemFilter, slotFilter, offhand, minCount
        );
        if (slotOpt.isEmpty()) {
            if (!creative && MissingBlockTracker.get().isWithinReach(mc.player, pos)
                    && (slotFilter == null || itemSlotCache.findBestSlot(itemId, optimisticSnapshot, itemFilter, offhand, minCount).isEmpty())) {
                MissingBlockTracker.get().recordMissingFromOptimistic(
                        itemId, MissingBlockTracker.kindFromPredicate(itemFilter), optimisticSnapshot
                );
            }
            return false;
        }
        SlotRef source = slotOpt.get();
        long now = System.currentTimeMillis();
        byte flags = PrinterConstants.PLACE_FLAG_USE_OFFHAND;

        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == offhand) {
            if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
                return false;
            }
            int reqId = nextRequestId();
            PendingAction action = new PendingAction.PendingPlace(
                    reqId, now, hotbar, pos, expectedDelta, true, itemId, blockId
            );
            actionsDispatchedThisTick++;
            enqueueAndReplay(mc, action, creative);
            ClientPlayNetworking.send(new PrinterPayloads.VerifiedPlaceC2SPayload(
                    new VerifiedPlaceC2S(reqId, hotbar, pos, itemId, blockId, targetState, flags)
            ));
            if (allowOptimisticPrediction) {
                OptimisticBlockPlacementTracker.get().predictSingle(mc, reqId, itemId, pos, targetState, now);
            }
            return true;
        }

        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, offhand, source, creative, now);
        if (prep != ReturnPrepResult.NO_ACTION) {
            return false;
        }
        if (optimisticSnapshot.wouldSwapNestShulker(source, SlotRef.playerSlot(offhand))) {
            return false;
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingSwapAndPlace(
                reqId, now, source, hotbar, pos, expectedDelta, true, itemId, blockId
        );
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.SwapAndPlaceC2SPayload(
                new SwapAndPlaceC2S(reqId, source, hotbar, pos, itemId, targetState, flags)
        ));
        if (allowOptimisticPrediction) {
            OptimisticBlockPlacementTracker.get().predictSingle(mc, reqId, itemId, pos, targetState, now);
        }
        return true;
    }

    public synchronized EnsureResult ensureItemInOffhand(
            Minecraft mc,
            String itemId,
            int minCount,
            Predicate<WireItemStack> itemFilter
    ) {
        if (mc.player == null || !canScheduleNewRequests()) {
            return EnsureResult.UNAVAILABLE;
        }
        int offhand = PrinterConstants.OFFHAND_SLOT;
        int required = Math.max(1, minCount);
        WireItemStack currentOffhand = optimisticSnapshot.getPlayerStack(offhand);
        if (matchesSlotStack(currentOffhand, itemId, itemFilter, required)) {
            return EnsureResult.READY_IN_HOTBAR;
        }
        boolean creative = mc.player.hasInfiniteMaterials();
        long now = System.currentTimeMillis();
        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(itemId, optimisticSnapshot, itemFilter, offhand, required);
        if (slotOpt.isEmpty()) {
            return EnsureResult.UNAVAILABLE;
        }
        SlotRef source = slotOpt.get();
        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == offhand) {
            return EnsureResult.READY_IN_HOTBAR;
        }
        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, offhand, source, creative, now);
        if (prep == ReturnPrepResult.BLOCKED) {
            return EnsureResult.UNAVAILABLE;
        }
        if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
            return EnsureResult.SWAPPED_ENQUEUED;
        }
        if (optimisticSnapshot.wouldSwapNestShulker(source, SlotRef.playerSlot(offhand))) {
            return EnsureResult.UNAVAILABLE;
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return EnsureResult.UNAVAILABLE;
        }
        int reqId = nextRequestId();
        SlotRef dest = SlotRef.playerSlot(offhand);
        PendingAction action = new PendingAction.PendingSwap(reqId, now, source, dest);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(new SwapItemC2S(reqId, source, dest)));
        return EnsureResult.SWAPPED_ENQUEUED;
    }

    public synchronized boolean scheduleAtomicSequence(
            Minecraft mc,
            boolean stopOnFailure,
            List<AtomicSequenceStep> steps
    ) {
        if (mc.player == null
                || steps == null
                || steps.isEmpty()
                || steps.size() > PrinterConstants.MAX_ATOMIC_SEQUENCE_SIZE
                || !canScheduleNewRequests()) {
            return false;
        }
        List<AtomicActionOp> ops = new ArrayList<>(steps.size());
        List<PendingAction> pendingSteps = new ArrayList<>(steps.size());
        int totalCost = 0;
        for (AtomicSequenceStep step : steps) {
            if (step == null || step.op() == null || step.pendingAction() == null) {
                return false;
            }
            ops.add(step.op());
            pendingSteps.add(step.pendingAction());
            totalCost += Math.max(1, step.op().actionCost());
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(totalCost)) {
            return false;
        }
        for (AtomicActionOp op : ops) {
            if (op instanceof AtomicActionOp.InstantBreak breakOp
                    && breakOp.request().switchSelectedSlot()
                    && mc.player.getInventory().getSelectedSlot() != breakOp.request().hotbarSlot()) {
                mc.player.getInventory().setSelectedSlot(breakOp.request().hotbarSlot());
            }
        }
        int reqId = nextRequestId();
        long now = System.currentTimeMillis();
        PendingAction action = new PendingAction.PendingAtomicSequence(reqId, now, pendingSteps);
        actionsDispatchedThisTick += totalCost;
        enqueueAndReplay(mc, action, mc.player.hasInfiniteMaterials());
        ClientPlayNetworking.send(new PrinterPayloads.AtomicActionSequenceC2SPayload(
                new AtomicActionSequenceC2S(reqId, stopOnFailure, ops)
        ));
        return true;
    }

    /**
     * Dispatches a floating-candle placement from scratch (support position currently air/replaceable):
     * - When eligible (survival {@code SWAP} or creative already holding temp support), executes
     *   {@code [place support -> place candle -> instant-break support]} atomically in a single tick.
     * - Otherwise (e.g. {@code RETURN_FIRST} or creative needing a pick), stages Phase 1
     *   (placing the temp support block) while respecting return swaps and shulker guards.
     */
    public synchronized FloatingCandleDispatchResult scheduleFloatingCandleFull(
            Minecraft mc,
            WireBlockPos supportPos,
            String tempItemId,
            String tempBlockId,
            WireBlockState tempWireState,
            WireBlockPos candlePos,
            String candleItemId,
            String candleBlockId,
            WireBlockState candleWireState,
            int candleDelta
    ) {
        if (mc.player == null
                || !canScheduleNewRequests()
                || isPosPendingOrCooldown(supportPos)
                || isPosPendingOrCooldown(candlePos)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        var compat = PrinterServerGuard.get().compatFilter();
        if (!compat.isBlockSupportedById(tempBlockId)
                || !compat.isItemSupportedById(tempItemId)
                || !compat.isBlockSupportedById(candleBlockId)
                || !compat.isItemSupportedById(candleItemId)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }

        byte hotbar = printerHotbarSlot;
        boolean creative = mc.player.hasInfiniteMaterials();
        int minCandleCount = creative ? 1 : Math.max(1, candleDelta);
        long now = System.currentTimeMillis();

        if (!creative && scheduleMode != ScheduleMode.RETURN_FIRST) {
            if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            if (ring.canEnqueue(1) && canAffordActionCost(3)) {
                InventorySnapshot sim = optimisticSnapshot.deepCopy();
                Optional<SlotRef> tempSourceOpt = ItemSlotCache.scanBestSlot(
                        tempItemId, sim, ItemPredicates.ANY_NON_EMPTY, hotbar, 1
                );
                if (tempSourceOpt.isPresent()) {
                    SlotRef tempSource = tempSourceOpt.get();
                    AtomicSequenceStep step1 = buildAtomicPlaceStep(
                            tempSource, hotbar, supportPos, tempItemId, tempBlockId, tempWireState, 1, now, sim
                    );
                    if (step1 != null) {
                        step1.pendingAction().applyOptimistic(sim, false);
                        Optional<SlotRef> candleSourceOpt = ItemSlotCache.scanBestSlot(
                                candleItemId, sim, ItemPredicates.ANY_NON_EMPTY, hotbar, minCandleCount
                        );
                        if (candleSourceOpt.isPresent()) {
                            SlotRef candleSource = candleSourceOpt.get();
                            AtomicSequenceStep step2 = buildAtomicPlaceStep(
                                    candleSource, hotbar, candlePos, candleItemId, candleBlockId, candleWireState, candleDelta, now, sim
                            );
                            if (step2 != null) {
                                AtomicSequenceStep step3 = buildAtomicInstantBreakStep(hotbar, supportPos, tempWireState, now);
                                if (scheduleAtomicSequence(mc, true, List.of(step1, step2, step3))) {
                                    return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
                                }
                            }
                        }
                    }
                }
            }
        } else if (creative && scheduleMode != ScheduleMode.RETURN_FIRST) {
            boolean holdingTemp = matchesSlotStack(
                    optimisticSnapshot.getPlayerStack(hotbar), tempItemId, ItemPredicates.ANY_NON_EMPTY, 1
            );
            if (holdingTemp && ring.canEnqueue(1) && canAffordActionCost(4)) {
                AtomicSequenceStep step1 = buildAtomicDirectPlaceStep(
                        hotbar, supportPos, tempItemId, tempBlockId, tempWireState, 1, now
                );
                AtomicSequenceStep step2 = buildAtomicCreativePickStep(hotbar, candleItemId, now);
                AtomicSequenceStep step3 = buildAtomicDirectPlaceStep(
                        hotbar, candlePos, candleItemId, candleBlockId, candleWireState, candleDelta, now
                );
                AtomicSequenceStep step4 = buildAtomicInstantBreakStep(hotbar, supportPos, tempWireState, now);
                if (scheduleAtomicSequence(mc, true, List.of(step1, step2, step3, step4))) {
                    return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
                }
            } else if (!holdingTemp && ring.canEnqueue(2) && canAffordActionCost(5)) {
                ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
                if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
                    return FloatingCandleDispatchResult.STEP_DISPATCHED;
                }
                if (prep == ReturnPrepResult.NO_ACTION) {
                    enqueueCreativePick(mc, hotbar, tempItemId, null, now);
                    AtomicSequenceStep step1 = buildAtomicDirectPlaceStep(
                            hotbar, supportPos, tempItemId, tempBlockId, tempWireState, 1, now
                    );
                    AtomicSequenceStep step2 = buildAtomicCreativePickStep(hotbar, candleItemId, now);
                    AtomicSequenceStep step3 = buildAtomicDirectPlaceStep(
                            hotbar, candlePos, candleItemId, candleBlockId, candleWireState, candleDelta, now
                    );
                    AtomicSequenceStep step4 = buildAtomicInstantBreakStep(hotbar, supportPos, tempWireState, now);
                    if (scheduleAtomicSequence(mc, true, List.of(step1, step2, step3, step4))) {
                        return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
                    }
                    return FloatingCandleDispatchResult.STEP_DISPATCHED;
                }
            }
        }

        int beforeActions = actionsDispatchedThisTick;
        boolean placedSupport = schedulePlace(
                mc, supportPos, tempItemId, tempBlockId, tempWireState,
                (byte) 0, 1, ItemPredicates.ANY_NON_EMPTY, false
        );
        if (placedSupport || actionsDispatchedThisTick > beforeActions) {
            return FloatingCandleDispatchResult.STEP_DISPATCHED;
        }
        return FloatingCandleDispatchResult.NOT_DISPATCHED;
    }

    /**
     * Dispatches a batch of {@code K >= 2} non-conflicting same-item floating candles in a single tick
     * using {@code VerifiedMultiPlace/SwapAndMultiPlace} + {@code VerifiedMultiInstantBreak} (reducing
     * 2*K slot swaps and K packets down to at most 2 swaps and 3..5 pipelined packets).
     */
    public synchronized FloatingCandleDispatchResult scheduleFloatingCandleBatchFull(
            Minecraft mc,
            List<PlaceEntry> supportEntries,
            List<WireBlockPos> supportPositions,
            String tempItemId,
            String tempBlockId,
            WireBlockState tempWireState,
            List<PlaceEntry> candleEntries,
            List<WireBlockPos> candlePositions,
            String candleItemId,
            String candleBlockId,
            int totalCandleDelta
    ) {
        int count = supportEntries.size();
        if (mc.player == null
                || count < 2
                || count != supportPositions.size()
                || count != candleEntries.size()
                || count != candlePositions.size()
                || count > PrinterConstants.MAX_BATCH_SIZE
                || !canScheduleNewRequests()) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        var compat = PrinterServerGuard.get().compatFilter();
        if (!compat.isBlockSupportedById(tempBlockId)
                || !compat.isItemSupportedById(tempItemId)
                || !compat.isBlockSupportedById(candleBlockId)
                || !compat.isItemSupportedById(candleItemId)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }

        byte hotbar = printerHotbarSlot;
        boolean creative = mc.player.hasInfiniteMaterials();
        long now = System.currentTimeMillis();

        if (!creative && scheduleMode != ScheduleMode.RETURN_FIRST) {
            if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            int totalCost = count * 3;
            if (!ring.canEnqueue(3) || !canAffordActionCost(totalCost)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            InventorySnapshot sim = optimisticSnapshot.deepCopy();
            Optional<SlotRef> tempSourceOpt = ItemSlotCache.scanBestSlot(
                    tempItemId, sim, ItemPredicates.ANY_NON_EMPTY, hotbar, count
            );
            if (tempSourceOpt.isEmpty()) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            SlotRef tempSource = tempSourceOpt.get();
            boolean tempInHotbar = tempSource.kind() == SlotRef.Kind.PLAYER_INV && tempSource.outerSlot() == hotbar;
            if (!tempInHotbar && sim.wouldSwapNestShulker(tempSource, SlotRef.playerSlot(hotbar))) {
                blockedHotbarShulkerSlot = hotbar;
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            if (!tempInHotbar) {
                sim.applySwap(tempSource, SlotRef.playerSlot(hotbar));
            }
            sim.applyDecrement(hotbar, count, false);

            int minCandleCount = Math.max(1, totalCandleDelta);
            Optional<SlotRef> candleSourceOpt = ItemSlotCache.scanBestSlot(
                    candleItemId, sim, ItemPredicates.ANY_NON_EMPTY, hotbar, minCandleCount
            );
            if (candleSourceOpt.isEmpty()) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            SlotRef candleSource = candleSourceOpt.get();
            boolean candleInHotbar = candleSource.kind() == SlotRef.Kind.PLAYER_INV && candleSource.outerSlot() == hotbar;
            if (!candleInHotbar && sim.wouldSwapNestShulker(candleSource, SlotRef.playerSlot(hotbar))) {
                blockedHotbarShulkerSlot = hotbar;
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }

            boolean placedSupports = tempInHotbar
                    ? enqueueDirectMultiPlace(mc, hotbar, tempItemId, supportEntries, supportPositions, count, false, now, false)
                    : enqueueSwapAndMultiPlace(mc, tempSource, hotbar, tempItemId, supportEntries, supportPositions, count, false, now, false);
            if (!placedSupports) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            boolean placedCandles = candleInHotbar
                    ? enqueueDirectMultiPlace(mc, hotbar, candleItemId, candleEntries, candlePositions, totalCandleDelta, false, now, true)
                    : enqueueSwapAndMultiPlace(mc, candleSource, hotbar, candleItemId, candleEntries, candlePositions, totalCandleDelta, false, now, true);
            if (!placedCandles) {
                return FloatingCandleDispatchResult.STEP_DISPATCHED;
            }
            scheduleMultiInstantBreak(mc, hotbar, supportPositions, WireDirection.UP, tempWireState, false, (byte) 0);
            return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
        }

        if (creative && scheduleMode != ScheduleMode.RETURN_FIRST) {
            boolean holdingTemp = matchesSlotStack(
                    optimisticSnapshot.getPlayerStack(hotbar), tempItemId, ItemPredicates.ANY_NON_EMPTY, 1
            );
            int neededSlots = holdingTemp ? 4 : 5;
            int totalCost = (holdingTemp ? 1 : 2) + count * 3;
            if (!ring.canEnqueue(neededSlots) || !canAffordActionCost(totalCost)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            if (!holdingTemp) {
                ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
                if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
                    return FloatingCandleDispatchResult.STEP_DISPATCHED;
                }
                if (prep == ReturnPrepResult.BLOCKED) {
                    return FloatingCandleDispatchResult.NOT_DISPATCHED;
                }
                enqueueCreativePick(mc, hotbar, tempItemId, null, now);
            }
            boolean placedSupports = enqueueDirectMultiPlace(
                    mc, hotbar, tempItemId, supportEntries, supportPositions, count, true, now, false
            );
            if (!placedSupports) {
                return FloatingCandleDispatchResult.STEP_DISPATCHED;
            }
            enqueueCreativePick(mc, hotbar, candleItemId, null, now);
            boolean placedCandles = enqueueDirectMultiPlace(
                    mc, hotbar, candleItemId, candleEntries, candlePositions, totalCandleDelta, true, now, true
            );
            if (!placedCandles) {
                return FloatingCandleDispatchResult.STEP_DISPATCHED;
            }
            scheduleMultiInstantBreak(mc, hotbar, supportPositions, WireDirection.UP, tempWireState, false, (byte) 0);
            return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
        }

        return FloatingCandleDispatchResult.NOT_DISPATCHED;
    }

    /**
     * Stages a batch of temporary support blocks in a single {@code VerifiedMultiPlace/SwapAndMultiPlace}
     * (or single {@code VerifiedPlace} for size 1) without optimistic client prediction. Used by
     * {@code RETURN_FIRST} and low-capacity fallbacks so all staged supports land in 1 RTT.
     */
    public synchronized FloatingCandleDispatchResult scheduleFloatingCandleBatchStageSupports(
            Minecraft mc,
            List<PlaceEntry> supportEntries,
            String tempItemId,
            String tempBlockId,
            WireBlockState tempWireState
    ) {
        if (mc.player == null || supportEntries == null || supportEntries.isEmpty() || !canScheduleNewRequests()) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        int beforeActions = actionsDispatchedThisTick;
        boolean dispatched;
        if (supportEntries.size() == 1) {
            dispatched = schedulePlace(
                    mc,
                    supportEntries.get(0).pos(),
                    tempItemId,
                    tempBlockId,
                    tempWireState,
                    (byte) 0,
                    1,
                    ItemPredicates.ANY_NON_EMPTY,
                    false
            );
        } else {
            dispatched = scheduleMultiPlace(
                    mc,
                    tempItemId,
                    supportEntries,
                    supportEntries.size(),
                    ItemPredicates.ANY_NON_EMPTY,
                    false
            );
        }
        if (dispatched || actionsDispatchedThisTick > beforeActions) {
            return FloatingCandleDispatchResult.STEP_DISPATCHED;
        }
        return FloatingCandleDispatchResult.NOT_DISPATCHED;
    }

    /**
     * Finishes a batch of {@code K >= 2} staged floating candles whose temporary supports are already
     * confirmed in the world, placing all same-item candles in one {@code MultiPlace/SwapAndMultiPlace}
     * and immediately breaking all {@code K} supports in one {@code VerifiedMultiInstantBreak} in the
     * same tick (honoring {@code RETURN_FIRST} and shulker guards).
     */
    public synchronized FloatingCandleDispatchResult scheduleFloatingCandleBatchFinish(
            Minecraft mc,
            List<WireBlockPos> supportPositions,
            WireBlockState tempWireState,
            List<PlaceEntry> candleEntries,
            List<WireBlockPos> candlePositions,
            String candleItemId,
            String candleBlockId,
            int totalCandleDelta
    ) {
        int count = candleEntries.size();
        if (mc.player == null
                || count < 2
                || count != supportPositions.size()
                || count != candlePositions.size()
                || count > PrinterConstants.MAX_BATCH_SIZE
                || !canScheduleNewRequests()) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        var compat = PrinterServerGuard.get().compatFilter();
        if (!compat.isBlockSupportedById(candleBlockId) || !compat.isItemSupportedById(candleItemId)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }

        byte hotbar = printerHotbarSlot;
        boolean creative = mc.player.hasInfiniteMaterials();
        long now = System.currentTimeMillis();

        if (creative) {
            boolean holdingCandle = matchesSlotStack(
                    optimisticSnapshot.getPlayerStack(hotbar), candleItemId, ItemPredicates.ANY_NON_EMPTY, 1
            );
            int neededSlots = holdingCandle ? 2 : 3;
            int totalCost = (holdingCandle ? 0 : 1) + count * 2;
            if (!ring.canEnqueue(neededSlots) || !canAffordActionCost(totalCost)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            if (!holdingCandle) {
                ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
                if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
                    return FloatingCandleDispatchResult.STEP_DISPATCHED;
                }
                if (prep == ReturnPrepResult.BLOCKED) {
                    return FloatingCandleDispatchResult.NOT_DISPATCHED;
                }
                enqueueCreativePick(mc, hotbar, candleItemId, null, now);
            }
            boolean placed = enqueueDirectMultiPlace(
                    mc, hotbar, candleItemId, candleEntries, candlePositions, totalCandleDelta, true, now, true
            );
            if (!placed) {
                return FloatingCandleDispatchResult.STEP_DISPATCHED;
            }
            scheduleMultiInstantBreak(mc, hotbar, supportPositions, WireDirection.UP, tempWireState, false, (byte) 0);
            return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
        }

        int minCount = Math.max(1, totalCandleDelta);
        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(
                candleItemId, optimisticSnapshot, ItemPredicates.ANY_NON_EMPTY, hotbar, minCount
        );
        if (slotOpt.isEmpty()) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        SlotRef source = slotOpt.get();
        int totalCost = count * 2;
        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == hotbar) {
            if (!ring.canEnqueue(2) || !canAffordActionCost(totalCost)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            boolean placed = enqueueDirectMultiPlace(
                    mc, hotbar, candleItemId, candleEntries, candlePositions, totalCandleDelta, false, now, true
            );
            if (!placed) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            scheduleMultiInstantBreak(mc, hotbar, supportPositions, WireDirection.UP, tempWireState, false, (byte) 0);
            return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
        }

        if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, hotbar, source, false, now);
        if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
            return FloatingCandleDispatchResult.STEP_DISPATCHED;
        }
        if (prep == ReturnPrepResult.BLOCKED) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        if (checkAndBlockHotbarShulkerBeforeSwap(hotbar, source)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        if (!ring.canEnqueue(2) || !canAffordActionCost(totalCost)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        boolean placed = enqueueSwapAndMultiPlace(
                mc, source, hotbar, candleItemId, candleEntries, candlePositions, totalCandleDelta, false, now, true
        );
        if (!placed) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        scheduleMultiInstantBreak(mc, hotbar, supportPositions, WireDirection.UP, tempWireState, false, (byte) 0);
        return FloatingCandleDispatchResult.COMPLETED_ATOMIC;
    }

    /**
     * Finishes a staged floating candle when the temporary support block is already present in the world:
     * atomically executes {@code [creative pick?] -> [place/swap-and-place candle] -> [instant-break support]}
     * in a single server tick (with {@code stopOnFailure = true}), while honoring {@code RETURN_FIRST} and
     * shulker nesting protection.
     */
    public synchronized FloatingCandleDispatchResult scheduleFloatingCandleFinish(
            Minecraft mc,
            WireBlockPos supportPos,
            WireBlockState tempWireState,
            WireBlockPos candlePos,
            String candleItemId,
            String candleBlockId,
            WireBlockState candleWireState,
            int candleDelta
    ) {
        if (mc.player == null
                || !canScheduleNewRequests()
                || isPosPendingOrCooldown(candlePos)
                || isPosPendingOrCooldown(supportPos)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        var compat = PrinterServerGuard.get().compatFilter();
        if (!compat.isBlockSupportedById(candleBlockId) || !compat.isItemSupportedById(candleItemId)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }

        byte hotbar = printerHotbarSlot;
        boolean creative = mc.player.hasInfiniteMaterials();
        long now = System.currentTimeMillis();

        if (creative) {
            if (matchesSlotStack(optimisticSnapshot.getPlayerStack(hotbar), candleItemId, ItemPredicates.ANY_NON_EMPTY, 1)) {
                if (!ring.canEnqueue(1) || !canAffordActionCost(2)) {
                    return FloatingCandleDispatchResult.NOT_DISPATCHED;
                }
                AtomicSequenceStep step1 = buildAtomicDirectPlaceStep(
                        hotbar, candlePos, candleItemId, candleBlockId, candleWireState, candleDelta, now
                );
                AtomicSequenceStep step2 = buildAtomicInstantBreakStep(hotbar, supportPos, tempWireState, now);
                return scheduleAtomicSequence(mc, true, List.of(step1, step2))
                        ? FloatingCandleDispatchResult.COMPLETED_ATOMIC
                        : FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
            if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
                return FloatingCandleDispatchResult.STEP_DISPATCHED;
            }
            if (prep == ReturnPrepResult.BLOCKED) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            if (!ring.canEnqueue(1) || !canAffordActionCost(3)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            AtomicSequenceStep step1 = buildAtomicCreativePickStep(hotbar, candleItemId, now);
            AtomicSequenceStep step2 = buildAtomicDirectPlaceStep(
                    hotbar, candlePos, candleItemId, candleBlockId, candleWireState, candleDelta, now
            );
            AtomicSequenceStep step3 = buildAtomicInstantBreakStep(hotbar, supportPos, tempWireState, now);
            return scheduleAtomicSequence(mc, true, List.of(step1, step2, step3))
                    ? FloatingCandleDispatchResult.COMPLETED_ATOMIC
                    : FloatingCandleDispatchResult.NOT_DISPATCHED;
        }

        int minCount = Math.max(1, candleDelta);
        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(
                candleItemId, optimisticSnapshot, ItemPredicates.ANY_NON_EMPTY, hotbar, minCount
        );
        if (slotOpt.isEmpty()) {
            if (MissingBlockTracker.get().isWithinReach(mc.player, candlePos)) {
                MissingBlockTracker.get().recordMissingFromOptimistic(
                        candleItemId,
                        MissingBlockTracker.kindFromPredicate(ItemPredicates.ANY_NON_EMPTY),
                        optimisticSnapshot
                );
            }
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }

        SlotRef source = slotOpt.get();
        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == hotbar) {
            if (!ring.canEnqueue(1) || !canAffordActionCost(2)) {
                return FloatingCandleDispatchResult.NOT_DISPATCHED;
            }
            AtomicSequenceStep step1 = buildAtomicDirectPlaceStep(
                    hotbar, candlePos, candleItemId, candleBlockId, candleWireState, candleDelta, now
            );
            AtomicSequenceStep step2 = buildAtomicInstantBreakStep(hotbar, supportPos, tempWireState, now);
            return scheduleAtomicSequence(mc, true, List.of(step1, step2))
                    ? FloatingCandleDispatchResult.COMPLETED_ATOMIC
                    : FloatingCandleDispatchResult.NOT_DISPATCHED;
        }

        if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, hotbar, source, false, now);
        if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
            return FloatingCandleDispatchResult.STEP_DISPATCHED;
        }
        if (prep == ReturnPrepResult.BLOCKED) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        if (checkAndBlockHotbarShulkerBeforeSwap(hotbar, source)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(2)) {
            return FloatingCandleDispatchResult.NOT_DISPATCHED;
        }
        AtomicSequenceStep step1 = new AtomicSequenceStep(
                new AtomicActionOp.SwapAndPlace(new SwapAndPlaceC2S(
                        0, source, hotbar, candlePos, candleItemId, candleWireState, (byte) 0
                )),
                new PendingAction.PendingSwapAndPlace(
                        0, now, source, hotbar, candlePos, candleDelta, false, candleItemId, candleBlockId
                )
        );
        AtomicSequenceStep step2 = buildAtomicInstantBreakStep(hotbar, supportPos, tempWireState, now);
        return scheduleAtomicSequence(mc, true, List.of(step1, step2))
                ? FloatingCandleDispatchResult.COMPLETED_ATOMIC
                : FloatingCandleDispatchResult.NOT_DISPATCHED;
    }

    private @Nullable AtomicSequenceStep buildAtomicPlaceStep(
            SlotRef source,
            byte hotbar,
            WireBlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            int delta,
            long now,
            InventorySnapshot snapshot
    ) {
        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == hotbar) {
            return buildAtomicDirectPlaceStep(hotbar, pos, itemId, blockId, targetState, delta, now);
        }
        if (snapshot.wouldSwapNestShulker(source, SlotRef.playerSlot(hotbar))) {
            blockedHotbarShulkerSlot = hotbar;
            return null;
        }
        return new AtomicSequenceStep(
                new AtomicActionOp.SwapAndPlace(new SwapAndPlaceC2S(
                        0, source, hotbar, pos, itemId, targetState, (byte) 0
                )),
                new PendingAction.PendingSwapAndPlace(
                        0, now, source, hotbar, pos, delta, false, itemId, blockId
                )
        );
    }

    private static AtomicSequenceStep buildAtomicDirectPlaceStep(
            byte hotbar,
            WireBlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            int delta,
            long now
    ) {
        return new AtomicSequenceStep(
                new AtomicActionOp.Place(new VerifiedPlaceC2S(
                        0, hotbar, pos, itemId, blockId, targetState, (byte) 0
                )),
                new PendingAction.PendingPlace(
                        0, now, hotbar, pos, delta, false, itemId, blockId
                )
        );
    }

    private static AtomicSequenceStep buildAtomicCreativePickStep(byte hotbar, String itemId, long now) {
        return new AtomicSequenceStep(
                new AtomicActionOp.CreativePick(new CreativePickItemC2S(0, hotbar, itemId, 1, null)),
                new PendingAction.PendingCreativePick(0, now, hotbar, itemId, 1, null)
        );
    }

    private static AtomicSequenceStep buildAtomicInstantBreakStep(
            byte hotbar,
            WireBlockPos supportPos,
            WireBlockState tempWireState,
            long now
    ) {
        return new AtomicSequenceStep(
                new AtomicActionOp.InstantBreak(new VerifiedInstantBreakC2S(
                        0, hotbar, supportPos, WireDirection.UP, tempWireState, (byte) 0
                )),
                new PendingAction.PendingInstantBreak(0, now, hotbar, supportPos, false)
        );
    }

    public synchronized EnsureResult ensureSlotInHotbar(
            Minecraft mc,
            byte hotbar,
            SlotRef sourceSlot,
            String expectedItemId,
            Predicate<WireItemStack> itemFilter
    ) {
        if (mc.player == null || !canScheduleNewRequests() || sourceSlot == null) {
            return EnsureResult.UNAVAILABLE;
        }
        if (hotbar < 0 || hotbar >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            return EnsureResult.UNAVAILABLE;
        }
        if (sourceSlot.kind() == SlotRef.Kind.PLAYER_INV && sourceSlot.outerSlot() == hotbar) {
            WireItemStack currentHotbar = optimisticSnapshot.getPlayerStack(hotbar);
            return matchesSlotStack(currentHotbar, expectedItemId, itemFilter, 1)
                    ? EnsureResult.READY_IN_HOTBAR
                    : EnsureResult.UNAVAILABLE;
        }
        WireItemStack sourceStack = optimisticSnapshot.getStack(sourceSlot);
        if (!matchesSlotStack(sourceStack, expectedItemId, itemFilter, 1)) {
            return EnsureResult.UNAVAILABLE;
        }
        if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
            return EnsureResult.UNAVAILABLE;
        }
        boolean creative = mc.player.hasInfiniteMaterials();
        long now = System.currentTimeMillis();
        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, hotbar, sourceSlot, creative, now);
        if (prep == ReturnPrepResult.BLOCKED) {
            return EnsureResult.UNAVAILABLE;
        }
        if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
            return EnsureResult.SWAPPED_ENQUEUED;
        }
        if (checkAndBlockHotbarShulkerBeforeSwap(hotbar, sourceSlot)) {
            return EnsureResult.UNAVAILABLE;
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return EnsureResult.UNAVAILABLE;
        }
        int reqId = nextRequestId();
        SlotRef dest = SlotRef.playerSlot(hotbar);
        PendingAction action = new PendingAction.PendingSwap(reqId, now, sourceSlot, dest);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(new SwapItemC2S(reqId, sourceSlot, dest)));
        return EnsureResult.SWAPPED_ENQUEUED;
    }

    public synchronized boolean hasInFlightSlotMutation(int outerSlot) {
        if (ring.isEmpty()) {
            return false;
        }
        final boolean[] mutated = {false};
        ring.forEachInOrder(action -> {
            if (!mutated[0] && actionMutatesOuterSlotIdentity(action, outerSlot)) {
                mutated[0] = true;
            }
        });
        return mutated[0];
    }

    private static boolean actionMutatesOuterSlotIdentity(PendingAction action, int outerSlot) {
        if (!action.touchesOuterSlot(outerSlot)) {
            return false;
        }
        return switch (action) {
            case PendingAction.PendingSwap ignored -> true;
            case PendingAction.PendingSwapAndPlace ignored -> true;
            case PendingAction.PendingSwapAndMultiPlace ignored -> true;
            case PendingAction.PendingCreativePick ignored -> true;
            case PendingAction.PendingMerge ignored -> true;
            case PendingAction.PendingAtomicSequence seq -> {
                for (PendingAction step : seq.steps()) {
                    if (actionMutatesOuterSlotIdentity(step, outerSlot)) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    public synchronized EnsureResult ensureItemInHotbar(
            Minecraft mc,
            String itemId,
            Predicate<WireItemStack> itemFilter
    ) {
        return ensureItemInHotbar(mc, printerHotbarSlot, itemId, itemFilter);
    }

    public synchronized EnsureResult ensureItemInHotbar(
            Minecraft mc,
            byte hotbar,
            String itemId,
            Predicate<WireItemStack> itemFilter
    ) {
        if (mc.player == null || !canScheduleNewRequests()) {
            return EnsureResult.UNAVAILABLE;
        }
        if (hotbar < 0 || hotbar >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            return EnsureResult.UNAVAILABLE;
        }
        WireItemStack currentHotbar = optimisticSnapshot.getPlayerStack(hotbar);
        if (matchesSlotStack(currentHotbar, itemId, itemFilter, 1)) {
            return EnsureResult.READY_IN_HOTBAR;
        }
        boolean creative = mc.player.hasInfiniteMaterials();
        long now = System.currentTimeMillis();
        if (creative
                && PrinterServerGuard.get().compatFilter().isItemSupportedById(itemId)
                && canCreativePickForFilter(itemId, itemFilter)) {
            ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
            if (prep == ReturnPrepResult.BLOCKED) {
                return EnsureResult.UNAVAILABLE;
            }
            if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
                return EnsureResult.SWAPPED_ENQUEUED;
            }
            if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
                return EnsureResult.UNAVAILABLE;
            }
            enqueueCreativePick(mc, hotbar, itemId, resolveCreativePotionId(itemFilter), now);
            return EnsureResult.SWAPPED_ENQUEUED;
        }
        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(itemId, optimisticSnapshot, itemFilter, hotbar, 1);
        if (slotOpt.isEmpty()) {
            return EnsureResult.UNAVAILABLE;
        }
        SlotRef source = slotOpt.get();
        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == hotbar) {
            return EnsureResult.READY_IN_HOTBAR;
        }
        if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
            return EnsureResult.UNAVAILABLE;
        }
        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, hotbar, source, creative, now);
        if (prep == ReturnPrepResult.BLOCKED) {
            return EnsureResult.UNAVAILABLE;
        }
        if (prep == ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK) {
            return EnsureResult.SWAPPED_ENQUEUED;
        }
        if (checkAndBlockHotbarShulkerBeforeSwap(hotbar, source)) {
            return EnsureResult.UNAVAILABLE;
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return EnsureResult.UNAVAILABLE;
        }
        int reqId = nextRequestId();
        SlotRef dest = SlotRef.playerSlot(hotbar);
        PendingAction action = new PendingAction.PendingSwap(reqId, now, source, dest);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(new SwapItemC2S(reqId, source, dest)));
        return EnsureResult.SWAPPED_ENQUEUED;
    }

    public synchronized int maxAvailableStackCountForMultiPlace(
            String itemId,
            Predicate<WireItemStack> itemFilter
    ) {
        byte hotbar = printerHotbarSlot;
        Predicate<SlotRef> slotFilter = placementSlotFilter(itemId);
        WireItemStack held = optimisticSnapshot.getPlayerStack(hotbar);
        if ((slotFilter == null || slotFilter.test(SlotRef.playerSlot(hotbar)))
                && matchesSlotStack(held, itemId, itemFilter, 1)) {
            return held.count();
        }
        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(
                itemId, optimisticSnapshot, itemFilter, slotFilter, hotbar, 1
        );
        if (slotOpt.isEmpty()) {
            return 0;
        }
        WireItemStack best = optimisticSnapshot.getStack(slotOpt.get());
        return best.empty() ? 0 : best.count();
    }

    private @Nullable Predicate<SlotRef> placementSlotFilter(String itemId) {
        if (!ClientWireConverter.isShulkerBoxItemId(itemId)) {
            return null;
        }
        // Only place a shulker box when neither the box itself nor any of its inner slots has an in-flight request.
        return ref -> !ring.referencesOuterSlot(ref.outerSlot());
    }

    public synchronized boolean scheduleMultiPlace(
            Minecraft mc,
            String itemId,
            List<PlaceEntry> entries,
            int totalExpectedDelta,
            Predicate<WireItemStack> itemFilter
    ) {
        return scheduleMultiPlace(mc, itemId, entries, totalExpectedDelta, itemFilter, true);
    }

    public synchronized boolean scheduleMultiPlace(
            Minecraft mc,
            String itemId,
            List<PlaceEntry> entries,
            int totalExpectedDelta,
            Predicate<WireItemStack> itemFilter,
            boolean allowOptimisticPrediction
    ) {
        if (mc.player == null || entries.isEmpty() || entries.size() > PrinterConstants.MAX_BATCH_SIZE || !canScheduleNewRequests()) {
            return false;
        }
        var compat = PrinterServerGuard.get().compatFilter();
        if (!compat.isItemSupportedById(itemId)) {
            return false;
        }
        for (PlaceEntry entry : entries) {
            if (!compat.isBlockSupportedById(entry.targetState().blockId())) {
                return false;
            }
        }
        byte hotbar = printerHotbarSlot;
        boolean creative = mc.player.hasInfiniteMaterials();
        int minCount = creative ? 1 : Math.max(1, totalExpectedDelta);
        long now = System.currentTimeMillis();
        Predicate<SlotRef> slotFilter = placementSlotFilter(itemId);
        List<WireBlockPos> positions = new ArrayList<>(entries.size());
        for (PlaceEntry entry : entries) {
            positions.add(entry.pos());
        }

        if (creative) {
            if ((slotFilter == null || slotFilter.test(SlotRef.playerSlot(hotbar)))
                    && matchesSlotStack(optimisticSnapshot.getPlayerStack(hotbar), itemId, itemFilter, 1)) {
                return enqueueDirectMultiPlace(
                        mc, hotbar, itemId, entries, positions, totalExpectedDelta, true, now, allowOptimisticPrediction
                );
            }
            if (canCreativePickForFilter(itemId, itemFilter)) {
                ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
                if (prep != ReturnPrepResult.NO_ACTION) {
                    return false;
                }
                String potionId = resolveCreativePotionId(itemFilter);
                int totalCost = 1 + entries.size();
                if (ring.canEnqueue(2) && canAffordActionCost(totalCost)) {
                    enqueueCreativePick(mc, hotbar, itemId, potionId, now);
                    return enqueueDirectMultiPlace(
                            mc, hotbar, itemId, entries, positions, totalExpectedDelta, true, now, allowOptimisticPrediction
                    );
                }
                if (ring.targetCapacity() < 2 && ring.canEnqueue(1) && canAffordActionCost(1)) {
                    enqueueCreativePick(mc, hotbar, itemId, potionId, now);
                }
                return false;
            }
        }

        Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(
                itemId, optimisticSnapshot, itemFilter, slotFilter, hotbar, minCount
        );
        if (slotOpt.isEmpty()) {
            return false;
        }
        SlotRef source = slotOpt.get();

        if (source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == hotbar) {
            return enqueueDirectMultiPlace(
                    mc, hotbar, itemId, entries, positions, totalExpectedDelta, creative, now, allowOptimisticPrediction
            );
        }

        if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
            return false;
        }
        ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, hotbar, source, creative, now);
        if (prep != ReturnPrepResult.NO_ACTION) {
            return false;
        }
        if (checkAndBlockHotbarShulkerBeforeSwap(hotbar, source)) {
            return false;
        }
        return enqueueSwapAndMultiPlace(
                mc, source, hotbar, itemId, entries, positions, totalExpectedDelta, creative, now, allowOptimisticPrediction
        );
    }

    public synchronized boolean scheduleSwap(Minecraft mc, SlotRef slotA, SlotRef slotB) {
        if (mc.player == null || !canScheduleNewRequests() || !canAffordActionCost(1) || slotA.equals(slotB)) {
            return false;
        }
        if (optimisticSnapshot.wouldSwapNestShulker(slotA, slotB)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingSwap(reqId, System.currentTimeMillis(), slotA, slotB);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, mc.player.hasInfiniteMaterials());
        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(new SwapItemC2S(reqId, slotA, slotB)));
        return true;
    }

    public synchronized boolean scheduleMerge(Minecraft mc, SlotRef slotA, SlotRef slotB, int maxStackSize) {
        if (mc.player == null
                || !canScheduleNewRequests()
                || !canAffordActionCost(1)
                || slotA.equals(slotB)
                || ring.referencesOuterSlot(slotA.outerSlot())
                || ring.referencesOuterSlot(slotB.outerSlot())) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingMerge(reqId, System.currentTimeMillis(), slotA, slotB, maxStackSize);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, mc.player.hasInfiniteMaterials());
        ClientPlayNetworking.send(new PrinterPayloads.MergeItemC2SPayload(new MergeItemC2S(reqId, slotA, slotB)));
        return true;
    }

    public synchronized boolean tryScheduleIdleMerge(Minecraft mc) {
        if (!PrinterSettings.get().idleMergePartialStacks()
                || mc == null
                || mc.player == null
                || !canScheduleNewRequests()
                || !canAffordActionCost(1)
                || mc.player.containerMenu != mc.player.inventoryMenu
                || mc.player.isUsingItem()) {
            return false;
        }
        Inventory inv = mc.player.getInventory();
        long nowMs = System.currentTimeMillis();
        if (ring.isEmpty()
                && lastIdleMergeEmptyGen == optimisticGeneration
                && lastIdleMergeEmptyHotbar == printerHotbarSlot
                && nowMs < nextMergeCooldownExpiryMs
                && matchesLastIdleMergeInventory(inv)) {
            return false;
        }
        List<IdleMergePlanner.StackCandidate> candidates = new ArrayList<>();
        Map<String, List<NativeMergeGroup>> groupsByItem = new HashMap<>();
        int[] nextGroupKey = {1};

        for (int outer = 0; outer < PrinterConstants.PLAYER_MAIN_INV_SIZE; outer++) {
            if (ring.referencesOuterSlot(outer)) {
                continue;
            }
            SlotRef ref = SlotRef.playerSlot(outer);
            addIdleMergeCandidate(ref, inv.getItem(outer), optimisticSnapshot.getPlayerStack(outer), groupsByItem, nextGroupKey, candidates);
        }

        if (optimisticSnapshot.hasTrackedShulkers()) {
            NonNullList<ItemStack> innerNatives = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
            optimisticSnapshot.forEachTrackedShulkerOuterSlot(outer -> {
                if (ring.referencesOuterSlot(outer)) {
                    return;
                }
                ItemStack outerNative = inv.getItem(outer);
                if (outerNative.getCount() != 1 || !ClientWireConverter.isShulkerBoxItem(outerNative)) {
                    return;
                }
                ItemContainerContents contents = outerNative.get(DataComponents.CONTAINER);
                if (contents == null || contents.equals(ItemContainerContents.EMPTY)) {
                    return;
                }
                contents.copyInto(innerNatives);
                for (int inner = 0; inner < PrinterConstants.SHULKER_SLOT_COUNT; inner++) {
                    ItemStack innerStack = innerNatives.get(inner);
                    if (!innerStack.isEmpty()) {
                        SlotRef ref = SlotRef.shulkerSlot(outer, inner);
                        addIdleMergeCandidate(ref, innerStack, optimisticSnapshot.getStack(ref), groupsByItem, nextGroupKey, candidates);
                    }
                }
            });
        }

        IdleMergePlanner.MergePlan plan = IdleMergePlanner.findNextMergePair(
                candidates,
                printerHotbarSlot,
                PrinterConstants.IDLE_MERGE_STACK_THRESHOLD,
                this::isMergePairAllowed
        );
        if (plan == null) {
            if (ring.isEmpty()) {
                recordEmptyIdleMergeInventory(inv);
                lastIdleMergeEmptyGen = optimisticGeneration;
                lastIdleMergeEmptyHotbar = printerHotbarSlot;
                recomputeNextMergeCooldownExpiry(nowMs);
            }
            return false;
        }
        lastIdleMergeEmptyGen = -1L;
        return scheduleMerge(mc, plan.slotA(), plan.slotB(), plan.maxStackSize());
    }

    private void recomputeNextMergeCooldownExpiry(long nowMs) {
        if (mergePairCooldownUntilMs.isEmpty()) {
            nextMergeCooldownExpiryMs = Long.MAX_VALUE;
            return;
        }
        long earliest = Long.MAX_VALUE;
        for (Long until : mergePairCooldownUntilMs.values()) {
            if (until > nowMs && until < earliest) {
                earliest = until;
            }
        }
        nextMergeCooldownExpiryMs = earliest;
    }

    private boolean matchesLastIdleMergeInventory(Inventory inv) {
        for (int outer = 0; outer < PrinterConstants.PLAYER_MAIN_INV_SIZE; outer++) {
            ItemStack stack = inv.getItem(outer);
            if (stack != lastIdleMergeStacks[outer]) {
                return false;
            }
            if (!stack.isEmpty()) {
                if (stack.getCount() != lastIdleMergeCounts[outer]) {
                    return false;
                }
                int dmg = stack.isDamageableItem() ? stack.getDamageValue() : 0;
                if (dmg != lastIdleMergeDamages[outer]) {
                    return false;
                }
                Object container = ClientWireConverter.isShulkerBoxItem(stack) ? stack.get(DataComponents.CONTAINER) : null;
                if (container != lastIdleMergeContainers[outer]) {
                    return false;
                }
            }
        }
        return true;
    }

    private void recordEmptyIdleMergeInventory(Inventory inv) {
        for (int outer = 0; outer < PrinterConstants.PLAYER_MAIN_INV_SIZE; outer++) {
            ItemStack stack = inv.getItem(outer);
            lastIdleMergeStacks[outer] = stack;
            if (stack.isEmpty()) {
                lastIdleMergeCounts[outer] = 0;
                lastIdleMergeDamages[outer] = 0;
                lastIdleMergeContainers[outer] = null;
            } else {
                lastIdleMergeCounts[outer] = stack.getCount();
                lastIdleMergeDamages[outer] = stack.isDamageableItem() ? stack.getDamageValue() : 0;
                lastIdleMergeContainers[outer] = ClientWireConverter.isShulkerBoxItem(stack)
                        ? stack.get(DataComponents.CONTAINER)
                        : null;
            }
        }
    }

    private record NativeMergeGroup(int groupKey, ItemStack sample) {
    }

    private static void addIdleMergeCandidate(
            SlotRef ref,
            ItemStack nativeStack,
            WireItemStack optStack,
            Map<String, List<NativeMergeGroup>> groupsByItem,
            int[] nextGroupKey,
            List<IdleMergePlanner.StackCandidate> out
    ) {
        if (nativeStack.isEmpty() || optStack.empty() || !nativeStack.isStackable()) {
            return;
        }
        int maxStackSize = nativeStack.getMaxStackSize();
        if (maxStackSize <= 1 || nativeStack.getCount() >= maxStackSize) {
            return;
        }
        if (ClientWireConverter.isShulkerBoxItem(nativeStack) || optStack.containerItems() != null) {
            return;
        }
        WireItemStack nativeWire = ClientWireConverter.toWireItemStack(nativeStack, false);
        if (!nativeWire.equals(optStack)) {
            return;
        }
        List<NativeMergeGroup> itemGroups = groupsByItem.computeIfAbsent(nativeWire.itemId(), k -> new ArrayList<>(2));
        int groupKey = -1;
        for (NativeMergeGroup group : itemGroups) {
            if (ItemStack.isSameItemSameComponents(group.sample(), nativeStack)) {
                groupKey = group.groupKey();
                break;
            }
        }
        if (groupKey < 0) {
            groupKey = nextGroupKey[0]++;
            itemGroups.add(new NativeMergeGroup(groupKey, nativeStack));
        }
        out.add(new IdleMergePlanner.StackCandidate(
                ref,
                groupKey,
                nativeStack.getCount(),
                maxStackSize,
                ClientWireConverter.canFitInsideShulker(optStack)
        ));
    }

    public synchronized boolean scheduleInteract(
            Minecraft mc,
            WireHand hand,
            WireBlockPos pos,
            WireDirection face,
            String expectedItemId,
            WireBlockState expectedBefore,
            byte interactFlags,
            PendingAction.ExpectedInteractEffect expectedEffect,
            Predicate<WireItemStack> itemFilter
    ) {
        return scheduleInteract(
                mc,
                printerHotbarSlot,
                hand,
                pos,
                face,
                expectedItemId,
                expectedBefore,
                interactFlags,
                expectedEffect,
                itemFilter
        );
    }

    public synchronized boolean scheduleInteract(
            Minecraft mc,
            byte hotbarSlot,
            WireHand hand,
            WireBlockPos pos,
            WireDirection face,
            String expectedItemId,
            WireBlockState expectedBefore,
            byte interactFlags,
            PendingAction.ExpectedInteractEffect expectedEffect,
            Predicate<WireItemStack> itemFilter
    ) {
        if (mc.player == null || !canScheduleNewRequests() || isPosOnCooldown(pos)) {
            return false;
        }
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            return false;
        }
        byte hotbar = hotbarSlot;
        boolean creative = mc.player.hasInfiniteMaterials();
        long now = System.currentTimeMillis();

        boolean allowEmptyHandBlockUse = expectedItemId.isEmpty()
                && (interactFlags & PrinterConstants.INTERACT_FLAG_EMPTY_HAND_BLOCK_USE) != 0;
        if (hand == WireHand.MAIN_HAND && !expectedItemId.isEmpty() && !allowEmptyHandBlockUse) {
            boolean needSwitch = !matchesSlotStack(optimisticSnapshot.getPlayerStack(hotbar), expectedItemId, itemFilter, 1);
            if (needSwitch && creative
                    && PrinterServerGuard.get().compatFilter().isItemSupportedById(expectedItemId)
                    && canCreativePickForFilter(expectedItemId, itemFilter)) {
                ReturnPrepResult prep = prepareHotbarForCreativePick(mc, hotbar, now);
                if (prep != ReturnPrepResult.NO_ACTION) {
                    return false;
                }
                String potionId = resolveCreativePotionId(itemFilter);
                if (ring.canEnqueue(2) && canAffordActionCost(2)) {
                    enqueueCreativePick(mc, hotbar, expectedItemId, potionId, now);
                    needSwitch = false;
                } else if (ring.targetCapacity() < 2 && ring.canEnqueue(1) && canAffordActionCost(1)) {
                    enqueueCreativePick(mc, hotbar, expectedItemId, potionId, now);
                    return false;
                } else {
                    return false;
                }
            }
            if (needSwitch) {
                Optional<SlotRef> slotOpt = itemSlotCache.findBestSlot(expectedItemId, optimisticSnapshot, itemFilter, hotbar, 1);
                if (slotOpt.isEmpty()) {
                    return false;
                }
                SlotRef source = slotOpt.get();
                if (!(source.kind() == SlotRef.Kind.PLAYER_INV && source.outerSlot() == hotbar)) {
                    if (checkAndBlockHotbarShulkerBeforePrep(hotbar)) {
                        return false;
                    }
                    ReturnPrepResult prep = prepareReturnFirstIfNeeded(mc, hotbar, source, creative, now);
                    if (prep != ReturnPrepResult.NO_ACTION) {
                        return false;
                    }
                    if (checkAndBlockHotbarShulkerBeforeSwap(hotbar, source)) {
                        return false;
                    }
                    if (ring.canEnqueue(2) && canAffordActionCost(2)) {
                        int swapId = nextRequestId();
                        PendingAction swap = new PendingAction.PendingSwap(swapId, now, source, SlotRef.playerSlot(hotbar));
                        actionsDispatchedThisTick++;
                        enqueueAndReplay(mc, swap, creative);
                        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(
                                new SwapItemC2S(swapId, source, SlotRef.playerSlot(hotbar))
                        ));
                    } else if (ring.targetCapacity() < 2 && ring.canEnqueue(1) && canAffordActionCost(1)) {
                        int swapId = nextRequestId();
                        PendingAction swap = new PendingAction.PendingSwap(swapId, now, source, SlotRef.playerSlot(hotbar));
                        actionsDispatchedThisTick++;
                        enqueueAndReplay(mc, swap, creative);
                        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(
                                new SwapItemC2S(swapId, source, SlotRef.playerSlot(hotbar))
                        ));
                        return false;
                    } else {
                        return false;
                    }
                }
            }
        }

        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingInteract(reqId, now, hand, hotbar, pos, expectedEffect);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.VerifiedInteractC2SPayload(
                new VerifiedInteractC2S(reqId, hand, hotbar, pos, face, expectedItemId, expectedBefore, interactFlags)
        ));
        return true;
    }

    public synchronized boolean scheduleInstantBreak(
            Minecraft mc,
            byte hotbarSlot,
            WireBlockPos pos,
            WireDirection face,
            WireBlockState expectedState,
            boolean expectsToolDamage
    ) {
        return scheduleInstantBreak(mc, hotbarSlot, pos, face, expectedState, expectsToolDamage, (byte) 0);
    }

    public synchronized boolean scheduleInstantBreak(
            Minecraft mc,
            byte hotbarSlot,
            WireBlockPos pos,
            WireDirection face,
            WireBlockState expectedState,
            boolean expectsToolDamage,
            byte flags
    ) {
        if (mc.player == null || !canScheduleNewRequests() || !canAffordActionCost(1) || isPosOnCooldown(pos)) {
            return false;
        }
        if ((flags & PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT) != 0
                && mc.player.getInventory().getSelectedSlot() != hotbarSlot) {
            mc.player.getInventory().setSelectedSlot(hotbarSlot);
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingInstantBreak(
                reqId, System.currentTimeMillis(), hotbarSlot, pos, expectsToolDamage
        );
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, mc.player.hasInfiniteMaterials());
        ClientPlayNetworking.send(new PrinterPayloads.VerifiedInstantBreakC2SPayload(
                new VerifiedInstantBreakC2S(reqId, hotbarSlot, pos, face, expectedState, flags)
        ));
        return true;
    }

    public synchronized boolean scheduleMultiInstantBreak(
            Minecraft mc,
            byte hotbarSlot,
            List<WireBlockPos> positions,
            WireDirection face,
            WireBlockState expectedState,
            boolean expectsToolDamage,
            byte flags
    ) {
        if (mc.player == null
                || positions == null
                || positions.isEmpty()
                || positions.size() > PrinterConstants.MAX_BATCH_SIZE
                || !canScheduleNewRequests()
                || !ring.canEnqueue(1)
                || !canAffordActionCost(positions.size())) {
            return false;
        }
        if (positions.size() == 1) {
            return scheduleInstantBreak(mc, hotbarSlot, positions.get(0), face, expectedState, expectsToolDamage, flags);
        }
        if ((flags & PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT) != 0
                && mc.player.getInventory().getSelectedSlot() != hotbarSlot) {
            mc.player.getInventory().setSelectedSlot(hotbarSlot);
        }
        List<WireBlockPos> copy = List.copyOf(positions);
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingMultiInstantBreak(
                reqId, System.currentTimeMillis(), hotbarSlot, copy, expectsToolDamage
        );
        actionsDispatchedThisTick += copy.size();
        enqueueAndReplay(mc, action, mc.player.hasInfiniteMaterials());
        ClientPlayNetworking.send(new PrinterPayloads.VerifiedMultiInstantBreakC2SPayload(
                new VerifiedMultiInstantBreakC2S(reqId, hotbarSlot, face, expectedState, flags, copy)
        ));
        return true;
    }

    private enum ReturnPrepResult {
        NO_ACTION,
        RETURN_ENQUEUED_WAIT_NEXT_TICK,
        BLOCKED
    }

    private boolean enqueueDirectPlace(
            Minecraft mc,
            byte hotbar,
            WireBlockPos pos,
            String itemId,
            String blockId,
            WireBlockState targetState,
            byte flags,
            int expectedDelta,
            boolean useOffhand,
            boolean creative,
            long now,
            boolean allowOptimisticPrediction
    ) {
        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingPlace(
                reqId, now, hotbar, pos, expectedDelta, useOffhand, itemId, blockId
        );
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.VerifiedPlaceC2SPayload(
                new VerifiedPlaceC2S(reqId, hotbar, pos, itemId, blockId, targetState, flags)
        ));
        if (allowOptimisticPrediction) {
            OptimisticBlockPlacementTracker.get().predictSingle(mc, reqId, itemId, pos, targetState, now);
        }
        return true;
    }

    private boolean enqueueDirectMultiPlace(
            Minecraft mc,
            byte hotbar,
            String itemId,
            List<PlaceEntry> entries,
            List<WireBlockPos> positions,
            int totalExpectedDelta,
            boolean creative,
            long now,
            boolean allowOptimisticPrediction
    ) {
        int cost = entries.size();
        if (!ring.canEnqueue(1) || !canAffordActionCost(cost)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingMultiPlace(reqId, now, hotbar, positions, totalExpectedDelta);
        actionsDispatchedThisTick += cost;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.VerifiedMultiPlaceC2SPayload(
                new VerifiedMultiPlaceC2S(reqId, hotbar, itemId, entries)
        ));
        if (allowOptimisticPrediction) {
            OptimisticBlockPlacementTracker.get().predictBatch(mc, reqId, itemId, entries, now);
        }
        return true;
    }

    private boolean enqueueSwapAndMultiPlace(
            Minecraft mc,
            SlotRef source,
            byte hotbar,
            String itemId,
            List<PlaceEntry> entries,
            List<WireBlockPos> positions,
            int totalExpectedDelta,
            boolean creative,
            long now,
            boolean allowOptimisticPrediction
    ) {
        int cost = entries.size();
        if (!ring.canEnqueue(1) || !canAffordActionCost(cost)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingSwapAndMultiPlace(reqId, now, source, hotbar, positions, totalExpectedDelta);
        actionsDispatchedThisTick += cost;
        enqueueAndReplay(mc, action, creative);
        ClientPlayNetworking.send(new PrinterPayloads.SwapAndMultiPlaceC2SPayload(
                new SwapAndMultiPlaceC2S(reqId, source, hotbar, itemId, entries)
        ));
        if (allowOptimisticPrediction) {
            OptimisticBlockPlacementTracker.get().predictBatch(mc, reqId, itemId, entries, now);
        }
        return true;
    }

    private ReturnPrepResult prepareReturnFirstIfNeeded(
            Minecraft mc,
            int targetOuterSlot,
            @Nullable SlotRef plannedSource,
            boolean creative,
            long now
    ) {
        if (scheduleMode != ScheduleMode.RETURN_FIRST) {
            return ReturnPrepResult.NO_ACTION;
        }
        if (targetOuterSlot == toolHotbarSlot && toolHotbarSlot != printerHotbarSlot) {
            return ReturnPrepResult.NO_ACTION;
        }
        if (!ring.isEmpty() && ring.referencesOuterSlot(targetOuterSlot)) {
            return ReturnPrepResult.BLOCKED;
        }
        SlotRef returnTarget = optimisticSnapshot.resolveActiveReturnTargetForOuterSlot(targetOuterSlot);
        if (returnTarget == null && plannedSource != null) {
            returnTarget = optimisticSnapshot.resolvePreBorrowStashTargetForOuterSlot(targetOuterSlot, plannedSource);
        }
        if (returnTarget == null) {
            return ReturnPrepResult.NO_ACTION;
        }
        if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return ReturnPrepResult.BLOCKED;
        }
        enqueueReturnSwap(mc, targetOuterSlot, returnTarget, creative, now);
        return ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK;
    }

    private static boolean matchesSlotStack(
            @Nullable WireItemStack stack,
            String itemId,
            Predicate<WireItemStack> filter,
            int minCount
    ) {
        return stack != null
                && !stack.empty()
                && itemId.equals(stack.itemId())
                && stack.count() >= minCount
                && filter.test(stack);
    }

    private static @Nullable String resolveCreativePotionId(Predicate<WireItemStack> itemFilter) {
        return itemFilter == ItemPredicates.WATER_POTION ? "minecraft:water" : null;
    }

    private static boolean canCreativePickForFilter(String itemId, Predicate<WireItemStack> itemFilter) {
        String potionId = resolveCreativePotionId(itemFilter);
        List<WireItemStack> containerItems = ClientWireConverter.isShulkerBoxItemId(itemId)
                ? Collections.nCopies(PrinterConstants.SHULKER_SLOT_COUNT, WireItemStack.EMPTY)
                : null;
        WireItemStack candidate = new WireItemStack(false, itemId, 1, 0, potionId, false, containerItems);
        return itemFilter.test(candidate);
    }

    private ReturnPrepResult prepareHotbarForCreativePick(Minecraft mc, byte hotbar, long now) {
        if (scheduleMode == ScheduleMode.RETURN_FIRST) {
            ReturnPrepResult returnPrep = prepareReturnFirstIfNeeded(mc, hotbar, null, true, now);
            if (returnPrep != ReturnPrepResult.NO_ACTION) {
                return returnPrep;
            }
        }
        WireItemStack currentHotbar = optimisticSnapshot.getPlayerStack(hotbar);
        if (!currentHotbar.empty()
                && ClientWireConverter.isShulkerBoxItemId(currentHotbar.itemId())
                && !currentHotbar.isContainerEmpty()) {
            if (!ring.isEmpty() && ring.referencesOuterSlot(hotbar)) {
                return ReturnPrepResult.BLOCKED;
            }
            int emptyMain = optimisticSnapshot.findEmptyMainInventorySlot(hotbar);
            if (emptyMain < 0) {
                blockedHotbarShulkerSlot = hotbar;
                return ReturnPrepResult.BLOCKED;
            }
            if (!ring.canEnqueue(1) || !canAffordActionCost(1)) {
                return ReturnPrepResult.BLOCKED;
            }
            enqueueReturnSwap(mc, hotbar, SlotRef.playerSlot(emptyMain), true, now);
            return ReturnPrepResult.RETURN_ENQUEUED_WAIT_NEXT_TICK;
        }
        return ReturnPrepResult.NO_ACTION;
    }

    private boolean isHotbarHoldingNonEmptyShulker(int hotbarSlot) {
        WireItemStack current = optimisticSnapshot.getPlayerStack(hotbarSlot);
        return !current.empty()
                && ClientWireConverter.isShulkerBoxItemId(current.itemId())
                && !current.isContainerEmpty();
    }

    private boolean checkAndBlockHotbarShulkerBeforePrep(int hotbarSlot) {
        if (isHotbarHoldingNonEmptyShulker(hotbarSlot)) {
            blockedHotbarShulkerSlot = hotbarSlot;
            return true;
        }
        return false;
    }

    private boolean checkAndBlockHotbarShulkerBeforeSwap(int hotbarSlot, SlotRef source) {
        if (optimisticSnapshot.wouldSwapNestShulker(source, SlotRef.playerSlot(hotbarSlot))) {
            blockedHotbarShulkerSlot = hotbarSlot;
            return true;
        }
        return false;
    }

    private void enqueueCreativePick(
            Minecraft mc,
            byte hotbar,
            String itemId,
            @Nullable String potionId,
            long now
    ) {
        if (ClientWireConverter.isShulkerBoxItemId(itemId)) {
            creativePickedShulkerSlot = hotbar;
        } else if (creativePickedShulkerSlot == hotbar) {
            creativePickedShulkerSlot = -1;
        }
        int reqId = nextRequestId();
        PendingAction action = new PendingAction.PendingCreativePick(reqId, now, hotbar, itemId, 1, potionId);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, action, true);
        ClientPlayNetworking.send(new PrinterPayloads.CreativePickItemC2SPayload(
                new CreativePickItemC2S(reqId, hotbar, itemId, 1, potionId)
        ));
    }

    private void enqueueReturnSwap(
            Minecraft mc,
            int targetOuterSlot,
            SlotRef returnTarget,
            boolean creative,
            long now
    ) {
        int swapId = nextRequestId();
        SlotRef outerRef = SlotRef.playerSlot(targetOuterSlot);
        PendingAction returnSwap = new PendingAction.PendingSwap(swapId, now, outerRef, returnTarget);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, returnSwap, creative);
        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(
                new SwapItemC2S(swapId, outerRef, returnTarget)
        ));
    }

    public synchronized void onVerifiedPlace(Minecraft mc, VerifiedPlaceS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingPlace pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        if (resp.status() != PlaceStatus.SUCCESS) {
            if (resp.status() == PlaceStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            } else if (resp.status() != PlaceStatus.INSUFFICIENT_ITEMS) {
                markCooldown(pending.pos());
            }
            if (resp.status() == PlaceStatus.UNKNOWN_BLOCK) {
                PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedBlock(pending.blockId());
            } else if (resp.status() == PlaceStatus.UNKNOWN_ITEM) {
                PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedItem(pending.itemId());
            }
        }
        boolean creative = mc.player != null && mc.player.hasInfiniteMaterials();
        boolean fastPath = false;
        OptimisticBlockPlacementTracker.get().completeSingle(mc, resp.requestId(), resp.status() == PlaceStatus.SUCCESS);
        if (resp.status() == PlaceStatus.SUCCESS) {
            pending.applyOptimistic(confirmedSnapshot, creative);
            fastPath = confirmedSnapshot.getPlayerStack(pending.targetOuterSlot()).equals(resp.afterHotbarStack());
        }
        if (!fastPath) {
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.targetOuterSlot(), resp.afterHotbarStack());
        }
        afterReconcile(mc, List.of(pending.targetOuterSlot()), fastPath);
    }

    public synchronized void onVerifiedMultiPlace(Minecraft mc, VerifiedMultiPlaceS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingMultiPlace pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        long mask = resp.successMask();
        byte[] failReasons = resp.perEntryFailReasons();
        OptimisticBlockPlacementTracker.get().completeMask(mc, resp.requestId(), mask);
        List<WireBlockPos> positions = pending.positions();
        boolean allSucceeded = true;
        boolean hitRateLimit = false;
        for (int i = 0; i < positions.size() && i < 64; i++) {
            if ((mask & (1L << i)) == 0L) {
                allSucceeded = false;
                byte reason = (failReasons != null && i < failReasons.length)
                        ? failReasons[i]
                        : PlaceStatus.INVALID_STATE.wireId();
                if (reason == PlaceStatus.RATE_LIMITED.wireId()) {
                    hitRateLimit = true;
                } else if (reason != PlaceStatus.INSUFFICIENT_ITEMS.wireId()) {
                    markCooldown(positions.get(i));
                }
            }
        }
        if (hitRateLimit) {
            onRateLimitedFeedback();
        }
        boolean creative = mc.player != null && mc.player.hasInfiniteMaterials();
        boolean fastPath = false;
        if (allSucceeded) {
            pending.applyOptimistic(confirmedSnapshot, creative);
            fastPath = confirmedSnapshot.getPlayerStack(pending.hotbarSlot()).equals(resp.afterHotbarStack());
        }
        if (!fastPath) {
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.hotbarSlot(), resp.afterHotbarStack());
        }
        afterReconcile(mc, List.of((int) pending.hotbarSlot()), fastPath);
    }

    public synchronized void onSwapItem(Minecraft mc, SwapItemS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingSwap pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        boolean fastPath = false;
        if (resp.status() == SwapStatus.SUCCESS) {
            confirmedSnapshot.applySwap(pending.slotA(), pending.slotB());
            fastPath = confirmedSnapshot.getStack(pending.slotA()).equals(resp.afterA())
                    && confirmedSnapshot.getStack(pending.slotB()).equals(resp.afterB());
        } else {
            if (resp.status() == SwapStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            }
            if (state == SchedulerState.DRAINING_FOR_DISABLE && pendingReturnOnDisable) {
                if (resp.status() == SwapStatus.RATE_LIMITED
                        && disableReturnRateLimitRetries < MAX_DISABLE_RATE_LIMIT_RETRIES) {
                    disableReturnRateLimitRetries++;
                    disableReturnRetryDelayTicks = 1;
                } else {
                    pendingReturnOnDisable = false;
                }
            }
        }
        if (!fastPath) {
            reconcileSlotRef(pending.slotA(), resp.afterA());
            reconcileSlotRef(pending.slotB(), resp.afterB());
        }
        afterReconcile(mc, List.of(pending.slotA().outerSlot(), pending.slotB().outerSlot()), fastPath);
    }

    public synchronized void onMergeItem(Minecraft mc, MergeItemS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingMerge pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        boolean fastPath = false;
        if (resp.status() == MergeStatus.SUCCESS) {
            confirmedSnapshot.applyMerge(pending.slotA(), pending.slotB(), pending.maxStackSize());
            fastPath = confirmedSnapshot.getStack(pending.slotA()).equals(resp.afterA())
                    && confirmedSnapshot.getStack(pending.slotB()).equals(resp.afterB());
        } else if (resp.status() == MergeStatus.RATE_LIMITED) {
            onRateLimitedFeedback();
        } else {
            markMergePairCooldown(pending.slotA(), pending.slotB());
        }
        if (!fastPath) {
            reconcileSlotRef(pending.slotA(), resp.afterA());
            reconcileSlotRef(pending.slotB(), resp.afterB());
        }
        afterReconcile(mc, List.of(pending.slotA().outerSlot(), pending.slotB().outerSlot()), fastPath);
    }

    public synchronized void onSwapAndPlace(Minecraft mc, SwapAndPlaceS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingSwapAndPlace pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        boolean creative = mc.player != null && mc.player.hasInfiniteMaterials();
        boolean fullSuccess = resp.swapStatus() == SwapStatus.SUCCESS && resp.placeStatus() == PlaceStatus.SUCCESS;
        if (resp.swapStatus() == SwapStatus.RATE_LIMITED || resp.placeStatus() == PlaceStatus.RATE_LIMITED) {
            onRateLimitedFeedback();
        } else if (resp.placeStatus() != PlaceStatus.SUCCESS) {
            if (resp.placeStatus() != PlaceStatus.INSUFFICIENT_ITEMS) {
                markCooldown(pending.pos());
            }
            if (resp.placeStatus() == PlaceStatus.UNKNOWN_BLOCK) {
                PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedBlock(pending.blockId());
            } else if (resp.placeStatus() == PlaceStatus.UNKNOWN_ITEM) {
                PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedItem(pending.itemId());
            }
        }
        OptimisticBlockPlacementTracker.get().completeSingle(mc, resp.requestId(), fullSuccess);
        boolean fastPath = false;
        if (fullSuccess) {
            pending.applyOptimistic(confirmedSnapshot, creative);
            fastPath = confirmedSnapshot.getStack(pending.sourceSlot()).equals(resp.afterSource())
                    && confirmedSnapshot.getPlayerStack(pending.targetOuterSlot()).equals(resp.afterHotbar());
        } else if (resp.swapStatus() == SwapStatus.SUCCESS) {
            confirmedSnapshot.applySwap(pending.sourceSlot(), SlotRef.playerSlot(pending.targetOuterSlot()));
        }
        if (!fastPath) {
            reconcileSlotRef(pending.sourceSlot(), resp.afterSource());
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.targetOuterSlot(), resp.afterHotbar());
        }
        afterReconcile(mc, List.of(pending.sourceSlot().outerSlot(), pending.targetOuterSlot()), fastPath);
    }

    public synchronized void onSwapAndMultiPlace(Minecraft mc, SwapAndMultiPlaceS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingSwapAndMultiPlace pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        long mask = resp.successMask();
        OptimisticBlockPlacementTracker.get().completeMask(
                mc,
                resp.requestId(),
                resp.swapStatus() == SwapStatus.SUCCESS ? mask : 0L
        );
        List<WireBlockPos> positions = pending.positions();
        boolean allSucceeded = resp.swapStatus() == SwapStatus.SUCCESS;
        if (resp.swapStatus() == SwapStatus.RATE_LIMITED) {
            onRateLimitedFeedback();
        } else {
            for (int i = 0; i < positions.size() && i < 64; i++) {
                if ((mask & (1L << i)) == 0L) {
                    allSucceeded = false;
                    markCooldown(positions.get(i));
                }
            }
        }
        boolean creative = mc.player != null && mc.player.hasInfiniteMaterials();
        boolean fastPath = false;
        if (allSucceeded) {
            pending.applyOptimistic(confirmedSnapshot, creative);
            fastPath = confirmedSnapshot.getStack(pending.sourceSlot()).equals(resp.afterSource())
                    && confirmedSnapshot.getPlayerStack(pending.hotbarSlot()).equals(resp.afterHotbar());
        } else if (resp.swapStatus() == SwapStatus.SUCCESS) {
            confirmedSnapshot.applySwap(pending.sourceSlot(), SlotRef.playerSlot(pending.hotbarSlot()));
        }
        if (!fastPath) {
            reconcileSlotRef(pending.sourceSlot(), resp.afterSource());
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.hotbarSlot(), resp.afterHotbar());
        }
        afterReconcile(mc, List.of(pending.sourceSlot().outerSlot(), (int) pending.hotbarSlot()), fastPath);
    }

    public synchronized void onVerifiedInteract(Minecraft mc, VerifiedInteractS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingInteract pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        if (resp.status() == InteractStatus.RATE_LIMITED) {
            onRateLimitedFeedback();
        } else if (resp.status() != InteractStatus.SUCCESS) {
            markCooldown(pending.pos());
        }
        int targetOuter = pending.hand() == WireHand.OFF_HAND ? PrinterConstants.OFFHAND_SLOT : pending.hotbarSlot();
        boolean creative = mc.player != null && mc.player.hasInfiniteMaterials();
        boolean fastPath = false;
        if (resp.status() == InteractStatus.SUCCESS) {
            pending.applyOptimistic(confirmedSnapshot, creative);
            fastPath = confirmedSnapshot.getPlayerStack(targetOuter).equals(resp.afterHandStack());
        }
        if (!fastPath) {
            confirmedSnapshot.reconcileOuterSlotAuthoritative(targetOuter, resp.afterHandStack());
        }
        afterReconcile(mc, List.of(targetOuter), fastPath);
    }

    public synchronized void onVerifiedInstantBreak(Minecraft mc, VerifiedInstantBreakS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingInstantBreak pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        if (resp.status() == BreakStatus.RATE_LIMITED) {
            onRateLimitedFeedback();
        } else if (resp.status() != BreakStatus.SUCCESS) {
            markCooldown(pending.pos());
        }
        boolean creative = mc.player != null && mc.player.hasInfiniteMaterials();
        boolean fastPath = false;
        if (resp.status() == BreakStatus.SUCCESS) {
            pending.applyOptimistic(confirmedSnapshot, creative);
            fastPath = confirmedSnapshot.getPlayerStack(pending.hotbarSlot()).equals(resp.afterHotbarStack());
        }
        if (!fastPath) {
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.hotbarSlot(), resp.afterHotbarStack());
        }
        afterReconcile(mc, List.of((int) pending.hotbarSlot()), fastPath);
    }

    public synchronized void onVerifiedMultiInstantBreak(Minecraft mc, VerifiedMultiInstantBreakS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingMultiInstantBreak pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        long mask = resp.successMask();
        byte[] failReasons = resp.perEntryFailReasons();
        List<WireBlockPos> positions = pending.positions();
        boolean allSucceeded = true;
        boolean hitRateLimit = false;
        for (int i = 0; i < positions.size() && i < 64; i++) {
            if ((mask & (1L << i)) == 0L) {
                allSucceeded = false;
                byte reason = (failReasons != null && i < failReasons.length)
                        ? failReasons[i]
                        : BreakStatus.INVALID_STATE.wireId();
                if (reason == BreakStatus.RATE_LIMITED.wireId()) {
                    hitRateLimit = true;
                } else {
                    markCooldown(positions.get(i));
                }
            }
        }
        if (hitRateLimit) {
            onRateLimitedFeedback();
        }
        boolean creative = mc.player != null && mc.player.hasInfiniteMaterials();
        boolean fastPath = false;
        if (allSucceeded) {
            pending.applyOptimistic(confirmedSnapshot, creative);
            fastPath = confirmedSnapshot.getPlayerStack(pending.hotbarSlot()).equals(resp.afterHotbarStack());
        }
        if (!fastPath) {
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.hotbarSlot(), resp.afterHotbarStack());
        }
        afterReconcile(mc, List.of((int) pending.hotbarSlot()), fastPath);
    }

    public synchronized void onCreativePickItem(Minecraft mc, CreativePickItemS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingCreativePick pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        if (resp.status() == CreativePickItemStatus.UNKNOWN_ITEM) {
            PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedItem(pending.itemId());
        }
        if (resp.status() != CreativePickItemStatus.SUCCESS && creativePickedShulkerSlot == pending.hotbarSlot()) {
            creativePickedShulkerSlot = -1;
        }
        boolean fastPath = false;
        if (resp.status() == CreativePickItemStatus.SUCCESS) {
            pending.applyOptimistic(confirmedSnapshot, true);
            fastPath = confirmedSnapshot.getPlayerStack(pending.hotbarSlot()).equals(resp.afterHotbarStack());
        }
        if (!fastPath) {
            confirmedSnapshot.updateOuterSlotAuthoritative(pending.hotbarSlot(), resp.afterHotbarStack());
        }
        afterReconcile(mc, List.of((int) pending.hotbarSlot()), fastPath);
    }

    public synchronized void onAtomicActionSequence(Minecraft mc, AtomicActionSequenceS2C resp) {
        PendingAction head = expectHead(mc, resp.requestId());
        if (!(head instanceof PendingAction.PendingAtomicSequence pending)) {
            if (head != null) {
                handleUnexpectedResponse(mc, resp.requestId(), head.requestId());
            }
            return;
        }
        Set<Integer> touchedOuterSlots = new HashSet<>();
        List<PendingAction> steps = pending.steps();
        List<AtomicActionResult> results = resp.results();
        int count = Math.min(steps.size(), results.size());
        for (int i = 0; i < count; i++) {
            reconcileAtomicStep(mc, steps.get(i), results.get(i), touchedOuterSlots);
        }
        afterReconcile(mc, new ArrayList<>(touchedOuterSlots));
    }

    private void reconcileAtomicStep(
            Minecraft mc,
            PendingAction step,
            AtomicActionResult result,
            Set<Integer> touchedOuterSlots
    ) {
        if (result instanceof AtomicActionResult.Place placeRes && step instanceof PendingAction.PendingPlace pending) {
            var r = placeRes.response();
            if (r.status() == PlaceStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            } else if (r.status() != PlaceStatus.SUCCESS) {
                if (r.status() != PlaceStatus.INSUFFICIENT_ITEMS) {
                    markCooldown(pending.pos());
                }
                if (r.status() == PlaceStatus.UNKNOWN_BLOCK) {
                    PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedBlock(pending.blockId());
                } else if (r.status() == PlaceStatus.UNKNOWN_ITEM) {
                    PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedItem(pending.itemId());
                }
            }
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.targetOuterSlot(), r.afterHotbarStack());
            touchedOuterSlots.add(pending.targetOuterSlot());
        } else if (result instanceof AtomicActionResult.MultiPlace multiRes && step instanceof PendingAction.PendingMultiPlace pending) {
            var r = multiRes.response();
            long mask = r.successMask();
            byte[] failReasons = r.perEntryFailReasons();
            List<WireBlockPos> positions = pending.positions();
            boolean hitRateLimit = false;
            for (int i = 0; i < positions.size() && i < 64; i++) {
                if ((mask & (1L << i)) == 0L) {
                    byte reason = (failReasons != null && i < failReasons.length)
                            ? failReasons[i]
                            : PlaceStatus.INVALID_STATE.wireId();
                    if (reason == PlaceStatus.RATE_LIMITED.wireId()) {
                        hitRateLimit = true;
                    } else if (reason != PlaceStatus.INSUFFICIENT_ITEMS.wireId()) {
                        markCooldown(positions.get(i));
                    }
                }
            }
            if (hitRateLimit) {
                onRateLimitedFeedback();
            }
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.hotbarSlot(), r.afterHotbarStack());
            touchedOuterSlots.add((int) pending.hotbarSlot());
        } else if (result instanceof AtomicActionResult.Swap swapRes && step instanceof PendingAction.PendingSwap pending) {
            var r = swapRes.response();
            if (r.status() == SwapStatus.SUCCESS) {
                confirmedSnapshot.applySwap(pending.slotA(), pending.slotB());
            } else if (r.status() == SwapStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            }
            reconcileSlotRef(pending.slotA(), r.afterA());
            reconcileSlotRef(pending.slotB(), r.afterB());
            touchedOuterSlots.add(pending.slotA().outerSlot());
            touchedOuterSlots.add(pending.slotB().outerSlot());
        } else if (result instanceof AtomicActionResult.SwapAndPlace spRes && step instanceof PendingAction.PendingSwapAndPlace pending) {
            var r = spRes.response();
            if (r.swapStatus() == SwapStatus.SUCCESS) {
                confirmedSnapshot.applySwap(pending.sourceSlot(), SlotRef.playerSlot(pending.targetOuterSlot()));
            }
            if (r.swapStatus() == SwapStatus.RATE_LIMITED || r.placeStatus() == PlaceStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            } else if (r.placeStatus() != PlaceStatus.SUCCESS && r.placeStatus() != PlaceStatus.INSUFFICIENT_ITEMS) {
                markCooldown(pending.pos());
            }
            reconcileSlotRef(pending.sourceSlot(), r.afterSource());
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.targetOuterSlot(), r.afterHotbar());
            touchedOuterSlots.add(pending.sourceSlot().outerSlot());
            touchedOuterSlots.add(pending.targetOuterSlot());
        } else if (result instanceof AtomicActionResult.SwapAndMultiPlace smRes && step instanceof PendingAction.PendingSwapAndMultiPlace pending) {
            var r = smRes.response();
            if (r.swapStatus() == SwapStatus.SUCCESS) {
                confirmedSnapshot.applySwap(pending.sourceSlot(), SlotRef.playerSlot(pending.hotbarSlot()));
            }
            long mask = r.successMask();
            OptimisticBlockPlacementTracker.get().completeMask(
                    mc,
                    r.requestId(),
                    r.swapStatus() == SwapStatus.SUCCESS ? mask : 0L
            );
            if (r.swapStatus() == SwapStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            } else {
                List<WireBlockPos> positions = pending.positions();
                for (int i = 0; i < positions.size() && i < 64; i++) {
                    if ((mask & (1L << i)) == 0L) {
                        markCooldown(positions.get(i));
                    }
                }
            }
            reconcileSlotRef(pending.sourceSlot(), r.afterSource());
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.hotbarSlot(), r.afterHotbar());
            touchedOuterSlots.add(pending.sourceSlot().outerSlot());
            touchedOuterSlots.add((int) pending.hotbarSlot());
        } else if (result instanceof AtomicActionResult.Interact interactRes && step instanceof PendingAction.PendingInteract pending) {
            var r = interactRes.response();
            if (r.status() == InteractStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            } else if (r.status() != InteractStatus.SUCCESS) {
                markCooldown(pending.pos());
            }
            int targetOuter = pending.hand() == WireHand.OFF_HAND ? PrinterConstants.OFFHAND_SLOT : pending.hotbarSlot();
            confirmedSnapshot.reconcileOuterSlotAuthoritative(targetOuter, r.afterHandStack());
            touchedOuterSlots.add(targetOuter);
        } else if (result instanceof AtomicActionResult.InstantBreak breakRes && step instanceof PendingAction.PendingInstantBreak pending) {
            var r = breakRes.response();
            if (r.status() == BreakStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            } else if (r.status() != BreakStatus.SUCCESS) {
                markCooldown(pending.pos());
            }
            confirmedSnapshot.reconcileOuterSlotAuthoritative(pending.hotbarSlot(), r.afterHotbarStack());
            touchedOuterSlots.add((int) pending.hotbarSlot());
        } else if (result instanceof AtomicActionResult.CreativePick pickRes && step instanceof PendingAction.PendingCreativePick pending) {
            var r = pickRes.response();
            if (r.status() == CreativePickItemStatus.UNKNOWN_ITEM) {
                PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedItem(pending.itemId());
            }
            confirmedSnapshot.updateOuterSlotAuthoritative(pending.hotbarSlot(), r.afterHotbarStack());
            touchedOuterSlots.add((int) pending.hotbarSlot());
        } else if (result instanceof AtomicActionResult.Merge mergeRes && step instanceof PendingAction.PendingMerge pending) {
            var r = mergeRes.response();
            if (r.status() == MergeStatus.SUCCESS) {
                confirmedSnapshot.applyMerge(pending.slotA(), pending.slotB(), pending.maxStackSize());
            } else if (r.status() == MergeStatus.RATE_LIMITED) {
                onRateLimitedFeedback();
            } else {
                markMergePairCooldown(pending.slotA(), pending.slotB());
            }
            reconcileSlotRef(pending.slotA(), r.afterA());
            reconcileSlotRef(pending.slotB(), r.afterB());
            touchedOuterSlots.add(pending.slotA().outerSlot());
            touchedOuterSlots.add(pending.slotB().outerSlot());
        }
    }

    public synchronized void onServerContainerSetSlot(Minecraft mc, ClientboundContainerSetSlotPacket packet) {
        if (state == SchedulerState.IDLE || mc.player == null || packet.getContainerId() != 0) {
            return;
        }
        int outerSlot = ClientWireConverter.menuSlotToInventoryOuterSlot(packet.getSlot());
        if (!SlotRef.isValidOuterSlot(outerSlot)) {
            return;
        }
        handleServerOuterSlotPacket(mc, outerSlot, packet.getItem());
    }

    public synchronized void onServerSetPlayerInventory(Minecraft mc, ClientboundSetPlayerInventoryPacket packet) {
        if (state == SchedulerState.IDLE || mc.player == null) {
            return;
        }
        int outerSlot = packet.slot();
        if (!SlotRef.isValidOuterSlot(outerSlot)) {
            return;
        }
        handleServerOuterSlotPacket(mc, outerSlot, packet.contents());
    }

    public synchronized void onServerContainerContent(Minecraft mc, ClientboundContainerSetContentPacket packet) {
        if (state == SchedulerState.IDLE || mc.player == null || packet.containerId() != 0) {
            return;
        }
        if (state == SchedulerState.DRAINING_FOR_DISABLE) {
            return;
        }
        if (ring.isEmpty() && mc.player.containerMenu == mc.player.inventoryMenu && !mc.player.isUsingItem()) {
            creativePickedShulkerSlot = -1;
            if (fullRebuildAfterResync) {
                fullRebuildAfterResync = false;
                itemSlotCache.clear();
                rebuildSnapshotsFromPlayer(mc.player);
            } else {
                reconcileSnapshotsFromPlayer(mc.player);
            }
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
            if (state == SchedulerState.WAITING_EXTERNAL_END) {
                state = SchedulerState.ACTIVE;
            }
            return;
        }
        creativePickedShulkerSlot = -1;
        beginDrainForResync(mc, false, null);
    }

    private void handleServerOuterSlotPacket(Minecraft mc, int outerSlot, ItemStack nativeStack) {
        WireItemStack wire = ClientWireConverter.toWireItemStack(nativeStack, true);
        if (outerSlot == creativePickedShulkerSlot
                && (ring.isEmpty()
                || !ClientWireConverter.isShulkerBoxItemId(wire.itemId())
                || !wire.isContainerEmpty())) {
            creativePickedShulkerSlot = -1;
        }
        if (state == SchedulerState.DRAINING_FOR_DISABLE) {
            if (!ring.isEmpty() && ring.referencesOuterSlot(outerSlot)) {
                syncDisplayOuterSlots(mc, List.of(outerSlot));
                return;
            }
            if (ring.isEmpty()) {
                if (!wire.equals(confirmedSnapshot.getPlayerStack(outerSlot))) {
                    confirmedSnapshot.reconcileOuterSlotAuthoritative(outerSlot, wire);
                    recomputeOptimistic(mc.player.hasInfiniteMaterials());
                }
            }
            return;
        }
        if (state == SchedulerState.ACTIVE
                && mc.player.containerMenu == mc.player.inventoryMenu
                && !mc.player.isUsingItem()) {
            if (!ring.isEmpty() && ring.referencesOuterSlot(outerSlot)) {
                if (matchesExpectedInFlightOuterSlot(outerSlot, wire, mc.player.hasInfiniteMaterials())) {
                    syncDisplayOuterSlots(mc, List.of(outerSlot));
                } else {
                    beginDrainForResync(mc, true, null);
                }
                return;
            }
            if (wire.equals(confirmedSnapshot.getPlayerStack(outerSlot))) {
                return;
            }
            confirmedSnapshot.reconcileOuterSlotAuthoritative(outerSlot, wire);
            recomputeOptimistic(mc.player.hasInfiniteMaterials());
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
            return;
        }
        if (state == SchedulerState.DRAINING_FOR_RESYNC || state == SchedulerState.WAITING_EXTERNAL_END) {
            this.resyncAfterExternalEnd = true;
            return;
        }
        beginDrainForResync(mc, true, null);
    }

    private boolean matchesExpectedInFlightOuterSlot(int outerSlot, WireItemStack actual, boolean creativeMode) {
        Set<Integer> touchedInnerSlots = Set.of();
        Set<String> candidateItemIds = Set.of();
        if (hasShulkerOrSwapTouchInFlight(outerSlot)) {
            InventorySnapshot collectReplay = confirmedSnapshot.deepCopy();
            touchedInnerSlots = new HashSet<>();
            candidateItemIds = new HashSet<>();
            final Set<Integer> innerRef = touchedInnerSlots;
            final Set<String> idRef = candidateItemIds;
            ring.forEachInOrder(action -> {
                collectTouchedShulkerDetails(collectReplay, action, outerSlot, innerRef, idRef);
                action.applyOptimistic(collectReplay, creativeMode);
            });
        }

        if (matchesSimulatedOuterStack(actual, confirmedSnapshot.getPlayerStack(outerSlot), false, touchedInnerSlots, candidateItemIds)) {
            return true;
        }
        final Set<Integer> finalTouchedInner = touchedInnerSlots;
        final Set<String> finalCandidateIds = candidateItemIds;
        final boolean[] matched = {false};
        InventorySnapshot replay = confirmedSnapshot.deepCopy();
        ring.forEachInOrder(action -> {
            if (matched[0]) {
                return;
            }
            if (action instanceof PendingAction.PendingSwapAndPlace swapPlace && action.touchesOuterSlot(outerSlot)) {
                replay.applySwap(swapPlace.sourceSlot(), SlotRef.playerSlot(swapPlace.targetOuterSlot()));
                if (matchesSimulatedOuterStack(actual, replay.getPlayerStack(outerSlot), false, finalTouchedInner, finalCandidateIds)) {
                    matched[0] = true;
                    return;
                }
                replay.applyDecrement(swapPlace.targetOuterSlot(), swapPlace.expectedDelta(), creativeMode);
                if (matchesSimulatedOuterStack(actual, replay.getPlayerStack(outerSlot), true, finalTouchedInner, finalCandidateIds)) {
                    matched[0] = true;
                }
                return;
            }
            if (action instanceof PendingAction.PendingSwapAndMultiPlace swapMulti && action.touchesOuterSlot(outerSlot)) {
                replay.applySwap(swapMulti.sourceSlot(), SlotRef.playerSlot(swapMulti.hotbarSlot()));
                if (matchesSimulatedOuterStack(actual, replay.getPlayerStack(outerSlot), false, finalTouchedInner, finalCandidateIds)) {
                    matched[0] = true;
                    return;
                }
                replay.applyDecrement(swapMulti.hotbarSlot(), swapMulti.totalExpectedDelta(), creativeMode);
                if (matchesSimulatedOuterStack(actual, replay.getPlayerStack(outerSlot), true, finalTouchedInner, finalCandidateIds)) {
                    matched[0] = true;
                }
                return;
            }
            action.applyOptimistic(replay, creativeMode);
            boolean allowRelaxed = action.touchesOuterSlot(outerSlot)
                    && !(action instanceof PendingAction.PendingSwap)
                    && !(action instanceof PendingAction.PendingMerge);
            if (matchesSimulatedOuterStack(actual, replay.getPlayerStack(outerSlot), allowRelaxed, finalTouchedInner, finalCandidateIds)) {
                matched[0] = true;
            }
        });
        return matched[0];
    }

    private boolean hasShulkerOrSwapTouchInFlight(int outerSlot) {
        final boolean[] needed = {false};
        ring.forEachInOrder(action -> {
            if (!needed[0] && actionNeedsShulkerDetailCollection(action, outerSlot)) {
                needed[0] = true;
            }
        });
        return needed[0];
    }

    private static boolean actionNeedsShulkerDetailCollection(PendingAction action, int outerSlot) {
        if (!action.touchesOuterSlot(outerSlot)) {
            return false;
        }
        return switch (action) {
            case PendingAction.PendingSwap ignored -> true;
            case PendingAction.PendingMerge ignored -> true;
            case PendingAction.PendingSwapAndPlace ignored -> true;
            case PendingAction.PendingSwapAndMultiPlace ignored -> true;
            case PendingAction.PendingAtomicSequence seq -> {
                for (PendingAction step : seq.steps()) {
                    if (actionNeedsShulkerDetailCollection(step, outerSlot)) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    private static void collectTouchedShulkerDetails(
            InventorySnapshot baseline,
            PendingAction action,
            int outerSlot,
            Set<Integer> touchedInnerSlots,
            Set<String> candidateItemIds
    ) {
        if (!action.touchesOuterSlot(outerSlot)) {
            return;
        }
        switch (action) {
            case PendingAction.PendingSwap s -> {
                recordShulkerTouch(baseline, s.slotA(), s.slotB(), outerSlot, touchedInnerSlots, candidateItemIds);
                recordShulkerTouch(baseline, s.slotB(), s.slotA(), outerSlot, touchedInnerSlots, candidateItemIds);
            }
            case PendingAction.PendingMerge m -> {
                recordShulkerTouch(baseline, m.slotA(), m.slotB(), outerSlot, touchedInnerSlots, candidateItemIds);
                recordShulkerTouch(baseline, m.slotB(), m.slotA(), outerSlot, touchedInnerSlots, candidateItemIds);
            }
            case PendingAction.PendingSwapAndPlace sp ->
                    recordShulkerTouch(baseline, sp.sourceSlot(), SlotRef.playerSlot(sp.targetOuterSlot()), outerSlot, touchedInnerSlots, candidateItemIds);
            case PendingAction.PendingSwapAndMultiPlace sm ->
                    recordShulkerTouch(baseline, sm.sourceSlot(), SlotRef.playerSlot(sm.hotbarSlot()), outerSlot, touchedInnerSlots, candidateItemIds);
                        case PendingAction.PendingAtomicSequence seq -> {
                for (PendingAction step : seq.steps()) {
                    collectTouchedShulkerDetails(baseline, step, outerSlot, touchedInnerSlots, candidateItemIds);
                }
            }
            default -> {
            }
        }
    }

    private static void recordShulkerTouch(
            InventorySnapshot baseline,
            SlotRef maybeShulkerRef,
            SlotRef peerRef,
            int outerSlot,
            Set<Integer> touchedInnerSlots,
            Set<String> candidateItemIds
    ) {
        if (maybeShulkerRef.outerSlot() == outerSlot) {
            if (maybeShulkerRef.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
                touchedInnerSlots.add(maybeShulkerRef.innerSlot());
            }
            WireItemStack self = baseline.getStack(maybeShulkerRef);
            if (!self.empty()) {
                candidateItemIds.add(self.itemId());
            }
            WireItemStack peer = baseline.getStack(peerRef);
            if (!peer.empty()) {
                candidateItemIds.add(peer.itemId());
            }
        }
    }

    private static boolean matchesSimulatedOuterStack(
            WireItemStack actual,
            WireItemStack expected,
            boolean allowRelaxedConsumption,
            Set<Integer> touchedInnerSlots,
            Set<String> candidateItemIds
    ) {
        if (actual.equals(expected)) {
            return true;
        }
        if (ClientWireConverter.isShulkerBoxItemId(expected.itemId())) {
            if (actual.empty()
                    || !actual.itemId().equals(expected.itemId())
                    || actual.count() != expected.count()
                    || actual.containerItems() == null
                    || expected.containerItems() == null) {
                return false;
            }
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                WireItemStack actInner = actual.containerItems().get(i);
                WireItemStack expInner = expected.containerItems().get(i);
                if (!touchedInnerSlots.contains(i)) {
                    if (!actInner.equals(expInner)) {
                        return false;
                    }
                } else {
                    boolean ok = actInner.equals(expInner)
                            || actInner.empty()
                            || (!expInner.empty() && actInner.itemId().equals(expInner.itemId()))
                            || candidateItemIds.contains(actInner.itemId());
                    if (!ok) {
                        return false;
                    }
                }
            }
            return true;
        }
        if (!allowRelaxedConsumption) {
            return false;
        }
        if (actual.empty()) {
            return true;
        }
        if (expected.empty()) {
            return !actual.empty() && candidateItemIds.contains(actual.itemId());
        }
        if (actual.itemId().equals(expected.itemId())) {
            return true;
        }
        if (expected.itemId().endsWith("_bucket") && "minecraft:bucket".equals(actual.itemId())) {
            return true;
        }
        return "minecraft:potion".equals(expected.itemId()) && "minecraft:glass_bottle".equals(actual.itemId());
    }

    public synchronized void onLocalContainerClickPre(Minecraft mc, int containerId, int slotNum, Player player) {
        if (state == SchedulerState.IDLE || mc.player == null || player != mc.player) {
            return;
        }
        creativePickedShulkerSlot = -1;
        if (containerId != 0 || mc.player.containerMenu != mc.player.inventoryMenu || !ring.isEmpty()) {
            beginDrainForResync(mc, true, null);
        }
    }

    public synchronized void onLocalContainerClickPost(Minecraft mc, int containerId, int slotNum, Player player) {
        if (state == SchedulerState.IDLE || mc.player == null || player != mc.player) {
            return;
        }
        creativePickedShulkerSlot = -1;
        if (containerId != 0 || mc.player.containerMenu != mc.player.inventoryMenu) {
            if (state != SchedulerState.DRAINING_FOR_DISABLE) {
                beginDrainForResync(mc, true, null);
            }
            return;
        }
        if (ring.isEmpty() && state == SchedulerState.ACTIVE) {
            reconcileSnapshotsFromPlayer(mc.player);
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
            return;
        }
        if (state != SchedulerState.DRAINING_FOR_DISABLE && !ring.isEmpty()) {
            beginDrainForResync(mc, true, null);
        }
    }

    public synchronized void onLocalCreativeModeItemAdd(Minecraft mc, ItemStack clicked, int menuSlot) {
        if (state == SchedulerState.IDLE || mc.player == null || !mc.player.hasInfiniteMaterials()) {
            return;
        }
        creativePickedShulkerSlot = -1;
        var conn = mc.getConnection();
        if (clicked != null && !clicked.isEmpty()
                && (conn == null || !conn.isFeatureEnabled(clicked.getItem().requiredFeatures()))) {
            return;
        }
        int outerSlot = ClientWireConverter.menuSlotToInventoryOuterSlot(menuSlot);
        if (!SlotRef.isValidOuterSlot(outerSlot)) {
            return;
        }
        WireItemStack wire = ClientWireConverter.toWireItemStack(clicked == null ? ItemStack.EMPTY : clicked, true);
        if (state == SchedulerState.ACTIVE
                && mc.player.containerMenu == mc.player.inventoryMenu
                && !mc.player.isUsingItem()) {
            if (!ring.isEmpty() && ring.referencesOuterSlot(outerSlot)) {
                beginDrainForResync(mc, true, null);
                return;
            }
            confirmedSnapshot.updateOuterSlotAuthoritative(outerSlot, wire);
            recomputeOptimistic(true);
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
            return;
        }
        if (state == SchedulerState.DRAINING_FOR_DISABLE) {
            if (ring.isEmpty()) {
                confirmedSnapshot.updateOuterSlotAuthoritative(outerSlot, wire);
                recomputeOptimistic(true);
            }
            return;
        }
        this.resyncAfterExternalEnd = true;
        if (state == SchedulerState.ACTIVE) {
            beginDrainForResync(mc, true, null);
        }
    }

    public synchronized void onLocalPickItem(Minecraft mc) {
        creativePickedShulkerSlot = -1;
        if (state == SchedulerState.ACTIVE && mc.player != null && !ring.isEmpty()) {
            beginDrainForResync(mc, true, null);
        }
    }

    public synchronized void onClientQuickShulkerBundle(Player player, List<Integer> affectedOuterSlots) {
        if (state == SchedulerState.IDLE || player == null) {
            return;
        }
        creativePickedShulkerSlot = -1;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != player) {
            return;
        }
        boolean conflictsWithRing = false;
        for (int outer : affectedOuterSlots) {
            if (SlotRef.isValidOuterSlot(outer) && ring.referencesOuterSlot(outer)) {
                conflictsWithRing = true;
                break;
            }
        }
        if (!conflictsWithRing && state == SchedulerState.ACTIVE && player.containerMenu == player.inventoryMenu) {
            Inventory inv = player.getInventory();
            for (int outer : affectedOuterSlots) {
                if (SlotRef.isValidOuterSlot(outer)) {
                    confirmedSnapshot.updateOuterSlotAuthoritative(
                            outer, ClientWireConverter.toWireItemStack(inv.getItem(outer), true)
                    );
                }
            }
            recomputeOptimistic(player.hasInfiniteMaterials());
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
            return;
        }
        beginDrainForResync(mc, true, null);
    }

    public synchronized void requestExternalBarrier(Minecraft mc, @Nullable Runnable deferredAction) {
        if (state == SchedulerState.IDLE) {
            if (deferredAction != null) {
                deferredAction.run();
            }
            return;
        }
        beginDrainForResync(mc, true, deferredAction);
    }

    public synchronized void onClientTick(Minecraft mc) {
        clientTickCounter++;
        int cooldownSize = packedPosCooldownStartTick.size()
                + (overflowPosCooldownStartTick != null ? overflowPosCooldownStartTick.size() : 0);
        if (cooldownSize > 0 && (clientTickCounter % 20L == 0L || cooldownSize > 256)) {
            int cooldownTicks = PrinterSettings.get().placeCooldownTicks();
            if (cooldownTicks <= 0) {
                clearPosCooldowns();
            } else {
                var it = packedPosCooldownStartTick.long2LongEntrySet().fastIterator();
                while (it.hasNext()) {
                    Long2LongMap.Entry e = it.next();
                    if ((clientTickCounter - e.getLongValue()) >= cooldownTicks) {
                        it.remove();
                    }
                }
                if (overflowPosCooldownStartTick != null && !overflowPosCooldownStartTick.isEmpty()) {
                    overflowPosCooldownStartTick.entrySet().removeIf(
                            e -> (clientTickCounter - e.getValue()) >= cooldownTicks
                    );
                }
            }
        }
        if (!hitRateLimitThisTick && dynamicTickBudgetCap < maxActionsPerTick()) {
            int step = Math.max(8, maxActionsPerTick() / 8);
            dynamicTickBudgetCap = Math.min(maxActionsPerTick(), dynamicTickBudgetCap + step);
        }
        hitRateLimitThisTick = false;
        actionsDispatchedThisTick = 0;
        if (state == SchedulerState.IDLE) {
            return;
        }
        if (mc.player == null || !PrinterServerGuard.get().isReady()) {
            reset();
            return;
        }

        if (ring.isHeadTimedOut(System.currentTimeMillis(), HEAD_TIMEOUT_MS)) {
            LOGGER.warn("In-flight printer request timed out (size={}); clearing ring and requesting inventory resync", ring.size());
            ring.clear();
            OptimisticBlockPlacementTracker.get().rollbackEngineRequests(mc);
            sendInventorySyncRequest();
            rebuildSnapshotsFromPlayer(mc.player);
            if (state == SchedulerState.DRAINING_FOR_DISABLE) {
                clearDisableReturnState();
                itemSlotCache.clear();
                clearPosCooldowns();
                clearMergeCooldowns();
                state = SchedulerState.IDLE;
            } else {
                state = (mc.player.containerMenu == mc.player.inventoryMenu && !mc.player.isUsingItem())
                        ? SchedulerState.ACTIVE
                        : SchedulerState.WAITING_EXTERNAL_END;
            }
            return;
        }

        if (state == SchedulerState.DRAINING_FOR_DISABLE && disableReturnRetryDelayTicks > 0) {
            disableReturnRetryDelayTicks--;
        }

        boolean externalBusy = mc.player.containerMenu != mc.player.inventoryMenu || mc.player.isUsingItem();
        if (state == SchedulerState.ACTIVE && externalBusy) {
            beginDrainForResync(mc, true, null);
        }

        advanceBarriers(mc);
    }

    private void beginDrainForResync(Minecraft mc, boolean requireServerSync, @Nullable Runnable deferredAction) {
        if (deferredAction != null) {
            this.deferredExternalAction = deferredAction;
        }
        this.resyncAfterExternalEnd = this.resyncAfterExternalEnd || requireServerSync;
        if (state == SchedulerState.DRAINING_FOR_DISABLE) {
            return;
        }
        state = SchedulerState.DRAINING_FOR_RESYNC;
        advanceBarriers(mc);
    }

    private void advanceBarriers(Minecraft mc) {
        if (mc.player == null) {
            return;
        }
        if (state == SchedulerState.DRAINING_FOR_DISABLE && ring.isEmpty()) {
            advanceDisable(mc);
            return;
        }
        if (state == SchedulerState.DRAINING_FOR_RESYNC && ring.isEmpty()) {
            Runnable deferred = this.deferredExternalAction;
            this.deferredExternalAction = null;
            if (deferred != null) {
                deferred.run();
            }
            if (mc.player.containerMenu != mc.player.inventoryMenu || mc.player.isUsingItem()) {
                state = SchedulerState.WAITING_EXTERNAL_END;
                return;
            }
            if (resyncAfterExternalEnd) {
                sendInventorySyncRequest();
                resyncAfterExternalEnd = false;
            }
            if (fullRebuildAfterResync) {
                fullRebuildAfterResync = false;
                itemSlotCache.clear();
                rebuildSnapshotsFromPlayer(mc.player);
            } else {
                reconcileSnapshotsFromPlayer(mc.player);
            }
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
            state = SchedulerState.ACTIVE;
            return;
        }
        if (state == SchedulerState.WAITING_EXTERNAL_END
                && mc.player.containerMenu == mc.player.inventoryMenu
                && !mc.player.isUsingItem()) {
            if (resyncAfterExternalEnd) {
                sendInventorySyncRequest();
                resyncAfterExternalEnd = false;
            }
            if (fullRebuildAfterResync) {
                fullRebuildAfterResync = false;
                itemSlotCache.clear();
                rebuildSnapshotsFromPlayer(mc.player);
            } else {
                reconcileSnapshotsFromPlayer(mc.player);
            }
            MissingBlockTracker.get().reconcileFromSnapshot(optimisticSnapshot);
            state = SchedulerState.ACTIVE;
        }
    }

    private void advanceDisable(Minecraft mc) {
        if (state != SchedulerState.DRAINING_FOR_DISABLE || !ring.isEmpty()) {
            return;
        }
        if (disableReturnRetryDelayTicks > 0) {
            return;
        }
        if (pendingReturnOnDisable
                && disableReturnSwapsRemaining > 0
                && mc.player != null
                && mc.player.containerMenu == mc.player.inventoryMenu
                && PrinterServerGuard.get().isReady()) {
            if (!canAffordActionCost(1)) {
                return;
            }
            boolean enqueued = tryEnqueueDisableReturnSwap(mc, printerHotbarSlot);
            if (!enqueued) {
                enqueued = tryEnqueueDisableReturnSwap(mc, PrinterConstants.OFFHAND_SLOT);
            }
            if (enqueued) {
                disableReturnSwapsRemaining--;
                return;
            }
        }
        finishDisable(mc);
    }

    private boolean tryEnqueueDisableReturnSwap(Minecraft mc, int outerSlot) {
        if (mc.player == null || !ring.canEnqueue(1) || !canAffordActionCost(1)) {
            return false;
        }
        SlotRef target = optimisticSnapshot.resolveReturnTargetForOuterSlot(outerSlot);
        if (target == null) {
            return false;
        }
        SlotRef source = SlotRef.playerSlot(outerSlot);
        if (source.equals(target) || optimisticSnapshot.wouldSwapNestShulker(source, target)) {
            return false;
        }
        int reqId = nextRequestId();
        PendingAction swap = new PendingAction.PendingSwap(reqId, System.currentTimeMillis(), source, target);
        actionsDispatchedThisTick++;
        enqueueAndReplay(mc, swap, mc.player.hasInfiniteMaterials());
        ClientPlayNetworking.send(new PrinterPayloads.SwapItemC2SPayload(
                new SwapItemC2S(reqId, source, target)
        ));
        return true;
    }

    private void finishDisable(Minecraft mc) {
        clearDisableReturnState();
        blockedHotbarShulkerSlot = -1;
        creativePickedShulkerSlot = -1;
        if (refreshInventoryOnDisable
                && mc.player != null
                && mc.player.containerMenu == mc.player.inventoryMenu
                && PrinterServerGuard.get().isReady()) {
            sendInventorySyncRequest();
        }
        ring.clear();
        OptimisticBlockPlacementTracker.get().clearWithoutRollback();
        confirmedSnapshot.clear();
        optimisticSnapshot = new InventorySnapshot();
        optimisticGeneration++;
        itemSlotCache.clear();
        clearPosCooldowns();
        clearMergeCooldowns();
        deferredExternalAction = null;
        resyncAfterExternalEnd = false;
        fullRebuildAfterResync = false;
        state = SchedulerState.IDLE;
    }

    private void clearDisableReturnState() {
        pendingReturnOnDisable = false;
        disableReturnSwapsRemaining = 0;
        disableReturnRetryDelayTicks = 0;
        disableReturnRateLimitRetries = 0;
    }

    private void sendInventorySyncRequest() {
        if (PrinterServerGuard.get().isReady()) {
            ClientPlayNetworking.send(new PrinterPayloads.RequestInventorySyncC2SPayload(
                    new RequestInventorySyncC2S(nextRequestId())
            ));
        }
    }

    private int nextRequestId() {
        int next = requestIdSeq.getAndIncrement();
        if (next <= 0) {
            requestIdSeq.set(1);
            return 1;
        }
        return next;
    }

    private @Nullable PendingAction expectHead(Minecraft mc, int responseRequestId) {
        PendingAction head = ring.peekHead();
        if (head == null) {
            return null;
        }
        if (head.requestId() != responseRequestId) {
            handleUnexpectedResponse(mc, responseRequestId, head.requestId());
            return null;
        }
        return ring.pollHead();
    }

    private void handleUnexpectedResponse(Minecraft mc, int receivedId, int expectedId) {
        LOGGER.warn("Out-of-order response requestId={} (expected head={}); draining and resyncing", receivedId, expectedId);
        ring.clear();
        OptimisticBlockPlacementTracker.get().rollbackEngineRequests(mc);
        if (mc.player != null) {
            sendInventorySyncRequest();
            rebuildSnapshotsFromPlayer(mc.player);
        }
        if (state == SchedulerState.DRAINING_FOR_DISABLE) {
            clearDisableReturnState();
            itemSlotCache.clear();
            clearPosCooldowns();
            clearMergeCooldowns();
            state = SchedulerState.IDLE;
        } else if (mc.player != null) {
            state = (mc.player.containerMenu == mc.player.inventoryMenu && !mc.player.isUsingItem())
                    ? SchedulerState.ACTIVE
                    : SchedulerState.WAITING_EXTERNAL_END;
        }
    }

    private void reconcileSlotRef(SlotRef ref, WireItemStack authoritative) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            confirmedSnapshot.reconcileOuterSlotAuthoritative(ref.outerSlot(), authoritative);
        } else {
            confirmedSnapshot.updateSlotRefAuthoritative(ref, authoritative);
        }
    }

    private void enqueueAndReplay(Minecraft mc, PendingAction action, boolean creative) {
        ring.enqueue(action);
        action.applyOptimistic(optimisticSnapshot, creative);
        optimisticGeneration++;
        itemSlotCache.updateForAction(optimisticSnapshot, action);
        applyNativeDisplaySwapIfNeeded(mc, action);
        syncDisplayOuterSlots(mc, collectTouchedOuterSlots(action));
    }

    private static void applyNativeDisplaySwapIfNeeded(Minecraft mc, PendingAction action) {
        if (mc.player == null || mc.player.containerMenu != mc.player.inventoryMenu) {
            return;
        }
        Inventory inv = mc.player.getInventory();
        switch (action) {
            case PendingAction.PendingSwap s -> swapNativeDisplaySlots(inv, s.slotA(), s.slotB());
            case PendingAction.PendingSwapAndPlace sp ->
                    swapNativeDisplaySlots(inv, sp.sourceSlot(), SlotRef.playerSlot(sp.targetOuterSlot()));
            case PendingAction.PendingSwapAndMultiPlace sm ->
                    swapNativeDisplaySlots(inv, sm.sourceSlot(), SlotRef.playerSlot(sm.hotbarSlot()));
            case PendingAction.PendingAtomicSequence seq -> {
                for (PendingAction step : seq.steps()) {
                    applyNativeDisplaySwapIfNeeded(mc, step);
                }
            }
            default -> {
            }
        }
    }

    private static void swapNativeDisplaySlots(Inventory inv, SlotRef slotA, SlotRef slotB) {
        if (slotA.equals(slotB)) {
            return;
        }
        if (slotA.kind() == SlotRef.Kind.PLAYER_INV && slotB.kind() == SlotRef.Kind.PLAYER_INV) {
            ItemStack a = inv.getItem(slotA.outerSlot()).copy();
            ItemStack b = inv.getItem(slotB.outerSlot()).copy();
            inv.setItem(slotA.outerSlot(), b);
            inv.setItem(slotB.outerSlot(), a);
            return;
        }
        if (slotA.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && slotB.kind() == SlotRef.Kind.PLAYER_INV) {
            swapNativeShulkerAndPlayer(inv, slotA.outerSlot(), slotA.innerSlot(), slotB.outerSlot());
        } else if (slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && slotA.kind() == SlotRef.Kind.PLAYER_INV) {
            swapNativeShulkerAndPlayer(inv, slotB.outerSlot(), slotB.innerSlot(), slotA.outerSlot());
        }
    }

    private static void swapNativeShulkerAndPlayer(Inventory inv, int shulkerOuter, int innerSlot, int playerOuter) {
        ItemStack shulker = inv.getItem(shulkerOuter);
        if (!ClientWireConverter.isShulkerBoxItem(shulker)) {
            return;
        }
        ItemContainerContents contents = shulker.get(DataComponents.CONTAINER);
        NonNullList<ItemStack> items = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
        if (contents != null) {
            contents.copyInto(items);
        }
        ItemStack innerStack = items.get(innerSlot).copy();
        ItemStack playerStack = inv.getItem(playerOuter).copy();
        items.set(innerSlot, playerStack);
        ItemStack updatedShulker = shulker.copy();
        updatedShulker.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
        inv.setItem(shulkerOuter, updatedShulker);
        inv.setItem(playerOuter, innerStack);
    }

    private void afterReconcile(Minecraft mc, List<Integer> touchedOuterSlots) {
        afterReconcile(mc, touchedOuterSlots, false);
    }

    private void afterReconcile(Minecraft mc, List<Integer> touchedOuterSlots, boolean fastPathMatched) {
        if (mc.player == null) {
            return;
        }
        if (!fastPathMatched) {
            recomputeOptimistic(mc.player.hasInfiniteMaterials());
        }
        syncDisplayOuterSlots(mc, touchedOuterSlots);
        advanceBarriers(mc);
    }

    private void rebuildSnapshotsFromPlayer(Player player) {
        confirmedSnapshot.rebuildFromPlayerInventory(player.getInventory());
        recomputeOptimistic(player.hasInfiniteMaterials());
    }

    private void reconcileSnapshotsFromPlayer(Player player) {
        confirmedSnapshot.reconcileAllFromPlayerInventory(player.getInventory());
        recomputeOptimistic(player.hasInfiniteMaterials());
    }

    private void recomputeOptimistic(boolean creativeMode) {
        InventorySnapshot replay = confirmedSnapshot.deepCopy();
        ring.forEachInOrder(action -> action.applyOptimistic(replay, creativeMode));
        this.optimisticSnapshot = replay;
        this.optimisticGeneration++;
        itemSlotCache.rebuild(replay);
    }

    private void syncDisplayOuterSlots(Minecraft mc, List<Integer> outerSlots) {
        if (mc.player == null || mc.player.containerMenu != mc.player.inventoryMenu) {
            return;
        }
        Inventory inv = mc.player.getInventory();
        for (int outer : outerSlots) {
            if (!SlotRef.isValidOuterSlot(outer)) {
                continue;
            }
            WireItemStack opt = optimisticSnapshot.getPlayerStack(outer);
            ItemStack existing = inv.getItem(outer);
            if (ClientWireConverter.matchesDisplayStack(existing, opt)) {
                continue;
            }
            inv.setItem(outer, ClientWireConverter.toClientDisplayStack(existing, opt));
        }
    }

    private static List<Integer> collectTouchedOuterSlots(PendingAction action) {
        return switch (action) {
            case PendingAction.PendingPlace p -> List.of(p.targetOuterSlot());
            case PendingAction.PendingMultiPlace p -> List.of((int) p.hotbarSlot());
            case PendingAction.PendingSwap p -> List.of(p.slotA().outerSlot(), p.slotB().outerSlot());
            case PendingAction.PendingSwapAndPlace p -> List.of(p.sourceSlot().outerSlot(), p.targetOuterSlot());
            case PendingAction.PendingSwapAndMultiPlace p -> List.of(p.sourceSlot().outerSlot(), (int) p.hotbarSlot());
            case PendingAction.PendingInteract p -> List.of(
                    p.hand() == WireHand.OFF_HAND ? PrinterConstants.OFFHAND_SLOT : (int) p.hotbarSlot()
            );
            case PendingAction.PendingInstantBreak p -> List.of((int) p.hotbarSlot());
            case PendingAction.PendingMultiInstantBreak p -> List.of((int) p.hotbarSlot());
            case PendingAction.PendingCreativePick p -> List.of((int) p.hotbarSlot());
            case PendingAction.PendingMerge m -> List.of(m.slotA().outerSlot(), m.slotB().outerSlot());
                        case PendingAction.PendingAtomicSequence seq -> {
                Set<Integer> slots = new HashSet<>();
                for (PendingAction step : seq.steps()) {
                    slots.addAll(collectTouchedOuterSlots(step));
                }
                yield new ArrayList<>(slots);
            }
        };
    }

    private void markCooldown(WireBlockPos pos) {
        if (pos != null && PrinterSettings.get().placeCooldownTicks() > 0) {
            if (canPackPos(pos.x(), pos.y(), pos.z())) {
                packedPosCooldownStartTick.put(BlockPos.asLong(pos.x(), pos.y(), pos.z()), clientTickCounter);
            } else {
                if (overflowPosCooldownStartTick == null) {
                    overflowPosCooldownStartTick = new HashMap<>(4);
                }
                overflowPosCooldownStartTick.put(pos, clientTickCounter);
            }
        }
    }

    private static String mergePairKey(SlotRef a, SlotRef b) {
        return a.kind().wireId() + ":" + a.outerSlot() + ":" + a.innerSlot()
                + "->"
                + b.kind().wireId() + ":" + b.outerSlot() + ":" + b.innerSlot();
    }

    private boolean isMergePairAllowed(SlotRef a, SlotRef b) {
        if (mergePairCooldownUntilMs.isEmpty()) {
            return true;
        }
        String key = mergePairKey(a, b);
        Long until = mergePairCooldownUntilMs.get(key);
        if (until == null) {
            return true;
        }
        if (System.currentTimeMillis() >= until) {
            mergePairCooldownUntilMs.remove(key);
            return true;
        }
        return false;
    }

    private void markMergePairCooldown(SlotRef a, SlotRef b) {
        long until = System.currentTimeMillis() + MERGE_FAILURE_COOLDOWN_MS;
        mergePairCooldownUntilMs.put(mergePairKey(a, b), until);
        if (until < nextMergeCooldownExpiryMs) {
            nextMergeCooldownExpiryMs = until;
        }
        lastIdleMergeEmptyGen = -1L;
    }
}
