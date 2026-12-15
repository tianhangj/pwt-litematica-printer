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
import pwt.litematica.printer.common.logic.FloatingCandleColumnPolicy;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Floating-candle placement planner:
 * - Validates temporary support block (instant break {@code destroyTime == 0.0F} and {@code UP/CENTER} sturdy).
 * - Scans {@code RENDER_LAYER} or {@code ENTIRE_SCHEMATIC} and enforces top-down column blocking.
 * - Executes 3-step pipeline: place temp support -> place candle -> {@code VerifiedInstantBreak} temp support.
 */
public final class FloatingCandlePlanner {
    public record TempSupportValidation(boolean valid, @Nullable Block block, @Nullable String reason) {
    }

    private static final long WARN_COOLDOWN_MS = 4000L;
    private static final long FULL_SCOPE_RESCAN_INTERVAL_MS = 1000L;
    private static final int MAX_SCOPE_SCAN_VOLUME = 512_000;

    private final Set<BlockPos> activeTempSupports = new LinkedHashSet<>();
    private final List<BlockPos> incompleteCandlesInScope = new ArrayList<>();
    private FloatingCandleColumnPolicy columnPolicy = new FloatingCandleColumnPolicy(List.of());
    private List<ScanBox> cachedScopeBoxes = List.of();
    private boolean cachedScopeValid;
    private long lastFullScopeScanMs;
    private long lastWarnMs;

    public void reset() {
        activeTempSupports.clear();
        incompleteCandlesInScope.clear();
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

    public void refreshScope(ClientLevel clientLevel, Level schematicWorld, ClientPlatformAdapter platform) {
        if (!PrinterSettings.get().floatingCandlesEnabled() || clientLevel == null || schematicWorld == null) {
            incompleteCandlesInScope.clear();
            columnPolicy = new FloatingCandleColumnPolicy(List.of());
            cachedScopeBoxes = List.of();
            cachedScopeValid = false;
            return;
        }

        List<ScanBox> rawBoxes = platform.getSchematicPlacementBoxes();
        boolean clampToLayer = PrinterSettings.get().floatingCandleScanScope() == PrinterSettings.FloatingCandleScanScope.RENDER_LAYER;
        List<ScanBox> effectiveBoxes = new ArrayList<>(rawBoxes.size());
        for (ScanBox rawBox : rawBoxes) {
            ScanBox box = clampToLayer ? platform.clampToRenderLayer(rawBox) : rawBox;
            if (box != null) {
                effectiveBoxes.add(box);
            }
        }

        long now = System.currentTimeMillis();
        if (cachedScopeValid
                && effectiveBoxes.equals(cachedScopeBoxes)
                && (now - lastFullScopeScanMs) < FULL_SCOPE_RESCAN_INTERVAL_MS) {
            if (!incompleteCandlesInScope.isEmpty()) {
                revalidateCachedCandles(clientLevel, schematicWorld);
            }
            return;
        }

        incompleteCandlesInScope.clear();
        cachedScopeBoxes = List.copyOf(effectiveBoxes);
        cachedScopeValid = true;
        lastFullScopeScanMs = now;

        List<WireBlockPos> wireCandles = new ArrayList<>();
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        int visited = 0;

        for (ScanBox box : effectiveBoxes) {
            for (int y = box.maxY(); y >= box.minY(); y--) {
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        if (++visited > MAX_SCOPE_SCAN_VOLUME) {
                            columnPolicy = new FloatingCandleColumnPolicy(wireCandles);
                            return;
                        }
                        mutable.set(x, y, z);
                        if (isIncompleteFloatingCandle(clientLevel, schematicWorld, mutable)) {
                            BlockPos immutable = mutable.immutable();
                            incompleteCandlesInScope.add(immutable);
                            wireCandles.add(ClientWireConverter.toWireBlockPos(immutable));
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
                changed = true;
            }
        }
        if (changed) {
            columnPolicy = new FloatingCandleColumnPolicy(wireCandles);
        }
    }

    private static boolean isIncompleteFloatingCandle(ClientLevel clientLevel, Level schematicWorld, BlockPos pos) {
        BlockState schemState = schematicWorld.getBlockState(pos);
        if (!(schemState.getBlock() instanceof CandleBlock)) {
            return false;
        }
        BlockState worldState = clientLevel.getBlockState(pos);
        if (worldState.is(schemState.getBlock())
                && worldState.getValue(CandleBlock.CANDLES) >= schemState.getValue(CandleBlock.CANDLES)) {
            return false;
        }
        BlockPos belowPos = pos.below();
        BlockState worldBelow = clientLevel.getBlockState(belowPos);
        BlockState schemBelow = schematicWorld.getBlockState(belowPos);
        boolean worldSupports = worldBelow.isFaceSturdy(clientLevel, belowPos, Direction.UP, SupportType.CENTER);
        boolean schemSupports = schemBelow.isFaceSturdy(schematicWorld, belowPos, Direction.UP, SupportType.CENTER);
        return !worldSupports && !schemSupports;
    }

    public boolean isBlockedForNormalPlacement(ClientLevel clientLevel, BlockPos pos, BlockState schematicState) {
        if (!PrinterSettings.get().floatingCandlesEnabled() || columnPolicy.isEmpty()) {
            return false;
        }
        boolean canSupportAbove = schematicState.isFaceSturdy(clientLevel, pos, Direction.UP, SupportType.CENTER);
        return columnPolicy.isPlacementBlockedByFloatingCandle(pos.getX(), pos.getY(), pos.getZ(), canSupportAbove);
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
        if (!PrinterSettings.get().floatingCandlesEnabled()) {
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.canScheduleNewRequests()) {
            return;
        }

        String tempBlockId = PrinterSettings.get().floatingCandleTempBlockId();
        Block tempBlock = resolveBlock(tempBlockId);
        TempSupportValidation validation = validateTempSupportBlock(tempBlock);
        if (!validation.valid() || tempBlock == null) {
            warnInvalidTempBlock(mc, platform, tempBlockId, validation.reason());
            return;
        }

        Item tempItem = tempBlock.asItem();
        String tempItemId = ClientWireConverter.getItemId(tempItem);
        WireBlockState tempWireState = ClientWireConverter.toWireBlockState(tempBlock.defaultBlockState());

        cleanupCompletedTempSupports(mc, clientLevel, player, reachBox, reachDistance, tempBlock, tempWireState, engine);

        if (incompleteCandlesInScope.isEmpty() || !engine.canScheduleNewRequests()) {
            return;
        }

        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos candlePos : incompleteCandlesInScope) {
            if (reachBox.contains(candlePos.getX(), candlePos.getY(), candlePos.getZ())
                    && TimeBudgetedAreaScanner.isWithinReach(player, candlePos, reachDistance)
                    && columnPolicy.isHighestIncompleteCandleInColumn(candlePos.getX(), candlePos.getY(), candlePos.getZ())) {
                candidates.add(candlePos);
            }
        }
        candidates.sort(Comparator
                .comparingInt((BlockPos p) -> p.getY()).reversed()
                .thenComparingDouble(p -> player.distanceToSqr(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5)));

        boolean creative = player.hasInfiniteMaterials();
        int requiredSlots = Math.min(
                (engine.scheduleMode() == ScheduleMode.RETURN_FIRST || creative) ? 5 : 3,
                Math.max(1, engine.maxInFlightRequests())
        );
        var compat = PrinterServerGuard.get().compatFilter();

        for (BlockPos candlePos : candidates) {
            if (!engine.canEnqueueCount(requiredSlots)) {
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

            Item candleItem = schemCandle.getBlock().asItem();
            if (candleItem == Items.AIR) {
                continue;
            }
            String candleItemId = ClientWireConverter.getItemId(candleItem);
            String candleBlockId = ClientWireConverter.getBlockId(schemCandle.getBlock());
            WireBlockState candleWireState = ClientWireConverter.toWireBlockState(schemCandle);

            BlockState worldSupport = clientLevel.getBlockState(supportPos);
            boolean supportAlreadyPlaced = worldSupport.is(tempBlock);
            if (!supportAlreadyPlaced && !worldSupport.isAir() && !worldSupport.canBeReplaced()) {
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

            if (!supportAlreadyPlaced) {
                if (!engine.schedulePlace(
                        mc, wireSupportPos, tempItemId, tempBlockId, tempWireState,
                        (byte) 0, 1, ItemPredicates.ANY_NON_EMPTY)) {
                    continue;
                }
                activeTempSupports.add(supportPos.immutable());
            }

            if (!engine.schedulePlace(
                    mc, wireCandlePos, candleItemId, candleBlockId, candleWireState,
                    (byte) 0, candlePlan.delta(), ItemPredicates.ANY_NON_EMPTY)) {
                continue;
            }

            engine.scheduleInstantBreak(
                    mc,
                    engine.printerHotbarSlot(),
                    wireSupportPos,
                    WireDirection.UP,
                    tempWireState,
                    false
            );
            activeTempSupports.add(supportPos.immutable());
        }
    }

    private void cleanupCompletedTempSupports(
            Minecraft mc,
            ClientLevel level,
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
            BlockState state = level.getBlockState(supportPos);
            if (!state.is(tempBlock)) {
                if (state.isAir()) {
                    it.remove();
                }
                continue;
            }
            BlockState above = level.getBlockState(supportPos.above());
            if (!(above.getBlock() instanceof CandleBlock)) {
                continue;
            }
            if (!reachBox.contains(supportPos.getX(), supportPos.getY(), supportPos.getZ())
                    || !TimeBudgetedAreaScanner.isWithinReach(player, supportPos, reachDistance)) {
                continue;
            }
            WireBlockPos wireSupport = ClientWireConverter.toWireBlockPos(supportPos);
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
