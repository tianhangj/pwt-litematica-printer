package pwt.litematica.printer.client.mode.bedrock;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ModeHandler;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.common.logic.BedrockResourceReservation;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Survival Bedrock-breaking mode ({@code Bedrock}):
 * Keeps an instant-break piston pickaxe in {@code bedrockHotbarSlot}, places
 * pistons, standing/wall redstone torches, and optional configurable temporary support blocks
 * via offhand, and executes headless retraction atomically in a single server tick via
 * {@code AtomicActionSequenceC2S}.
 */
public final class BedrockModeHandler implements ModeHandler {
    private static final long WARN_COOLDOWN_MS = 3000L;
    private static final long RETRY_COOLDOWN_MS = 800L;

    private final TimeBudgetedAreaScanner scanner = new TimeBudgetedAreaScanner();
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
        activeTasks.clear();
        retryCooldownUntilMs.clear();
    }

    @Override
    public void onDeactivate(Minecraft mc) {
        scanner.reset();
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
            warnOnce(mc, platform, "破基岩模式需要可瞬破活塞的镐子（如效率V铁/钻石/下界合金镐或急迫效果）");
            return;
        }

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

        PrinterSettings settings = PrinterSettings.get();
        int maxConcurrent = settings.bedrockMaxConcurrentTargets();
        if (activeTasks.size() >= maxConcurrent || !engine.canScheduleNewRequests()) {
            return;
        }

        ScanBox reachBox = TimeBudgetedAreaScanner.buildReachBox(player, settings.reachDistance());
        if (reachBox == null) {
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
            return;
        }

        BedrockLayoutPlanner.TempSupportSpec supportSpec = BedrockLayoutPlanner.validateTempSupportBlock(
                player,
                level,
                settings.bedrockTempSupportBlockId(),
                pickaxe.nativeStack()
        );
        if (!supportSpec.valid()) {
            warnOnce(mc, platform, "破基岩临时支撑方块无效（" + supportSpec.invalidReason() + "），将仅使用自然支撑与墙面火把");
        }

        InventorySnapshot optimistic = engine.optimisticSnapshot();
        int totalPistons = countItem(optimistic, "minecraft:piston");
        int totalTorches = countItem(optimistic, "minecraft:redstone_torch");
        int totalSupports = (supportSpec.valid() && supportSpec.itemId() != null)
                ? countItem(optimistic, supportSpec.itemId())
                : 0;

        BedrockResourceReservation reservation = new BedrockResourceReservation(
                totalPistons, totalTorches, totalSupports
        );
        for (BedrockBreakTask task : activeTasks) {
            reservation.deductInFlight(
                    task.remainingPistonsNeeded(level),
                    task.remainingTorchesNeeded(level),
                    task.remainingSupportsNeeded(level)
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

            BedrockLayoutPlanner.BedrockLayout layout = BedrockLayoutPlanner.planBestLayout(
                    player,
                    level,
                    pos,
                    reachBox,
                    settings.bedrockAllowHorizontal(),
                    settings.bedrockAllowDownward(),
                    supportSpec,
                    reservation.hasSupportAvailable(),
                    activeFootprints,
                    activePowerZones,
                    activeSensitiveZones
            );
            if (layout != null && reservation.tryReserveNewTask(layout.needsSupport())) {
                BedrockBreakTask task = new BedrockBreakTask(layout);
                activeTasks.add(task);
                activeTargets.add(task.bedrockPos());
                activeFootprints.addAll(task.footprint());
                activePowerZones.addAll(task.powerZone());
                activeSensitiveZones.addAll(task.pistonSensitiveZone());
                task.tick(mc, level, engine, pickaxe);
            }
            return true;
        });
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
