package pwt.litematica.printer.client.mode.bedrock;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ModeHandler;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.mode.mine.SerialVanillaMiner;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.BedrockBreakBlockRules;
import pwt.litematica.printer.common.logic.BedrockResourceReservation;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Survival Bedrock-breaking mode ({@code Bedrock}):
 * Keeps an instant-break piston pickaxe in {@code bedrockHotbarSlot}, places
 * pistons, standing/wall redstone torches, and optional configurable temporary support blocks
 * via offhand, executes headless retraction atomically in a single server tick via
 * {@code AtomicActionSequenceC2S}, and optionally mines whitelisted blocks using the same
 * instant/serial mining pipeline as {@code Mine} mode.
 */
public final class BedrockModeHandler implements ModeHandler {
    private static final long WARN_COOLDOWN_MS = 3000L;
    private static final long RETRY_COOLDOWN_MS = 800L;

    private final TimeBudgetedAreaScanner scanner = new TimeBudgetedAreaScanner();
    private final TimeBudgetedAreaScanner breakBlockScanner = new TimeBudgetedAreaScanner();
    private final SerialVanillaMiner serialMiner = new SerialVanillaMiner();
    private final List<BedrockBreakTask> activeTasks = new ArrayList<>();
    private final Map<BlockPos, Long> retryCooldownUntilMs = new HashMap<>();
    private long lastWarnMs;

    @Override
    public PrinterMode mode() {
        return PrinterMode.BEDROCK;
    }

    @Override
    public void onActivate(Minecraft mc) {
        scanner.reset();
        breakBlockScanner.reset();
        serialMiner.reset(mc);
        activeTasks.clear();
        retryCooldownUntilMs.clear();
    }

    @Override
    public void onDeactivate(Minecraft mc) {
        scanner.reset();
        breakBlockScanner.reset();
        serialMiner.reset(mc);
        activeTasks.clear();
        retryCooldownUntilMs.clear();
    }

    @Override
    public void onTick(Minecraft mc) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) {
            return;
        }
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        if (player.hasInfiniteMaterials()) {
            serialMiner.reset(mc);
            warnOnce(mc, platform, "破基岩模式仅支持生存模式（创造模式已跳过）");
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.canScheduleNewRequests()) {
            return;
        }

        byte bedrockSlot = engine.bedrockHotbarSlot();
        ToolEvaluator.ToolCandidate pickaxe = ToolEvaluator.findBestTool(
                player,
                level,
                engine.optimisticSnapshot(),
                Blocks.PISTON.defaultBlockState(),
                bedrockSlot,
                platform::isPickaxe
        );
        if (pickaxe == null || !ToolEvaluator.isInstantBreakProgress(pickaxe.destroyProgress())) {
            serialMiner.reset(mc);
            warnOnce(mc, platform, "破基岩模式需要可瞬破活塞的镐子（如效率V铁/钻石/下界合金镐或急迫效果）");
            return;
        }

        long tickStartNanos = System.nanoTime();

        // Advance active tasks in priority order (TRIGGER -> PREPARE -> CLEANUP -> WAIT -> BUILD).
        long now = System.currentTimeMillis();
        activeTasks.sort(Comparator.comparingInt(BedrockBreakTask::schedulingPriority).reversed());
        Iterator<BedrockBreakTask> it = activeTasks.iterator();
        while (it.hasNext()) {
            BedrockBreakTask task = it.next();
            task.tick(mc, level, engine, pickaxe);
            if (task.stage() == BedrockBreakTask.Stage.DONE || task.stage() == BedrockBreakTask.Stage.FAILED) {
                if (level.getBlockState(task.bedrockPos()).is(Blocks.BEDROCK)) {
                    retryCooldownUntilMs.put(task.bedrockPos(), now + RETRY_COOLDOWN_MS);
                }
                it.remove();
            }
        }

        Set<WireBlockPos> protectedPositions = new HashSet<>();
        for (BedrockBreakTask task : activeTasks) {
            task.collectProtectedPositions(protectedPositions);
        }

        PrinterSettings settings = PrinterSettings.get();
        ScanBox reachBox = TimeBudgetedAreaScanner.buildReachBox(player, settings.reachDistance());
        if (reachBox == null) {
            serialMiner.reset(mc);
            return;
        }
        List<ScanBox> sourceBoxes = settings.bedrockUseSelection() ? platform.getSelectionBoxes() : List.of(reachBox);
        List<ScanBox> activeBoxes = TimeBudgetedAreaScanner.intersectWithReachAndLayer(
                sourceBoxes,
                reachBox,
                settings.respectRenderLayer(),
                platform
        );
        if (activeBoxes.isEmpty()) {
            serialMiner.reset(mc);
            return;
        }

        boolean breakBlocksEnabled = settings.bedrockBreakBlocksEnabled();
        Set<String> breakWhitelist = settings.bedrockBreakBlockIds();
        List<String> supportBlockIds = settings.bedrockTempSupportBlockIds();

        if (!breakBlocksEnabled || breakWhitelist.isEmpty()) {
            serialMiner.reset(mc);
        } else if (serialMiner.isActive()) {
            BlockPos serialPos = serialMiner.activePos();
            if (!activeTasks.isEmpty() || serialPos == null || !isSerialBreakTargetValid(
                    level, serialPos, activeBoxes, settings, platform, breakWhitelist, supportBlockIds, protectedPositions)) {
                serialMiner.reset(mc);
            } else if (serialMiner.tickActive(mc, level, player, settings.reachDistance())) {
                return;
            }
        }

        int maxConcurrent = settings.bedrockMaxConcurrentTargets();
        if (activeTasks.size() < maxConcurrent && engine.canScheduleNewRequests()) {
            scanAndScheduleBedrockTasks(
                    mc, level, player, engine, platform, settings,
                    reachBox, activeBoxes, pickaxe, supportBlockIds, protectedPositions, now
            );
        }

        if (breakBlocksEnabled && !breakWhitelist.isEmpty() && engine.canScheduleNewRequests()) {
            double elapsedMs = (System.nanoTime() - tickStartNanos) / 1_000_000.0;
            double breakBudgetMs = Math.max(0.25, settings.scanTimeBudgetMs() - elapsedMs);
            scanAndBreakWhitelistedBlocks(
                    mc, level, player, engine, platform, settings,
                    activeBoxes, bedrockSlot, breakBudgetMs, breakWhitelist, supportBlockIds, protectedPositions
            );
        }
    }

    private void scanAndScheduleBedrockTasks(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            ClientPrinterStateEngine engine,
            ClientPlatformAdapter platform,
            PrinterSettings settings,
            ScanBox reachBox,
            List<ScanBox> activeBoxes,
            ToolEvaluator.ToolCandidate pickaxe,
            List<String> supportBlockIds,
            Set<WireBlockPos> protectedPositions,
            long now
    ) {
        var compat = PrinterServerGuard.get().compatFilter();
        List<BedrockLayoutPlanner.TempSupportSpec> validSupportSpecs = new ArrayList<>();
        Set<String> seenSupportItemIds = new HashSet<>();
        String firstInvalidReason = null;
        for (String configuredId : supportBlockIds) {
            BedrockLayoutPlanner.TempSupportSpec spec = BedrockLayoutPlanner.validateTempSupportBlock(
                    player, level, configuredId, pickaxe.nativeStack()
            );
            if (!spec.valid() || spec.block() == null || spec.itemId() == null) {
                if (firstInvalidReason == null && spec.invalidReason() != null) {
                    firstInvalidReason = spec.invalidReason();
                }
                continue;
            }
            if (!compat.isBlockSupported(spec.block()) || !compat.isItemSupportedById(spec.itemId())) {
                if (firstInvalidReason == null) {
                    firstInvalidReason = "26.1.2 服务端不支持该方块或物品";
                }
                continue;
            }
            if (seenSupportItemIds.add(spec.itemId())) {
                validSupportSpecs.add(spec);
            }
        }
        if (!supportBlockIds.isEmpty() && validSupportSpecs.isEmpty()) {
            warnOnce(mc, platform, "破基岩辅助方块均无效（"
                    + (firstInvalidReason != null ? firstInvalidReason : "不支持")
                    + "），将仅使用自然支撑与墙面火把");
        }

        InventorySnapshot optimistic = engine.optimisticSnapshot();
        int totalPistons = countItem(optimistic, "minecraft:piston");
        int totalTorches = countItem(optimistic, "minecraft:redstone_torch");

        Map<String, Integer> supportRemainingByItem = new LinkedHashMap<>();
        for (BedrockLayoutPlanner.TempSupportSpec spec : validSupportSpecs) {
            supportRemainingByItem.put(spec.itemId(), countItem(optimistic, spec.itemId()));
        }
        for (BedrockBreakTask task : activeTasks) {
            String supportItemId = task.layout().supportItemId();
            if (task.layout().needsSupport() && supportItemId != null) {
                int needed = task.remainingSupportsNeeded(level);
                if (needed > 0) {
                    supportRemainingByItem.computeIfPresent(supportItemId, (k, v) -> Math.max(0, v - needed));
                }
            }
        }
        int totalAvailableSupports = 0;
        for (int remaining : supportRemainingByItem.values()) {
            if (remaining > 0) {
                totalAvailableSupports += remaining;
            }
        }

        BedrockResourceReservation reservation = new BedrockResourceReservation(
                totalPistons, totalTorches, totalAvailableSupports
        );
        for (BedrockBreakTask task : activeTasks) {
            reservation.deductInFlight(
                    task.remainingPistonsNeeded(level),
                    task.remainingTorchesNeeded(level),
                    0
            );
        }

        if (!reservation.canReserveNewTask(false)) {
            if (activeTasks.isEmpty()
                    && settings.missingBlockRecordEnabled()
                    && hasBedrockInReach(level, player, activeBoxes, settings, platform)) {
                if (totalPistons < 2) {
                    MissingBlockTracker.get().recordMissingFromOptimistic(
                            "minecraft:piston", MissingItemTrackerCore.RequirementKind.ANY, optimistic
                    );
                }
                if (totalTorches < 1) {
                    MissingBlockTracker.get().recordMissingFromOptimistic(
                            "minecraft:redstone_torch", MissingItemTrackerCore.RequirementKind.ANY, optimistic
                    );
                }
            }
            return;
        }

        Set<WireBlockPos> activeFootprints = new HashSet<>();
        Set<WireBlockPos> activePowerZones = new HashSet<>();
        Set<WireBlockPos> activeSensitiveZones = new HashSet<>();
        Set<BlockPos> activeTargets = new HashSet<>();
        for (BedrockBreakTask task : activeTasks) {
            activeFootprints.addAll(task.footprint());
            activePowerZones.addAll(task.powerZone());
            activeSensitiveZones.addAll(task.pistonSensitiveZone());
            activeTargets.add(task.bedrockPos());
        }

        int maxConcurrent = settings.bedrockMaxConcurrentTargets();
        TimeBudgetedAreaScanner.ScanOrder scanOrder = chooseScanOrder(player, activeBoxes, settings.bedrockAllowDownward());
        boolean protectVoidFloor = settings.bedrockProtectVoidFloor();
        int minWorldY = level.getMinY();

        scanner.scan(activeBoxes, settings.scanTimeBudgetMs(), scanOrder, pos -> {
            if (activeTasks.size() >= maxConcurrent
                    || !engine.canScheduleNewRequests()
                    || !reservation.canReserveNewTask(false)) {
                return false;
            }
            if (protectVoidFloor && pos.getY() <= minWorldY) {
                return true;
            }
            if (settings.respectRenderLayer() && !platform.isPositionWithinRenderLayer(pos)) {
                return true;
            }
            if (!level.getBlockState(pos).is(Blocks.BEDROCK)) {
                return true;
            }
            if (activeTargets.contains(pos)) {
                return true;
            }
            Long until = retryCooldownUntilMs.get(pos);
            if (until != null) {
                if (now < until) {
                    return true;
                }
                retryCooldownUntilMs.remove(pos);
            }
            if (engine.isPosPendingOrCooldown(ClientWireConverter.toWireBlockPos(pos))) {
                return true;
            }

            List<BedrockLayoutPlanner.TempSupportSpec> availableSupportsNow = filterAvailableSupportSpecs(
                    validSupportSpecs, supportRemainingByItem
            );
            BedrockLayoutPlanner.BedrockLayout layout = BedrockLayoutPlanner.planBestLayout(
                    player,
                    level,
                    pos,
                    reachBox,
                    settings.bedrockAllowHorizontal(),
                    settings.bedrockAllowDownward(),
                    availableSupportsNow,
                    activeFootprints,
                    activePowerZones,
                    activeSensitiveZones
            );
            if (layout != null && reservation.tryReserveNewTask(layout.needsSupport())) {
                if (layout.needsSupport() && layout.supportItemId() != null) {
                    supportRemainingByItem.computeIfPresent(layout.supportItemId(), (k, v) -> Math.max(0, v - 1));
                }
                BedrockBreakTask task = new BedrockBreakTask(layout);
                activeTasks.add(task);
                activeTargets.add(task.bedrockPos());
                activeFootprints.addAll(task.footprint());
                activePowerZones.addAll(task.powerZone());
                activeSensitiveZones.addAll(task.pistonSensitiveZone());
                task.collectProtectedPositions(protectedPositions);
                task.tick(mc, level, engine, pickaxe);
            }
            return true;
        });
    }

    private void scanAndBreakWhitelistedBlocks(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            ClientPrinterStateEngine engine,
            ClientPlatformAdapter platform,
            PrinterSettings settings,
            List<ScanBox> activeBoxes,
            byte bedrockSlot,
            double breakBudgetMs,
            Set<String> breakWhitelist,
            List<String> supportBlockIds,
            Set<WireBlockPos> protectedPositions
    ) {
        boolean autoTool = settings.mineAutoToolSwitch();
        boolean allowNonInstant = settings.mineAllowNonInstant();
        byte mineHotbar = engine.mineHotbarSlot();
        boolean bedrockSlotBusy = (mineHotbar == bedrockSlot) && anyActiveTaskNeedsPickaxe(activeTasks);

        final BlockPos[] fallbackNonInstant = {null};
        final double[] fallbackDistSqr = {Double.MAX_VALUE};

        breakBlockScanner.scan(activeBoxes, breakBudgetMs, TimeBudgetedAreaScanner.ScanOrder.TOP_DOWN, pos -> {
            if (!engine.canScheduleNewRequests()) {
                return false;
            }
            if (settings.respectRenderLayer() && !platform.isPositionWithinRenderLayer(pos)) {
                return true;
            }
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.getBlock() instanceof LiquidBlock) {
                return true;
            }
            if (state.getBlock().defaultDestroyTime() < 0.0F) {
                return true;
            }
            String blockId = ClientWireConverter.getBlockId(state.getBlock());
            if (!BedrockBreakBlockRules.shouldBreakInBedrockMode(blockId, breakWhitelist, supportBlockIds)) {
                return true;
            }
            WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(pos);
            if (protectedPositions.contains(wirePos) || engine.isPosPendingOrCooldown(wirePos)) {
                return true;
            }

            ToolEvaluator.ToolCandidate candidate = autoTool
                    ? ToolEvaluator.findBestTool(player, level, engine.optimisticSnapshot(), state, mineHotbar, s -> true)
                    : ToolEvaluator.evaluateSlotCandidate(player, level, state, engine.optimisticSnapshot(), mineHotbar);
            if (candidate == null) {
                return true;
            }

            if (ToolEvaluator.isInstantBreakProgress(candidate.destroyProgress())) {
                if (autoTool) {
                    if (bedrockSlotBusy && !matchesHotbarTool(engine.optimisticSnapshot(), mineHotbar, candidate)) {
                        return true;
                    }
                    ClientPrinterStateEngine.EnsureResult ensured = engine.ensureItemInHotbar(
                            mc, mineHotbar, candidate.itemId(), candidate.durabilityPredicate()
                    );
                    if (ensured == ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
                        engine.scheduleInstantBreak(
                                mc,
                                mineHotbar,
                                wirePos,
                                WireDirection.UP,
                                ClientWireConverter.toWireBlockState(state),
                                true,
                                PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                        );
                    } else if (ensured == ClientPrinterStateEngine.EnsureResult.SWAPPED_ENQUEUED) {
                        return false;
                    }
                } else {
                    engine.scheduleInstantBreak(
                            mc,
                            mineHotbar,
                            wirePos,
                            WireDirection.UP,
                            ClientWireConverter.toWireBlockState(state),
                            true,
                            PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                    );
                }
                return engine.canScheduleNewRequests();
            }

            if (allowNonInstant) {
                double distSqr = player.getEyePosition().distanceToSqr(
                        pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5
                );
                if (distSqr < fallbackDistSqr[0]) {
                    fallbackDistSqr[0] = distSqr;
                    fallbackNonInstant[0] = pos.immutable();
                }
            }
            return true;
        });

        if (allowNonInstant
                && fallbackNonInstant[0] != null
                && activeTasks.isEmpty()
                && !engine.hasInFlightRequests()) {
            serialMiner.beginTarget(mc, level, player, fallbackNonInstant[0]);
        }
    }

    private static List<BedrockLayoutPlanner.TempSupportSpec> filterAvailableSupportSpecs(
            List<BedrockLayoutPlanner.TempSupportSpec> specs,
            Map<String, Integer> supportRemainingByItem
    ) {
        if (specs.isEmpty()) {
            return List.of();
        }
        List<BedrockLayoutPlanner.TempSupportSpec> available = new ArrayList<>(specs.size());
        for (BedrockLayoutPlanner.TempSupportSpec spec : specs) {
            if (spec.itemId() != null && supportRemainingByItem.getOrDefault(spec.itemId(), 0) >= 1) {
                available.add(spec);
            }
        }
        return available;
    }

    private static boolean anyActiveTaskNeedsPickaxe(List<BedrockBreakTask> tasks) {
        for (BedrockBreakTask task : tasks) {
            if (task.needsPickaxeInBedrockSlot()) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesHotbarTool(
            InventorySnapshot snapshot,
            byte hotbarSlot,
            ToolEvaluator.ToolCandidate candidate
    ) {
        WireItemStack stack = snapshot.getPlayerStack(hotbarSlot);
        return !stack.empty()
                && candidate.itemId().equals(stack.itemId())
                && candidate.durabilityPredicate().test(stack);
    }

    private static boolean isSerialBreakTargetValid(
            ClientLevel level,
            BlockPos pos,
            List<ScanBox> activeBoxes,
            PrinterSettings settings,
            ClientPlatformAdapter platform,
            Set<String> breakWhitelist,
            List<String> supportBlockIds,
            Set<WireBlockPos> protectedPositions
    ) {
        if (!isInsideAnyBox(activeBoxes, pos)) {
            return false;
        }
        if (settings.respectRenderLayer() && !platform.isPositionWithinRenderLayer(pos)) {
            return false;
        }
        if (protectedPositions.contains(ClientWireConverter.toWireBlockPos(pos))) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.getBlock() instanceof LiquidBlock || state.getBlock().defaultDestroyTime() < 0.0F) {
            return false;
        }
        String blockId = ClientWireConverter.getBlockId(state.getBlock());
        return BedrockBreakBlockRules.shouldBreakInBedrockMode(blockId, breakWhitelist, supportBlockIds);
    }

    private static boolean isInsideAnyBox(List<ScanBox> boxes, BlockPos pos) {
        for (ScanBox box : boxes) {
            if (box.contains(pos.getX(), pos.getY(), pos.getZ())) {
                return true;
            }
        }
        return false;
    }

    private static TimeBudgetedAreaScanner.ScanOrder chooseScanOrder(
            LocalPlayer player,
            List<ScanBox> boxes,
            boolean allowDownward
    ) {
        if (!allowDownward || boxes.isEmpty()) {
            return TimeBudgetedAreaScanner.ScanOrder.TOP_DOWN;
        }
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (ScanBox box : boxes) {
            minY = Math.min(minY, box.minY());
            maxY = Math.max(maxY, box.maxY());
        }
        double midY = (minY + maxY) * 0.5;
        return player.getEyeY() < midY
                ? TimeBudgetedAreaScanner.ScanOrder.BOTTOM_UP
                : TimeBudgetedAreaScanner.ScanOrder.TOP_DOWN;
    }

    private void warnOnce(Minecraft mc, ClientPlatformAdapter platform, String message) {
        long now = System.currentTimeMillis();
        if (now - lastWarnMs < WARN_COOLDOWN_MS) {
            return;
        }
        lastWarnMs = now;
        platform.showOverlayMessage(mc, Component.literal("[PWT Printer] " + message), false);
    }

    private static boolean hasBedrockInReach(
            ClientLevel level,
            LocalPlayer player,
            List<ScanBox> activeBoxes,
            PrinterSettings settings,
            ClientPlatformAdapter platform
    ) {
        boolean checkLayer = settings.respectRenderLayer();
        boolean protectVoidFloor = settings.bedrockProtectVoidFloor();
        int minWorldY = level.getMinY();
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        for (ScanBox box : activeBoxes) {
            for (int y = box.maxY(); y >= box.minY(); y--) {
                if (protectVoidFloor && y <= minWorldY) {
                    continue;
                }
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        mutable.set(x, y, z);
                        if (checkLayer && !platform.isPositionWithinRenderLayer(mutable)) {
                            continue;
                        }
                        if (!MissingBlockTracker.get().isWithinReach(player, mutable)) {
                            continue;
                        }
                        if (level.getBlockState(mutable).is(Blocks.BEDROCK)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static int countItem(InventorySnapshot snapshot, String itemId) {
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
