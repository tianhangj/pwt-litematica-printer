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
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Survival Bedrock-breaking mode ({@code Bedrock}):
 * Keeps an instant-break piston pickaxe in {@code printerHotbarSlot} and places
 * pistons, redstone torches, and temporary slime blocks from offhand via {@code VerifiedPlace},
 * triggering headless piston retraction via {@code VerifiedInstantBreak} + {@code VerifiedPlace}.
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

        ToolEvaluator.ToolCandidate pickaxe = ToolEvaluator.findBestTool(
                player,
                level,
                engine.optimisticSnapshot(),
                Blocks.PISTON.defaultBlockState(),
                engine.printerHotbarSlot(),
                platform::isPickaxe
        );
        if (pickaxe == null || !ToolEvaluator.isInstantBreakProgress(pickaxe.destroyProgress())) {
            warnOnce(mc, platform, "破基岩模式需要可瞬破活塞的镐子（如效率V铁/钻石/下界合金镐或急迫效果）");
            return;
        }

        // Advance active machines first.
        long now = System.currentTimeMillis();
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

        InventorySnapshot optimistic = engine.optimisticSnapshot();
        int pistons = countItem(optimistic, "minecraft:piston");
        int torches = countItem(optimistic, "minecraft:redstone_torch");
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
        if (pistons < 2 || torches < 1) {
            if (settings.missingBlockRecordEnabled() && hasBedrockInReach(level, player, activeBoxes, settings, platform)) {
                if (pistons < 2) {
                    MissingBlockTracker.get().recordMissingFromOptimistic(
                            "minecraft:piston", MissingItemTrackerCore.RequirementKind.ANY, optimistic
                    );
                }
                if (torches < 1) {
                    MissingBlockTracker.get().recordMissingFromOptimistic(
                            "minecraft:redstone_torch", MissingItemTrackerCore.RequirementKind.ANY, optimistic
                    );
                }
            }
            return;
        }
        boolean hasSlime = countItem(optimistic, "minecraft:slime_block") >= 1;

        Set<BlockPos> occupiedFootprints = new HashSet<>();
        for (BedrockBreakTask task : activeTasks) {
            occupiedFootprints.addAll(task.footprint());
        }
        Set<BlockPos> activeTargets = new HashSet<>();
        for (BedrockBreakTask task : activeTasks) {
            activeTargets.add(task.bedrockPos());
        }

        scanner.scan(activeBoxes, settings.scanTimeBudgetMs(), TimeBudgetedAreaScanner.ScanOrder.TOP_DOWN, pos -> {
            if (activeTasks.size() >= maxConcurrent || !engine.canScheduleNewRequests()) {
                return false;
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

            BedrockBreakTask planned = BedrockBreakTask.tryPlan(
                    level,
                    pos,
                    reachBox,
                    settings.bedrockAllowHorizontal(),
                    hasSlime,
                    occupiedFootprints
            );
            if (planned != null) {
                activeTasks.add(planned);
                activeTargets.add(planned.bedrockPos());
                occupiedFootprints.addAll(planned.footprint());
                planned.tick(mc, level, engine, pickaxe);
            }
            return true;
        });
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
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        for (ScanBox box : activeBoxes) {
            for (int y = box.maxY(); y >= box.minY(); y--) {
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
