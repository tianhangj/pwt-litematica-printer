package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.scheduler.ScheduleMode;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.FloatingCandleColumnPolicy;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Floating-candle placement planner:
 * <ul>
 *   <li>Validates temporary support block (instant break {@code destroyTime == 0.0F} and {@code UP/CENTER} sturdy).</li>
 *   <li>Scans only the minimal reach-bounded support dependency window ({@code X/Z +-1}, {@code Y in [minY, maxY+2]}),
 *       eliminating tall-schematic lag spikes and preventing unrelated lower layers from being blocked.</li>
 *   <li>Protects candle support slots against normal blocks, multi-block footprints (beds/doors/tall plants), and
 *       water/ice placement; tracks temporarily obstructed candles for instant reactivation when cleared.</li>
 *   <li>Batches non-conflicting same-item floating candles via {@code VerifiedMultiPlace/SwapAndMultiPlace} +
 *       {@code VerifiedMultiInstantBreak} (for {@code SWAP}, creative, and 2-RTT {@code RETURN_FIRST}), with
 *       single-candle {@code AtomicActionSequenceC2S} fallback and batched orphan-support cleanup.</li>
 * </ul>
 */
public final class FloatingCandlePlanner {
    public record TempSupportValidation(boolean valid, @Nullable Block block, @Nullable String reason) {
    }

    private record CandleCandidate(
            BlockPos candlePos,
            BlockPos supportPos,
            WireBlockPos wireCandlePos,
            WireBlockPos wireSupportPos,
            String candleItemId,
            String candleBlockId,
            WireBlockState candleWireState,
            int candleDelta,
            boolean supportAlreadyPlaced
    ) {
    }

    private enum CandleScanStatus {
        NOT_FLOATING,
        INCOMPLETE,
        OBSTRUCTED_BELOW
    }

    private static final long WARN_COOLDOWN_MS = 4000L;
    private static final long SCOPE_RESCAN_INTERVAL_MS = 500L;
    private static final int MAX_BATCH_STAGED_SUPPORTS = 32;

    private @Nullable ClientLevel trackedLevel;
    private final Set<BlockPos> activeTempSupports = new LinkedHashSet<>();
    private final List<BlockPos> incompleteCandlesInScope = new ArrayList<>();
    private final Set<BlockPos> incompleteCandleSet = new HashSet<>();
    private final List<BlockPos> obstructedCandlesInScope = new ArrayList<>();
    private FloatingCandleColumnPolicy columnPolicy = new FloatingCandleColumnPolicy(List.of());
    private List<ScanBox> cachedScopeBoxes = List.of();
    private boolean cachedScopeValid;
    private long lastFullScopeScanMs;
    private long lastWarnMs;

    /**
     * Resets scan caches while preserving {@link #activeTempSupports} within the same world so toggling
     * the printer off/on mid-cycle never abandons already-placed temporary supports.
     */
    public void resetScanCache() {
        incompleteCandlesInScope.clear();
        incompleteCandleSet.clear();
        obstructedCandlesInScope.clear();
        columnPolicy = new FloatingCandleColumnPolicy(List.of());
        cachedScopeBoxes = List.of();
        cachedScopeValid = false;
        lastFullScopeScanMs = 0L;
    }

    public void reset() {
        trackedLevel = null;
        activeTempSupports.clear();
        resetScanCache();
    }

    private void syncTrackedLevel(@Nullable ClientLevel level) {
        if (level != trackedLevel) {
            trackedLevel = level;
            activeTempSupports.clear();
            resetScanCache();
        }
    }

    public static TempSupportValidation validateTempSupportBlock(@Nullable Block block) {
        if (block == null) {
            return new TempSupportValidation(false, null, "未知方块 ID");
        }
        BlockState state = block.defaultBlockState();
        if (state.isAir() || !state.getFluidState().isEmpty() || block.asItem() == Items.AIR) {
            return new TempSupportValidation(false, block, "不可作为可放置临时方块");
        }
        if (block instanceof ScaffoldingBlock || block instanceof FallingBlock) {
            return new TempSupportValidation(false, block, "脚手架或重力方块无法悬空支撑");
        }
        if (block.defaultDestroyTime() != 0.0F) {
            return new TempSupportValidation(false, block, "非零硬度，无法确保瞬破");
        }
        if (!state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, Direction.UP, SupportType.CENTER)) {
            return new TempSupportValidation(false, block, "顶部不支持蜡烛中心附着");
        }
        return new TempSupportValidation(true, block, null);
    }

    public void refreshScope(
            ClientLevel clientLevel,
            Level schematicWorld,
            @Nullable ScanBox reachBox,
            ClientPlatformAdapter platform
    ) {
        refreshScope(clientLevel, schematicWorld, reachBox, null, platform);
    }

    public void refreshScope(
            ClientLevel clientLevel,
            Level schematicWorld,
            @Nullable ScanBox reachBox,
            @Nullable List<ScanBox> precomputedSchematicBoxes,
            ClientPlatformAdapter platform
    ) {
        syncTrackedLevel(clientLevel);
        if (!PrinterSettings.get().floatingCandlesEnabled()
                || clientLevel == null
                || schematicWorld == null
                || reachBox == null) {
            if (cachedScopeValid || !incompleteCandlesInScope.isEmpty() || !obstructedCandlesInScope.isEmpty()) {
                resetScanCache();
            }
            return;
        }

        List<ScanBox> rawBoxes = precomputedSchematicBoxes != null
                ? precomputedSchematicBoxes
                : platform.getSchematicPlacementBoxes();
        boolean clampToLayer = PrinterSettings.get().floatingCandleScanScope()
                == PrinterSettings.FloatingCandleScanScope.RENDER_LAYER;
        List<ScanBox> scopeBoxes;
        if (!clampToLayer) {
            scopeBoxes = rawBoxes;
        } else {
            scopeBoxes = new ArrayList<>(rawBoxes.size());
            for (ScanBox rawBox : rawBoxes) {
                ScanBox box = platform.clampToRenderLayer(rawBox);
                if (box != null) {
                    scopeBoxes.add(box);
                }
            }
        }

        List<ScanBox> supportBoxes = FloatingCandleColumnPolicy.computeReachSupportBoxes(scopeBoxes, reachBox);
        long now = System.currentTimeMillis();
        if (cachedScopeValid
                && supportBoxes.equals(cachedScopeBoxes)
                && (now - lastFullScopeScanMs) < SCOPE_RESCAN_INTERVAL_MS) {
            if (!incompleteCandlesInScope.isEmpty() || !obstructedCandlesInScope.isEmpty()) {
                revalidateCachedCandles(clientLevel, schematicWorld);
            }
            return;
        }

        incompleteCandlesInScope.clear();
        incompleteCandleSet.clear();
        obstructedCandlesInScope.clear();
        cachedScopeBoxes = List.copyOf(supportBoxes);
        cachedScopeValid = true;
        lastFullScopeScanMs = now;

        LevelReader confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(clientLevel);
        List<WireBlockPos> wireCandles = new ArrayList<>();
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos belowMutable = new BlockPos.MutableBlockPos();

        for (ScanBox box : supportBoxes) {
            for (int y = box.maxY(); y >= box.minY(); y--) {
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        mutable.set(x, y, z);
                        BlockState schemState = schematicWorld.getBlockState(mutable);
                        if (!(schemState.getBlock() instanceof CandleBlock)) {
                            continue;
                        }
                        CandleScanStatus status = classifyFloatingCandle(
                                confirmed, schematicWorld, mutable, schemState, belowMutable
                        );
                        if (status == CandleScanStatus.INCOMPLETE) {
                            BlockPos immutable = mutable.immutable();
                            if (incompleteCandleSet.add(immutable)) {
                                incompleteCandlesInScope.add(immutable);
                                wireCandles.add(ClientWireConverter.toWireBlockPos(immutable));
                            }
                        } else if (status == CandleScanStatus.OBSTRUCTED_BELOW) {
                            obstructedCandlesInScope.add(mutable.immutable());
                        }
                    }
                }
            }
        }
        columnPolicy = new FloatingCandleColumnPolicy(wireCandles);
    }

    private void revalidateCachedCandles(ClientLevel clientLevel, Level schematicWorld) {
        LevelReader confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(clientLevel);
        List<WireBlockPos> wireCandles = new ArrayList<>(incompleteCandlesInScope.size());
        BlockPos.MutableBlockPos belowMutable = new BlockPos.MutableBlockPos();
        boolean changed = false;

        Iterator<BlockPos> it = incompleteCandlesInScope.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            BlockState schemState = schematicWorld.getBlockState(pos);
            CandleScanStatus status = (schemState.getBlock() instanceof CandleBlock)
                    ? classifyFloatingCandle(confirmed, schematicWorld, pos, schemState, belowMutable)
                    : CandleScanStatus.NOT_FLOATING;
            if (status == CandleScanStatus.INCOMPLETE) {
                wireCandles.add(ClientWireConverter.toWireBlockPos(pos));
            } else {
                it.remove();
                incompleteCandleSet.remove(pos);
                changed = true;
                if (status == CandleScanStatus.OBSTRUCTED_BELOW) {
                    obstructedCandlesInScope.add(pos);
                }
            }
        }

        if (!obstructedCandlesInScope.isEmpty()) {
            Iterator<BlockPos> obsIt = obstructedCandlesInScope.iterator();
            while (obsIt.hasNext()) {
                BlockPos pos = obsIt.next();
                BlockState schemState = schematicWorld.getBlockState(pos);
                CandleScanStatus status = (schemState.getBlock() instanceof CandleBlock)
                        ? classifyFloatingCandle(confirmed, schematicWorld, pos, schemState, belowMutable)
                        : CandleScanStatus.NOT_FLOATING;
                if (status == CandleScanStatus.INCOMPLETE) {
                    obsIt.remove();
                    if (incompleteCandleSet.add(pos)) {
                        incompleteCandlesInScope.add(pos);
                        wireCandles.add(ClientWireConverter.toWireBlockPos(pos));
                        changed = true;
                    }
                } else if (status == CandleScanStatus.NOT_FLOATING) {
                    obsIt.remove();
                }
            }
        }

        if (changed) {
            columnPolicy = new FloatingCandleColumnPolicy(wireCandles);
        }
    }

    private CandleScanStatus classifyFloatingCandle(
            LevelReader confirmed,
            Level schematicWorld,
            BlockPos pos,
            BlockState schemState,
            BlockPos.MutableBlockPos belowMutable
    ) {
        BlockState worldState = confirmed.getBlockState(pos);
        if (worldState.is(schemState.getBlock())
                && worldState.getValue(CandleBlock.CANDLES) >= schemState.getValue(CandleBlock.CANDLES)) {
            return CandleScanStatus.NOT_FLOATING;
        }
        if (!worldState.is(schemState.getBlock()) && !worldState.isAir() && !worldState.canBeReplaced()) {
            return CandleScanStatus.NOT_FLOATING;
        }
        belowMutable.set(pos.getX(), pos.getY() - 1, pos.getZ());
        BlockState schemBelow = schematicWorld.getBlockState(belowMutable);
        if (schemBelow.isFaceSturdy(schematicWorld, belowMutable, Direction.UP, SupportType.CENTER)) {
            return CandleScanStatus.NOT_FLOATING;
        }
        if (!activeTempSupports.isEmpty() && activeTempSupports.contains(belowMutable)) {
            return CandleScanStatus.INCOMPLETE;
        }
        BlockState worldBelow = confirmed.getBlockState(belowMutable);
        if (worldBelow.isFaceSturdy(confirmed, belowMutable, Direction.UP, SupportType.CENTER)) {
            return CandleScanStatus.NOT_FLOATING;
        }
        if (!worldBelow.isAir() && !worldBelow.canBeReplaced()) {
            // Permanently obstructed until the user removes the non-supporting block below;
            // do not hold back unrelated placements, but watch it for immediate reactivation.
            return CandleScanStatus.OBSTRUCTED_BELOW;
        }
        return CandleScanStatus.INCOMPLETE;
    }

    public boolean isBlockedForWaterOrIce(BlockPos pos) {
        if (!activeTempSupports.isEmpty() && activeTempSupports.contains(pos)) {
            return true;
        }
        if (columnPolicy.isEmpty() || !PrinterSettings.get().floatingCandlesEnabled()) {
            return false;
        }
        return columnPolicy.isSupportPosOfIncompleteCandle(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean isBlockedForNormalPlacement(ClientLevel clientLevel, BlockPos pos, BlockState schematicState) {
        if (!activeTempSupports.isEmpty() && activeTempSupports.contains(pos)) {
            return true;
        }
        if (incompleteCandleSet.isEmpty() && columnPolicy.isEmpty() && activeTempSupports.isEmpty()) {
            return false;
        }
        if (!PrinterSettings.get().floatingCandlesEnabled()) {
            return false;
        }
        if (incompleteCandleSet.contains(pos)) {
            return true;
        }
        boolean canSupportAbove = schematicState.isFaceSturdy(clientLevel, pos, Direction.UP, SupportType.CENTER);
        Block block = schematicState.getBlock();
        if (block instanceof DoorBlock || block instanceof DoublePlantBlock) {
            BlockPos above = pos.above();
            if (!activeTempSupports.isEmpty() && activeTempSupports.contains(above)) {
                return true;
            }
            return columnPolicy.isFootprintBlockedByFloatingCandle(
                    pos.getX(), pos.getY(), pos.getZ(), canSupportAbove,
                    above.getX(), above.getY(), above.getZ(), false
            );
        }
        if (block instanceof BedBlock) {
            BlockPos head = pos.relative(schematicState.getValue(BedBlock.FACING));
            if (!activeTempSupports.isEmpty() && activeTempSupports.contains(head)) {
                return true;
            }
            return columnPolicy.isFootprintBlockedByFloatingCandle(
                    pos.getX(), pos.getY(), pos.getZ(), canSupportAbove,
                    head.getX(), head.getY(), head.getZ(), false
            );
        }
        if (columnPolicy.isEmpty()) {
            return false;
        }
        return columnPolicy.isPlacementBlockedByFloatingCandle(pos.getX(), pos.getY(), pos.getZ(), canSupportAbove);
    }

    public void cleanupCompletedTempSupports(
            Minecraft mc,
            ClientLevel level,
            @Nullable Level schematicWorld,
            LocalPlayer player,
            ScanBox reachBox,
            double reachDistance
    ) {
        syncTrackedLevel(level);
        if (activeTempSupports.isEmpty()) {
            return;
        }
        String tempBlockId = PrinterSettings.get().floatingCandleTempBlockId();
        Block tempBlock = resolveBlock(tempBlockId);
        TempSupportValidation validation = validateTempSupportBlock(tempBlock);
        if (!validation.valid() || tempBlock == null) {
            return;
        }
        WireBlockState tempWireState = ClientWireConverter.toWireBlockState(tempBlock.defaultBlockState());
        cleanupCompletedTempSupportsInternal(
                mc, level, schematicWorld, player, reachBox, reachDistance,
                tempBlock, tempBlock.defaultBlockState(), tempWireState, ClientPrinterStateEngine.get()
        );
    }

    public void executeInReach(
            Minecraft mc,
            ClientLevel clientLevel,
            Level schematicWorld,
            LocalPlayer player,
            ScanBox reachBox,
            double reachDistance,
            ClientPlatformAdapter platform
    ) {
        syncTrackedLevel(clientLevel);
        PrinterSettings settings = PrinterSettings.get();
        if (!settings.floatingCandlesEnabled()) {
            cleanupCompletedTempSupports(mc, clientLevel, schematicWorld, player, reachBox, reachDistance);
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.canScheduleNewRequests()) {
            return;
        }

        String tempBlockId = settings.floatingCandleTempBlockId();
        Block tempBlock = resolveBlock(tempBlockId);
        TempSupportValidation validation = validateTempSupportBlock(tempBlock);
        if (!validation.valid() || tempBlock == null) {
            warnInvalidTempBlock(mc, platform, tempBlockId, validation.reason());
            return;
        }

        Item tempItem = tempBlock.asItem();
        String tempItemId = ClientWireConverter.getItemId(tempItem);
        BlockState tempDefaultState = tempBlock.defaultBlockState();
        WireBlockState tempWireState = ClientWireConverter.toWireBlockState(tempDefaultState);

        cleanupCompletedTempSupportsInternal(
                mc, clientLevel, schematicWorld, player, reachBox, reachDistance,
                tempBlock, tempDefaultState, tempWireState, engine
        );

        if (incompleteCandlesInScope.isEmpty() || !engine.canScheduleNewRequests()) {
            return;
        }

        boolean respectRenderLayer = settings.respectRenderLayer();
        boolean creative = player.hasInfiniteMaterials();
        var compat = PrinterServerGuard.get().compatFilter();
        if (!compat.isBlockSupported(tempBlock) || !compat.isItemSupported(tempItem)) {
            return;
        }

        LevelReader confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(clientLevel);
        CollisionContext collisionContext = CollisionContext.placementContext(player);

        List<CandleCandidate> stagedCandidates = new ArrayList<>();
        List<CandleCandidate> freshCandidates = new ArrayList<>();

        for (BlockPos candlePos : incompleteCandlesInScope) {
            if (!reachBox.contains(candlePos.getX(), candlePos.getY(), candlePos.getZ())
                    || !TimeBudgetedAreaScanner.isWithinReach(player, candlePos, reachDistance)
                    || (respectRenderLayer && !platform.isPositionWithinRenderLayer(candlePos))
                    || !columnPolicy.canPlaceCandleNow(candlePos.getX(), candlePos.getY(), candlePos.getZ())) {
                continue;
            }
            BlockPos supportPos = candlePos.below();
            if (!reachBox.contains(supportPos.getX(), supportPos.getY(), supportPos.getZ())
                    || !TimeBudgetedAreaScanner.isWithinReach(player, supportPos, reachDistance)
                    || !clientLevel.isInWorldBounds(supportPos)) {
                continue;
            }

            WireBlockPos wireCandlePos = ClientWireConverter.toWireBlockPos(candlePos);
            WireBlockPos wireSupportPos = ClientWireConverter.toWireBlockPos(supportPos);
            if (engine.isPosPendingOrCooldown(wireCandlePos) || engine.isPosPendingOrCooldown(wireSupportPos)) {
                continue;
            }

            BlockState schemCandle = schematicWorld.getBlockState(candlePos);
            if (!(schemCandle.getBlock() instanceof CandleBlock) || !compat.isBlockSupported(schemCandle.getBlock())) {
                continue;
            }

            BlockState worldCandle = confirmed.getBlockState(candlePos);
            ClientMultiItemRules.StackPlan candlePlan = ClientMultiItemRules.evaluate(worldCandle, schemCandle);
            if (!candlePlan.valid() || candlePlan.delta() <= 0) {
                continue;
            }
            if (!worldCandle.is(schemCandle.getBlock()) && !worldCandle.isAir() && !worldCandle.canBeReplaced()) {
                continue;
            }

            Item candleItem = schemCandle.getBlock().asItem();
            if (candleItem == Items.AIR || !compat.isItemSupported(candleItem)) {
                continue;
            }

            BlockState worldSupport = confirmed.getBlockState(supportPos);
            boolean supportAlreadyPlaced = worldSupport.is(tempBlock);
            if (!supportAlreadyPlaced) {
                if (!worldSupport.isAir() && !worldSupport.canBeReplaced()) {
                    continue;
                }
                if (!clientLevel.isUnobstructed(tempDefaultState, supportPos, collisionContext)) {
                    continue;
                }
            }
            if (!clientLevel.isUnobstructed(schemCandle, candlePos, collisionContext)) {
                continue;
            }

            CandleCandidate candidate = new CandleCandidate(
                    candlePos,
                    supportPos,
                    wireCandlePos,
                    wireSupportPos,
                    ClientWireConverter.getItemId(candleItem),
                    ClientWireConverter.getBlockId(schemCandle.getBlock()),
                    ClientWireConverter.toWireBlockState(schemCandle),
                    candlePlan.delta(),
                    supportAlreadyPlaced
            );
            if (supportAlreadyPlaced) {
                activeTempSupports.add(supportPos.immutable());
                stagedCandidates.add(candidate);
            } else {
                freshCandidates.add(candidate);
            }
        }

        if (stagedCandidates.isEmpty() && freshCandidates.isEmpty()) {
            return;
        }

        int batchSizeCap = Math.max(1, Math.min(PrinterConstants.MAX_BATCH_SIZE, settings.multiPlaceBatchSize()));
        Set<BlockPos> usedPositions = new HashSet<>();

        // 1. Prioritize finishing candles whose confirmed temporary support is already placed.
        boolean pauseFresh = false;
        if (!stagedCandidates.isEmpty()) {
            pauseFresh = dispatchStagedCandidates(
                    mc, player, engine, creative, tempWireState, stagedCandidates, batchSizeCap, usedPositions
            );
        }

        if (pauseFresh || freshCandidates.isEmpty() || !engine.canScheduleNewRequests()) {
            return;
        }

        // 2. Dispatch fresh floating candles (pipelined batch for SWAP/creative, batched 2-RTT staging for RETURN_FIRST).
        dispatchFreshCandidates(
                mc, clientLevel, player, engine, creative,
                tempBlock, tempItemId, tempBlockId, tempWireState,
                freshCandidates, batchSizeCap, usedPositions
        );
    }

    /**
     * Dispatches candidates whose temporary support is already present in the world.
     * Returns {@code true} if a staging/return swap was dispatched and callers should wait for the next tick.
     */
    private boolean dispatchStagedCandidates(
            Minecraft mc,
            LocalPlayer player,
            ClientPrinterStateEngine engine,
            boolean creative,
            WireBlockState tempWireState,
            List<CandleCandidate> stagedCandidates,
            int batchSizeCap,
            Set<BlockPos> usedPositions
    ) {
        List<List<CandleCandidate>> groups = groupAndSortCandidates(stagedCandidates, player, engine.hotbarItemId());
        for (List<CandleCandidate> group : groups) {
            if (!engine.canScheduleNewRequests()) {
                return true;
            }
            String candleItemId = group.get(0).candleItemId();
            if (!creative) {
                int minNeeded = group.get(0).candleDelta();
                if (engine.countItemAvailable(candleItemId) < minNeeded) {
                    recordMissingIfReachable(player, group.get(0).candlePos(), candleItemId, engine.optimisticSnapshot());
                    continue;
                }
            }

            List<CandleCandidate> nonConflicting = collectNonConflicting(group, usedPositions);
            if (nonConflicting.isEmpty()) {
                continue;
            }

            int cursor = 0;
            while (cursor < nonConflicting.size() && engine.canScheduleNewRequests()) {
                int remainingBudget = engine.remainingActionBudgetThisTick();
                int remainingSlots = engine.remainingInFlightCapacity();
                if (remainingBudget < 2 || remainingSlots < 1) {
                    return true;
                }

                boolean holdingCandle = candleItemId.equals(engine.hotbarItemId());
                int batchNeededSlots = (creative && !holdingCandle) ? 3 : 2;
                int batchPickCost = (creative && !holdingCandle) ? 1 : 0;
                int maxByBudget = (remainingBudget - batchPickCost) / 2;
                int maxStackInSlot = creative
                        ? Integer.MAX_VALUE
                        : engine.maxAvailableStackCountForMultiPlace(candleItemId, ItemPredicates.ANY_NON_EMPTY);

                List<CandleCandidate> batch = new ArrayList<>();
                int totalDelta = 0;
                if (remainingSlots >= batchNeededSlots && maxByBudget >= 2) {
                    int limit = Math.min(batchSizeCap, maxByBudget);
                    for (int i = cursor; i < nonConflicting.size() && batch.size() < limit; i++) {
                        CandleCandidate c = nonConflicting.get(i);
                        if (!creative && totalDelta + c.candleDelta() > maxStackInSlot) {
                            break;
                        }
                        batch.add(c);
                        totalDelta += c.candleDelta();
                    }
                }

                if (batch.size() >= 2) {
                    List<WireBlockPos> supportPositions = new ArrayList<>(batch.size());
                    List<PlaceEntry> candleEntries = new ArrayList<>(batch.size());
                    List<WireBlockPos> candlePositions = new ArrayList<>(batch.size());
                    for (CandleCandidate c : batch) {
                        supportPositions.add(c.wireSupportPos());
                        candleEntries.add(new PlaceEntry(c.wireCandlePos(), c.candleWireState()));
                        candlePositions.add(c.wireCandlePos());
                    }
                    var res = engine.scheduleFloatingCandleBatchFinish(
                            mc,
                            supportPositions,
                            tempWireState,
                            candleEntries,
                            candlePositions,
                            candleItemId,
                            batch.get(0).candleBlockId(),
                            totalDelta
                    );
                    if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.COMPLETED_ATOMIC) {
                        markPositionsUsed(batch, usedPositions);
                        cursor += batch.size();
                        continue;
                    }
                    if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.STEP_DISPATCHED) {
                        return true;
                    }
                }

                // Single-candle atomic fallback (works even with ring capacity == 1).
                CandleCandidate single = nonConflicting.get(cursor);
                if (!creative && engine.countItemAvailable(candleItemId) < single.candleDelta()) {
                    recordMissingIfReachable(player, single.candlePos(), candleItemId, engine.optimisticSnapshot());
                    cursor++;
                    continue;
                }
                var res = engine.scheduleFloatingCandleFinish(
                        mc,
                        single.wireSupportPos(),
                        tempWireState,
                        single.wireCandlePos(),
                        single.candleItemId(),
                        single.candleBlockId(),
                        single.candleWireState(),
                        single.candleDelta()
                );
                if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.COMPLETED_ATOMIC) {
                    usedPositions.add(single.candlePos());
                    usedPositions.add(single.supportPos());
                    cursor++;
                } else if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.STEP_DISPATCHED) {
                    return true;
                } else {
                    break;
                }
            }
        }
        return false;
    }

    private void dispatchFreshCandidates(
            Minecraft mc,
            ClientLevel clientLevel,
            LocalPlayer player,
            ClientPrinterStateEngine engine,
            boolean creative,
            Block tempBlock,
            String tempItemId,
            String tempBlockId,
            WireBlockState tempWireState,
            List<CandleCandidate> freshCandidates,
            int batchSizeCap,
            Set<BlockPos> usedPositions
    ) {
        boolean returnFirst = engine.scheduleMode() == ScheduleMode.RETURN_FIRST;
        boolean dispatchedTempSupportThisTick = false;
        BlockPos firstMissingTempPos = null;
        List<List<CandleCandidate>> groups = groupAndSortCandidates(freshCandidates, player, engine.hotbarItemId());

        if (returnFirst) {
            int maxConcurrentStaged = Math.min(MAX_BATCH_STAGED_SUPPORTS, Math.max(8, batchSizeCap));
            int stagedInWorld = countStagedSupportsInWorld(clientLevel, tempBlock);
            int stageRoom = maxConcurrentStaged - stagedInWorld;
            if (stageRoom <= 0) {
                return;
            }
            for (List<CandleCandidate> group : groups) {
                if (!engine.canScheduleNewRequests()) {
                    return;
                }
                String candleItemId = group.get(0).candleItemId();
                List<CandleCandidate> nonConflicting = collectNonConflicting(group, usedPositions);
                if (nonConflicting.isEmpty()) {
                    continue;
                }
                int availTempSlot = creative
                        ? Integer.MAX_VALUE
                        : engine.maxAvailableStackCountForMultiPlace(tempItemId, ItemPredicates.ANY_NON_EMPTY);
                if (!creative && availTempSlot < 1) {
                    if (firstMissingTempPos == null) {
                        firstMissingTempPos = nonConflicting.get(0).supportPos();
                    }
                    break;
                }
                int availCandleTotal = creative ? Integer.MAX_VALUE : engine.countItemAvailable(candleItemId);
                if (!creative && availCandleTotal < nonConflicting.get(0).candleDelta()) {
                    recordMissingIfReachable(player, nonConflicting.get(0).candlePos(), candleItemId, engine.optimisticSnapshot());
                    continue;
                }

                int budgetLimit = engine.remainingActionBudgetThisTick();
                int limit = Math.min(Math.min(stageRoom, batchSizeCap), Math.min(budgetLimit, availTempSlot));
                if (limit <= 0) {
                    return;
                }
                List<CandleCandidate> stageBatch = new ArrayList<>(Math.min(limit, nonConflicting.size()));
                int candleDeltaAcc = 0;
                for (CandleCandidate c : nonConflicting) {
                    if (stageBatch.size() >= limit) {
                        break;
                    }
                    if (!creative && candleDeltaAcc + c.candleDelta() > availCandleTotal) {
                        break;
                    }
                    stageBatch.add(c);
                    candleDeltaAcc += c.candleDelta();
                }
                if (stageBatch.isEmpty()) {
                    continue;
                }
                List<PlaceEntry> supportEntries = new ArrayList<>(stageBatch.size());
                for (CandleCandidate c : stageBatch) {
                    supportEntries.add(new PlaceEntry(c.wireSupportPos(), tempWireState));
                }
                var res = engine.scheduleFloatingCandleBatchStageSupports(
                        mc, supportEntries, tempItemId, tempBlockId, tempWireState
                );
                if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.STEP_DISPATCHED) {
                    for (CandleCandidate c : stageBatch) {
                        activeTempSupports.add(c.supportPos().immutable());
                        usedPositions.add(c.candlePos());
                        usedPositions.add(c.supportPos());
                    }
                    return;
                }
            }
            if (!creative && firstMissingTempPos != null && activeTempSupports.isEmpty()) {
                recordMissingIfReachable(player, firstMissingTempPos, tempItemId, engine.optimisticSnapshot());
            }
            return;
        }

        // SWAP or creative mode: prefer pipelined multi-candle batches, falling back to single-candle atomic sequence.
        int stagedInWorld = countStagedSupportsInWorld(clientLevel, tempBlock);
        int maxStagedFallback = Math.min(MAX_BATCH_STAGED_SUPPORTS, Math.max(8, batchSizeCap));

        for (List<CandleCandidate> group : groups) {
            if (!engine.canScheduleNewRequests()) {
                break;
            }
            String candleItemId = group.get(0).candleItemId();
            List<CandleCandidate> nonConflicting = collectNonConflicting(group, usedPositions);
            if (nonConflicting.isEmpty()) {
                continue;
            }

            int cursor = 0;
            while (cursor < nonConflicting.size() && engine.canScheduleNewRequests()) {
                int remainingBudget = engine.remainingActionBudgetThisTick();
                int remainingSlots = engine.remainingInFlightCapacity();
                if (remainingSlots < 1 || remainingBudget < 1) {
                    break;
                }

                if (!creative) {
                    int availTempTotal = engine.countItemAvailable(tempItemId);
                    if (availTempTotal < 1) {
                        if (firstMissingTempPos == null) {
                            firstMissingTempPos = nonConflicting.get(cursor).supportPos();
                        }
                        break;
                    }
                    int availCandleTotal = engine.countItemAvailable(candleItemId);
                    if (availCandleTotal < nonConflicting.get(cursor).candleDelta()) {
                        recordMissingIfReachable(player, nonConflicting.get(cursor).candlePos(), candleItemId, engine.optimisticSnapshot());
                        cursor++;
                        continue;
                    }
                }

                boolean holdingTemp = tempItemId.equals(engine.hotbarItemId());
                int batchNeededSlots = creative ? (holdingTemp ? 4 : 5) : 3;
                int batchOverheadCost = creative ? (holdingTemp ? 1 : 2) : 0;
                int maxByBudget = (remainingBudget - batchOverheadCost) / 3;

                List<CandleCandidate> batch = new ArrayList<>();
                int totalDelta = 0;
                if (remainingSlots >= batchNeededSlots && maxByBudget >= 2) {
                    int availTempSlot = creative
                            ? Integer.MAX_VALUE
                            : engine.maxAvailableStackCountForMultiPlace(tempItemId, ItemPredicates.ANY_NON_EMPTY);
                    int availCandleSlot = creative
                            ? Integer.MAX_VALUE
                            : engine.maxAvailableStackCountForMultiPlace(candleItemId, ItemPredicates.ANY_NON_EMPTY);
                    int limit = Math.min(Math.min(batchSizeCap, maxByBudget), availTempSlot);
                    for (int i = cursor; i < nonConflicting.size() && batch.size() < limit; i++) {
                        CandleCandidate c = nonConflicting.get(i);
                        if (!creative && totalDelta + c.candleDelta() > availCandleSlot) {
                            break;
                        }
                        batch.add(c);
                        totalDelta += c.candleDelta();
                    }
                }

                if (batch.size() >= 2) {
                    List<PlaceEntry> supportEntries = new ArrayList<>(batch.size());
                    List<WireBlockPos> supportPositions = new ArrayList<>(batch.size());
                    List<PlaceEntry> candleEntries = new ArrayList<>(batch.size());
                    List<WireBlockPos> candlePositions = new ArrayList<>(batch.size());
                    for (CandleCandidate c : batch) {
                        supportEntries.add(new PlaceEntry(c.wireSupportPos(), tempWireState));
                        supportPositions.add(c.wireSupportPos());
                        candleEntries.add(new PlaceEntry(c.wireCandlePos(), c.candleWireState()));
                        candlePositions.add(c.wireCandlePos());
                    }
                    var res = engine.scheduleFloatingCandleBatchFull(
                            mc,
                            supportEntries,
                            supportPositions,
                            tempItemId,
                            tempBlockId,
                            tempWireState,
                            candleEntries,
                            candlePositions,
                            candleItemId,
                            batch.get(0).candleBlockId(),
                            totalDelta
                    );
                    if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.COMPLETED_ATOMIC) {
                        for (CandleCandidate c : batch) {
                            activeTempSupports.add(c.supportPos().immutable());
                        }
                        markPositionsUsed(batch, usedPositions);
                        dispatchedTempSupportThisTick = true;
                        cursor += batch.size();
                        continue;
                    }
                    if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.STEP_DISPATCHED) {
                        for (CandleCandidate c : batch) {
                            activeTempSupports.add(c.supportPos().immutable());
                        }
                        dispatchedTempSupportThisTick = true;
                        return;
                    }
                }

                // Single-candle atomic sequence (or single staged support if ring/budget too small).
                CandleCandidate single = nonConflicting.get(cursor);
                if (stagedInWorld >= maxStagedFallback && remainingBudget < (creative ? 4 : 3)) {
                    break;
                }
                var res = engine.scheduleFloatingCandleFull(
                        mc,
                        single.wireSupportPos(),
                        tempItemId,
                        tempBlockId,
                        tempWireState,
                        single.wireCandlePos(),
                        single.candleItemId(),
                        single.candleBlockId(),
                        single.candleWireState(),
                        single.candleDelta()
                );
                if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.COMPLETED_ATOMIC) {
                    activeTempSupports.add(single.supportPos().immutable());
                    usedPositions.add(single.candlePos());
                    usedPositions.add(single.supportPos());
                    dispatchedTempSupportThisTick = true;
                    cursor++;
                } else if (res == ClientPrinterStateEngine.FloatingCandleDispatchResult.STEP_DISPATCHED) {
                    activeTempSupports.add(single.supportPos().immutable());
                    usedPositions.add(single.candlePos());
                    usedPositions.add(single.supportPos());
                    dispatchedTempSupportThisTick = true;
                    stagedInWorld++;
                    return;
                } else {
                    break;
                }
            }
        }

        // Only report missing temp support block when none are available AND none are currently active/in-flight.
        if (!creative
                && firstMissingTempPos != null
                && !dispatchedTempSupportThisTick
                && activeTempSupports.isEmpty()) {
            recordMissingIfReachable(player, firstMissingTempPos, tempItemId, engine.optimisticSnapshot());
        }
    }

    private static List<List<CandleCandidate>> groupAndSortCandidates(
            List<CandleCandidate> candidates,
            LocalPlayer player,
            @Nullable String hotbarItemId
    ) {
        Map<String, List<CandleCandidate>> grouped = new LinkedHashMap<>();
        for (CandleCandidate c : candidates) {
            grouped.computeIfAbsent(c.candleItemId(), k -> new ArrayList<>()).add(c);
        }
        Comparator<CandleCandidate> intraGroup = Comparator
                .comparingInt((CandleCandidate c) -> c.candlePos().getY()).reversed()
                .thenComparingDouble(c -> player.distanceToSqr(
                        c.candlePos().getX() + 0.5,
                        c.candlePos().getY() + 0.5,
                        c.candlePos().getZ() + 0.5
                ));
        List<List<CandleCandidate>> groups = new ArrayList<>(grouped.size());
        for (List<CandleCandidate> list : grouped.values()) {
            list.sort(intraGroup);
            groups.add(list);
        }
        groups.sort((a, b) -> {
            boolean aHotbar = hotbarItemId != null && hotbarItemId.equals(a.get(0).candleItemId());
            boolean bHotbar = hotbarItemId != null && hotbarItemId.equals(b.get(0).candleItemId());
            if (aHotbar != bHotbar) {
                return aHotbar ? -1 : 1;
            }
            return Integer.compare(b.size(), a.size());
        });
        return groups;
    }

    private static List<CandleCandidate> collectNonConflicting(
            List<CandleCandidate> group,
            Set<BlockPos> alreadyUsed
    ) {
        List<CandleCandidate> result = new ArrayList<>(group.size());
        Set<BlockPos> localUsed = new HashSet<>(group.size() * 2);
        for (CandleCandidate c : group) {
            if (alreadyUsed.contains(c.candlePos())
                    || alreadyUsed.contains(c.supportPos())
                    || localUsed.contains(c.candlePos())
                    || localUsed.contains(c.supportPos())) {
                continue;
            }
            localUsed.add(c.candlePos());
            localUsed.add(c.supportPos());
            result.add(c);
        }
        return result;
    }

    private static void markPositionsUsed(List<CandleCandidate> batch, Set<BlockPos> usedPositions) {
        for (CandleCandidate c : batch) {
            usedPositions.add(c.candlePos());
            usedPositions.add(c.supportPos());
        }
    }

    private static void recordMissingIfReachable(
            LocalPlayer player,
            BlockPos pos,
            String itemId,
            InventorySnapshot optimistic
    ) {
        if (MissingBlockTracker.get().isWithinReach(player, pos)) {
            MissingBlockTracker.get().recordMissingFromOptimistic(
                    itemId, MissingItemTrackerCore.RequirementKind.ANY, optimistic
            );
        }
    }

    private void cleanupCompletedTempSupportsInternal(
            Minecraft mc,
            ClientLevel level,
            @Nullable Level schematicWorld,
            LocalPlayer player,
            ScanBox reachBox,
            double reachDistance,
            Block tempBlock,
            BlockState tempDefaultState,
            WireBlockState tempWireState,
            ClientPrinterStateEngine engine
    ) {
        if (activeTempSupports.isEmpty()) {
            return;
        }
        LevelReader confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(level);
        List<WireBlockPos> toBreak = new ArrayList<>();
        BlockPos firstBreakPos = null;

        Iterator<BlockPos> it = activeTempSupports.iterator();
        while (it.hasNext()) {
            BlockPos supportPos = it.next();
            WireBlockPos wireSupport = ClientWireConverter.toWireBlockPos(supportPos);
            BlockState state = confirmed.getBlockState(supportPos);
            if (!state.is(tempBlock)) {
                if (!engine.isPosPendingOrCooldown(wireSupport)) {
                    it.remove();
                }
                continue;
            }
            if (!isTempSupportReadyForCleanup(confirmed, schematicWorld, supportPos, engine)) {
                continue;
            }
            if (!reachBox.contains(supportPos.getX(), supportPos.getY(), supportPos.getZ())
                    || !TimeBudgetedAreaScanner.isWithinReach(player, supportPos, reachDistance)) {
                continue;
            }
            if (engine.isPosPendingOrCooldown(wireSupport)) {
                continue;
            }
            if (firstBreakPos == null) {
                firstBreakPos = supportPos;
            }
            toBreak.add(wireSupport);
        }

        if (toBreak.isEmpty() || !engine.canScheduleNewRequests() || firstBreakPos == null) {
            return;
        }

        byte breakHotbar = resolveBreakHotbarSlot(player, level, firstBreakPos, tempDefaultState, engine.printerHotbarSlot());
        int cursor = 0;
        while (cursor < toBreak.size() && engine.canScheduleNewRequests()) {
            int budget = engine.remainingActionBudgetThisTick();
            if (budget <= 0) {
                break;
            }
            int chunkSize = Math.min(PrinterConstants.MAX_BATCH_SIZE, Math.min(budget, toBreak.size() - cursor));
            List<WireBlockPos> chunk = toBreak.subList(cursor, cursor + chunkSize);
            if (!engine.scheduleMultiInstantBreak(mc, breakHotbar, chunk, WireDirection.UP, tempWireState, false, (byte) 0)) {
                break;
            }
            cursor += chunkSize;
        }
    }

    private static byte resolveBreakHotbarSlot(
            LocalPlayer player,
            ClientLevel level,
            BlockPos pos,
            BlockState tempState,
            byte preferredHotbar
    ) {
        if (!player.hasInfiniteMaterials()) {
            return preferredHotbar;
        }
        ItemStack preferredStack = player.getInventory().getItem(preferredHotbar);
        if (preferredStack.canDestroyBlock(tempState, level, pos, player)) {
            return preferredHotbar;
        }
        for (int slot = 0; slot < PrinterConstants.HOTBAR_SLOT_COUNT; slot++) {
            if (player.getInventory().getItem(slot).canDestroyBlock(tempState, level, pos, player)) {
                return (byte) slot;
            }
        }
        return preferredHotbar;
    }

    private static boolean isTempSupportReadyForCleanup(
            LevelReader confirmed,
            @Nullable Level schematicWorld,
            BlockPos supportPos,
            ClientPrinterStateEngine engine
    ) {
        if (!PrinterSettings.get().floatingCandlesEnabled() || schematicWorld == null) {
            return true;
        }
        BlockPos candlePos = supportPos.above();
        if (engine.isPosPendingOrCooldown(candlePos.getX(), candlePos.getY(), candlePos.getZ())) {
            return false;
        }
        BlockState schemAbove = schematicWorld.getBlockState(candlePos);
        if (!(schemAbove.getBlock() instanceof CandleBlock)) {
            return true;
        }
        BlockState worldAbove = confirmed.getBlockState(candlePos);
        if (worldAbove.is(schemAbove.getBlock())
                && worldAbove.getValue(CandleBlock.CANDLES) >= schemAbove.getValue(CandleBlock.CANDLES)) {
            return true;
        }
        return !worldAbove.is(schemAbove.getBlock()) && !worldAbove.isAir() && !worldAbove.canBeReplaced();
    }

    private int countStagedSupportsInWorld(ClientLevel level, Block tempBlock) {
        LevelReader confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(level);
        int count = 0;
        for (BlockPos pos : activeTempSupports) {
            if (confirmed.getBlockState(pos).is(tempBlock)) {
                count++;
            }
        }
        return count;
    }

    private void warnInvalidTempBlock(Minecraft mc, ClientPlatformAdapter platform, String blockId, @Nullable String reason) {
        long now = System.currentTimeMillis();
        if (now - lastWarnMs < WARN_COOLDOWN_MS) {
            return;
        }
        lastWarnMs = now;
        Component msg = Component.literal("[PWT Printer] 浮空蜡烛临时方块 '" + blockId + "' 不合规（"
                + (reason != null ? reason : "不支持") + "），已跳过临时放置");
        platform.showOverlayMessage(mc, msg, false);
        if (mc.player != null) {
            platform.sendChatMessage(mc, msg);
        }
    }

    private static @Nullable Block resolveBlock(String blockId) {
        return ClientWireConverter.resolveBlockOrNull(blockId);
    }
}
