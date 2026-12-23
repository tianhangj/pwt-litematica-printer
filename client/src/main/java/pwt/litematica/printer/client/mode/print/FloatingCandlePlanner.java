package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CandleBlock;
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
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.logic.FloatingCandleColumnPolicy;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Floating-candle placement planner:
 * - Validates temporary support block (instant break {@code destroyTime == 0.0F} and {@code UP/CENTER} sturdy).
 * - Scans only reach-intersected X/Z columns (preserving full upper Y for {@code ENTIRE_SCHEMATIC} or clamped Y for
 *   {@code RENDER_LAYER}), eliminating large-schematic scan truncation and full-volume lag spikes.
 * - Executes single-tick atomic sequences ({@code place support -> place candle -> instant-break support}) when
 *   eligible, and safely stages across ticks for {@code RETURN_FIRST} / creative pick without losing column blocking
 *   or leaving orphaned temporary supports.
 */
public final class FloatingCandlePlanner {
    public record TempSupportValidation(boolean valid, @Nullable Block block, @Nullable String reason) {
    }

    private static final long WARN_COOLDOWN_MS = 4000L;
    private static final long SCOPE_RESCAN_INTERVAL_MS = 500L;
    private static final int MAX_CONCURRENT_STAGED_SUPPORTS = 4;

    private final Set<BlockPos> activeTempSupports = new LinkedHashSet<>();
    private final List<BlockPos> incompleteCandlesInScope = new ArrayList<>();
    private final Set<BlockPos> incompleteCandleSet = new HashSet<>();
    private FloatingCandleColumnPolicy columnPolicy = new FloatingCandleColumnPolicy(List.of());
    private List<ScanBox> cachedScopeBoxes = List.of();
    private boolean cachedScopeValid;
    private long lastFullScopeScanMs;
    private long lastWarnMs;

    public void reset() {
        activeTempSupports.clear();
        incompleteCandlesInScope.clear();
        incompleteCandleSet.clear();
        columnPolicy = new FloatingCandleColumnPolicy(List.of());
        cachedScopeBoxes = List.of();
        cachedScopeValid = false;
        lastFullScopeScanMs = 0L;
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
        if (!PrinterSettings.get().floatingCandlesEnabled()
                || clientLevel == null
                || schematicWorld == null
                || reachBox == null) {
            incompleteCandlesInScope.clear();
            incompleteCandleSet.clear();
            columnPolicy = new FloatingCandleColumnPolicy(List.of());
            cachedScopeBoxes = List.of();
            cachedScopeValid = false;
            return;
        }

        List<ScanBox> rawBoxes = platform.getSchematicPlacementBoxes();
        boolean clampToLayer = PrinterSettings.get().floatingCandleScanScope()
                == PrinterSettings.FloatingCandleScanScope.RENDER_LAYER;
        List<ScanBox> scopeBoxes = new ArrayList<>(rawBoxes.size());
        for (ScanBox rawBox : rawBoxes) {
            ScanBox box = clampToLayer ? platform.clampToRenderLayer(rawBox) : rawBox;
            if (box != null) {
                scopeBoxes.add(box);
            }
        }

        List<ScanBox> columnBoxes = FloatingCandleColumnPolicy.computeReachColumnBoxes(scopeBoxes, reachBox);
        long now = System.currentTimeMillis();
        if (cachedScopeValid
                && columnBoxes.equals(cachedScopeBoxes)
                && (now - lastFullScopeScanMs) < SCOPE_RESCAN_INTERVAL_MS) {
            if (!incompleteCandlesInScope.isEmpty()) {
                revalidateCachedCandles(clientLevel, schematicWorld);
            }
            return;
        }

        incompleteCandlesInScope.clear();
        incompleteCandleSet.clear();
        cachedScopeBoxes = List.copyOf(columnBoxes);
        cachedScopeValid = true;
        lastFullScopeScanMs = now;

        List<WireBlockPos> wireCandles = new ArrayList<>();
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();

        for (ScanBox box : columnBoxes) {
            for (int y = box.maxY(); y >= box.minY(); y--) {
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        mutable.set(x, y, z);
                        if (isIncompleteFloatingCandle(clientLevel, schematicWorld, mutable)) {
                            BlockPos immutable = mutable.immutable();
                            if (incompleteCandleSet.add(immutable)) {
                                incompleteCandlesInScope.add(immutable);
                                wireCandles.add(ClientWireConverter.toWireBlockPos(immutable));
                            }
                        }
                    }
                }
            }
        }
        columnPolicy = new FloatingCandleColumnPolicy(wireCandles);
    }

    private void revalidateCachedCandles(ClientLevel clientLevel, Level schematicWorld) {
        List<WireBlockPos> wireCandles = new ArrayList<>(incompleteCandlesInScope.size());
        Iterator<BlockPos> it = incompleteCandlesInScope.iterator();
        boolean changed = false;
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (isIncompleteFloatingCandle(clientLevel, schematicWorld, pos)) {
                wireCandles.add(ClientWireConverter.toWireBlockPos(pos));
            } else {
                it.remove();
                incompleteCandleSet.remove(pos);
                changed = true;
            }
        }
        if (changed) {
            columnPolicy = new FloatingCandleColumnPolicy(wireCandles);
        }
    }

    private boolean isIncompleteFloatingCandle(ClientLevel clientLevel, Level schematicWorld, BlockPos pos) {
        BlockState schemState = schematicWorld.getBlockState(pos);
        if (!(schemState.getBlock() instanceof CandleBlock)) {
            return false;
        }
        BlockState worldState = clientLevel.getBlockState(pos);
        if (worldState.is(schemState.getBlock())
                && worldState.getValue(CandleBlock.CANDLES) >= schemState.getValue(CandleBlock.CANDLES)) {
            return false;
        }
        if (!worldState.is(schemState.getBlock()) && !worldState.isAir() && !worldState.canBeReplaced()) {
            return false;
        }
        BlockPos belowPos = pos.below();
        BlockState schemBelow = schematicWorld.getBlockState(belowPos);
        if (schemBelow.isFaceSturdy(schematicWorld, belowPos, Direction.UP, SupportType.CENTER)) {
            return false;
        }
        if (activeTempSupports.contains(belowPos)) {
            return true;
        }
        var confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(clientLevel);
        BlockState worldBelow = confirmed.getBlockState(belowPos);
        return !worldBelow.isFaceSturdy(confirmed, belowPos, Direction.UP, SupportType.CENTER);
    }

    public boolean isBlockedForNormalPlacement(ClientLevel clientLevel, BlockPos pos, BlockState schematicState) {
        if (activeTempSupports.contains(pos)) {
            return true;
        }
        if (!PrinterSettings.get().floatingCandlesEnabled()) {
            return false;
        }
        if (incompleteCandleSet.contains(pos)) {
            return true;
        }
        if (columnPolicy.isEmpty()) {
            return false;
        }
        boolean canSupportAbove = schematicState.isFaceSturdy(clientLevel, pos, Direction.UP, SupportType.CENTER);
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
                tempBlock, tempWireState, ClientPrinterStateEngine.get()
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
                tempBlock, tempWireState, engine
        );

        if (incompleteCandlesInScope.isEmpty() || !engine.canScheduleNewRequests()) {
            return;
        }

        boolean respectRenderLayer = settings.respectRenderLayer();
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos candlePos : incompleteCandlesInScope) {
            if (reachBox.contains(candlePos.getX(), candlePos.getY(), candlePos.getZ())
                    && TimeBudgetedAreaScanner.isWithinReach(player, candlePos, reachDistance)
                    && (!respectRenderLayer || platform.isPositionWithinRenderLayer(candlePos))
                    && columnPolicy.isHighestIncompleteCandleInColumn(candlePos.getX(), candlePos.getY(), candlePos.getZ())) {
                candidates.add(candlePos);
            }
        }
        if (candidates.isEmpty()) {
            return;
        }

        OptimisticBlockPlacementTracker optimisticTracker = OptimisticBlockPlacementTracker.get();
        // Prioritize candles whose confirmed temporary support is already placed, then top-down, then nearest.
        candidates.sort(Comparator
                .comparing((BlockPos p) -> !optimisticTracker.getConfirmedBlockState(clientLevel, p.below()).is(tempBlock))
                .thenComparing(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed())
                .thenComparingDouble(p -> player.distanceToSqr(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5)));

        boolean creative = player.hasInfiniteMaterials();
        var compat = PrinterServerGuard.get().compatFilter();
        CollisionContext collisionContext = CollisionContext.placementContext(player);
        int stagedInWorld = countStagedSupportsInWorld(clientLevel, tempBlock);

        for (BlockPos candlePos : candidates) {
            if (!engine.canScheduleNewRequests()) {
                break;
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
            if (!(schemCandle.getBlock() instanceof CandleBlock)) {
                continue;
            }
            if (!compat.isBlockSupported(schemCandle.getBlock()) || !compat.isBlockSupported(tempBlock)) {
                continue;
            }

            BlockState worldCandle = clientLevel.getBlockState(candlePos);
            ClientMultiItemRules.StackPlan candlePlan = ClientMultiItemRules.evaluate(worldCandle, schemCandle);
            if (!candlePlan.valid() || candlePlan.delta() <= 0) {
                continue;
            }
            if (!worldCandle.is(schemCandle.getBlock()) && !worldCandle.isAir() && !worldCandle.canBeReplaced()) {
                continue;
            }

            Item candleItem = schemCandle.getBlock().asItem();
            if (candleItem == Items.AIR || !compat.isItemSupported(candleItem) || !compat.isItemSupported(tempItem)) {
                continue;
            }
            String candleItemId = ClientWireConverter.getItemId(candleItem);
            String candleBlockId = ClientWireConverter.getBlockId(schemCandle.getBlock());
            WireBlockState candleWireState = ClientWireConverter.toWireBlockState(schemCandle);

            BlockState worldSupport = optimisticTracker.getConfirmedBlockState(clientLevel, supportPos);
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

            InventorySnapshot optimistic = engine.optimisticSnapshot();
            if (!creative) {
                boolean missingTemp = !supportAlreadyPlaced && countAvailable(optimistic, tempItemId) < 1;
                boolean missingCandle = countAvailable(optimistic, candleItemId) < candlePlan.delta();
                if (missingTemp && MissingBlockTracker.get().isWithinReach(player, supportPos)) {
                    MissingBlockTracker.get().recordMissingFromOptimistic(
                            tempItemId, MissingItemTrackerCore.RequirementKind.ANY, optimistic
                    );
                }
                if (missingCandle && MissingBlockTracker.get().isWithinReach(player, candlePos)) {
                    MissingBlockTracker.get().recordMissingFromOptimistic(
                            candleItemId, MissingItemTrackerCore.RequirementKind.ANY, optimistic
                    );
                }
                if (missingTemp || missingCandle) {
                    continue;
                }
            }

            if (supportAlreadyPlaced) {
                activeTempSupports.add(supportPos.immutable());
                var result = engine.scheduleFloatingCandleFinish(
                        mc,
                        wireSupportPos,
                        tempWireState,
                        wireCandlePos,
                        candleItemId,
                        candleBlockId,
                        candleWireState,
                        candlePlan.delta()
                );
                if (result == ClientPrinterStateEngine.FloatingCandleDispatchResult.STEP_DISPATCHED) {
                    break;
                }
            } else {
                if (stagedInWorld >= MAX_CONCURRENT_STAGED_SUPPORTS) {
                    continue;
                }
                var result = engine.scheduleFloatingCandleFull(
                        mc,
                        wireSupportPos,
                        tempItemId,
                        tempBlockId,
                        tempWireState,
                        wireCandlePos,
                        candleItemId,
                        candleBlockId,
                        candleWireState,
                        candlePlan.delta()
                );
                if (result == ClientPrinterStateEngine.FloatingCandleDispatchResult.COMPLETED_ATOMIC) {
                    activeTempSupports.add(supportPos.immutable());
                } else if (result == ClientPrinterStateEngine.FloatingCandleDispatchResult.STEP_DISPATCHED) {
                    activeTempSupports.add(supportPos.immutable());
                    stagedInWorld++;
                    break;
                }
            }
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
            WireBlockState tempWireState,
            ClientPrinterStateEngine engine
    ) {
        Iterator<BlockPos> it = activeTempSupports.iterator();
        while (it.hasNext()) {
            BlockPos supportPos = it.next();
            WireBlockPos wireSupport = ClientWireConverter.toWireBlockPos(supportPos);
            BlockState state = level.getBlockState(supportPos);
            if (!state.is(tempBlock)) {
                if (!engine.isPosPendingOrCooldown(wireSupport)) {
                    it.remove();
                }
                continue;
            }
            if (!isTempSupportReadyForCleanup(level, schematicWorld, supportPos)) {
                continue;
            }
            if (!reachBox.contains(supportPos.getX(), supportPos.getY(), supportPos.getZ())
                    || !TimeBudgetedAreaScanner.isWithinReach(player, supportPos, reachDistance)) {
                continue;
            }
            if (engine.isPosPendingOrCooldown(wireSupport) || !engine.canScheduleNewRequests()) {
                continue;
            }
            engine.scheduleInstantBreak(
                    mc,
                    engine.printerHotbarSlot(),
                    wireSupport,
                    WireDirection.UP,
                    tempWireState,
                    false
            );
        }
    }

    private static boolean isTempSupportReadyForCleanup(
            ClientLevel level,
            @Nullable Level schematicWorld,
            BlockPos supportPos
    ) {
        if (!PrinterSettings.get().floatingCandlesEnabled() || schematicWorld == null) {
            return true;
        }
        BlockPos candlePos = supportPos.above();
        BlockState schemAbove = schematicWorld.getBlockState(candlePos);
        if (!(schemAbove.getBlock() instanceof CandleBlock)) {
            return true;
        }
        BlockState worldAbove = level.getBlockState(candlePos);
        if (worldAbove.is(schemAbove.getBlock())
                && worldAbove.getValue(CandleBlock.CANDLES) >= schemAbove.getValue(CandleBlock.CANDLES)) {
            return true;
        }
        return !worldAbove.is(schemAbove.getBlock()) && !worldAbove.isAir() && !worldAbove.canBeReplaced();
    }

    private int countStagedSupportsInWorld(ClientLevel level, Block tempBlock) {
        int count = 0;
        for (BlockPos pos : activeTempSupports) {
            if (level.getBlockState(pos).is(tempBlock)) {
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
        var id = net.minecraft.resources.Identifier.tryParse(blockId);
        if (id == null || !net.minecraft.core.registries.BuiltInRegistries.BLOCK.containsKey(id)) {
            return null;
        }
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(id);
    }

    private static int countAvailable(InventorySnapshot snapshot, String itemId) {
        int total = 0;
        for (InventorySnapshot.SlotEntry entry : snapshot.allEntries()) {
            WireItemStack stack = entry.stack();
            if (!stack.empty() && itemId.equals(stack.itemId())) {
                total += stack.count();
            }
        }
        return total;
    }
}
