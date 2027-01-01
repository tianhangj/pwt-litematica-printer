package pwt.litematica.printer.client.mode.mine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ModeHandler;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.MineTargetRules;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Dual-channel {@code Mine} mode:
 * - Instant-breakable blocks (or Creative): concurrent {@code VerifiedInstantBreak} queue with tool switch & durability protection.
 * - Non-instant-breakable blocks: delegated to {@link SerialVanillaMiner} single-target channel.
 */
public final class MineModeHandler implements ModeHandler {
    private final TimeBudgetedAreaScanner scanner = new TimeBudgetedAreaScanner();
    private final SerialVanillaMiner serialMiner = new SerialVanillaMiner();

    @Override
    public PrinterMode mode() {
        return PrinterMode.MINE;
    }

    @Override
    public void onActivate(Minecraft mc) {
        scanner.reset();
        serialMiner.reset(mc);
    }

    @Override
    public void onPause(Minecraft mc) {
        serialMiner.reset(mc);
    }

    @Override
    public void onDeactivate(Minecraft mc) {
        scanner.reset();
        serialMiner.reset(mc);
    }

    @Override
    public void onTick(Minecraft mc) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) {
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.canScheduleNewRequests()) {
            return;
        }

        PrinterSettings settings = PrinterSettings.get();
        boolean clearKelpMode = settings.mineClearKelpMode();
        if (clearKelpMode && serialMiner.isActive()) {
            serialMiner.reset(mc);
        }
        if (serialMiner.isActive()) {
            if (serialMiner.tickActive(mc, level, player, settings.reachDistance())) {
                return;
            }
        }

        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        ScanBox reachBox = TimeBudgetedAreaScanner.buildReachBox(player, settings.reachDistance());
        if (reachBox == null) {
            return;
        }
        List<ScanBox> sourceBoxes = settings.mineUseSelection() ? platform.getSelectionBoxes() : List.of(reachBox);
        List<ScanBox> activeBoxes = TimeBudgetedAreaScanner.intersectWithReachAndLayer(
                sourceBoxes,
                reachBox,
                false,
                platform
        );
        if (activeBoxes.isEmpty()) {
            return;
        }

        boolean creative = player.hasInfiniteMaterials();
        boolean autoTool = settings.mineAutoToolSwitch();
        boolean allowNonInstant = settings.mineAllowNonInstant() && !creative;
        byte mineHotbar = engine.toolHotbarSlot();
        PrinterSettings.MineFilterMode filterMode = settings.mineFilterMode();
        Set<String> filterIds = settings.mineFilterBlockIds();
        int maxBatchSize = Math.max(1, Math.min(settings.multiPlaceBatchSize(), PrinterConstants.MAX_BATCH_SIZE));
        int minRemainingDurability = creative ? 0 : settings.toolMinRemainingDurability();
        OptimisticBlockPlacementTracker optimisticTracker = OptimisticBlockPlacementTracker.get();

        final BlockPos[] fallbackNonInstant = {null};
        final double[] fallbackDistSqr = {Double.MAX_VALUE};
        Map<WireBlockState, List<WireBlockPos>> readyBatches = new LinkedHashMap<>();
        int[] queuedBatchCount = {0};
        int maxQueuedThisTick = Math.max(1, Math.min(engine.remainingActionBudgetThisTick(), PrinterConstants.MAX_BATCH_SIZE * 2));
        boolean[] swapEnqueued = {false};
        Vec3 eye = player.getEyePosition();
        Map<BlockState, Optional<ToolEvaluator.ToolCandidate>> toolCache = !creative ? new IdentityHashMap<>(16) : null;
        BlockPos.MutableBlockPos belowPos = new BlockPos.MutableBlockPos();

        scanner.scan(player, settings.reachDistance(), activeBoxes, settings.scanTimeBudgetMs(), TimeBudgetedAreaScanner.ScanOrder.TOP_DOWN, pos -> {
            if (!engine.canScheduleNewRequests() || queuedBatchCount[0] >= maxQueuedThisTick) {
                return false;
            }
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.getBlock() instanceof LiquidBlock) {
                return true;
            }
            if (state.getBlock().defaultDestroyTime() < 0.0F) {
                return true;
            }
            String blockId = ClientWireConverter.getBlockId(state.getBlock());
            if (clearKelpMode) {
                if (!MineTargetRules.isKelpBlockId(blockId)) {
                    return true;
                }
                belowPos.set(pos.getX(), pos.getY() - 1, pos.getZ());
                String belowBlockId = ClientWireConverter.getBlockId(
                        optimisticTracker.getConfirmedBlockState(level, belowPos).getBlock()
                );
                if (!MineTargetRules.isKelpRoot(blockId, belowBlockId)) {
                    return true;
                }
            } else if (!matchesFilter(blockId, filterMode, filterIds)) {
                return true;
            }
            if (engine.isPosPendingOrCooldown(pos.getX(), pos.getY(), pos.getZ())) {
                return true;
            }
            WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(pos);

            if (creative) {
                WireBlockState wireState = ClientWireConverter.toWireBlockState(state);
                List<WireBlockPos> batch = readyBatches.computeIfAbsent(wireState, ignored -> new ArrayList<>(8));
                batch.add(wirePos);
                queuedBatchCount[0]++;
                if (batch.size() >= maxBatchSize) {
                    engine.scheduleMultiInstantBreak(
                            mc,
                            mineHotbar,
                            batch,
                            WireDirection.UP,
                            wireState,
                            false,
                            PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                    );
                    readyBatches.remove(wireState);
                }
                return engine.canScheduleNewRequests() && queuedBatchCount[0] < maxQueuedThisTick;
            }

            Optional<ToolEvaluator.ToolCandidate> cachedTool = toolCache.get(state);
            ToolEvaluator.ToolCandidate candidate;
            if (cachedTool != null) {
                candidate = cachedTool.orElse(null);
            } else {
                candidate = autoTool
                        ? ToolEvaluator.findBestTool(player, level, engine.optimisticSnapshot(), state, mineHotbar, s -> true)
                        : ToolEvaluator.evaluateSlotCandidate(player, level, state, engine.optimisticSnapshot(), mineHotbar);
                toolCache.put(state, Optional.ofNullable(candidate));
            }

            if (candidate == null) {
                return true;
            }

            if (ToolEvaluator.isInstantBreakProgress(candidate.destroyProgress())) {
                if (autoTool) {
                    boolean alreadyInHotbar = candidate.slotRef().kind() == pwt.litematica.printer.common.wire.SlotRef.Kind.PLAYER_INV
                            && candidate.slotRef().outerSlot() == mineHotbar;
                    if (!alreadyInHotbar) {
                        // Flush already-collected batches for the current tool before swapping to a different tool.
                        if (!readyBatches.isEmpty()) {
                            flushBreakBatches(mc, engine, mineHotbar, readyBatches, maxBatchSize, false, player, minRemainingDurability);
                        }
                        ClientPrinterStateEngine.EnsureResult ensured = engine.ensureSlotInHotbar(
                                mc, mineHotbar, candidate.slotRef(), candidate.itemId(), candidate.durabilityPredicate()
                        );
                        toolCache.clear();
                        if (ensured == ClientPrinterStateEngine.EnsureResult.SWAPPED_ENQUEUED) {
                            swapEnqueued[0] = true;
                            return false;
                        }
                        if (ensured != ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
                            return engine.canScheduleNewRequests();
                        }
                    }
                }
                int durabilityAllowance = remainingDurabilityAllowance(
                        player, engine.optimisticSnapshot().getPlayerStack(mineHotbar), mineHotbar, minRemainingDurability
                );
                if (durabilityAllowance <= queuedBatchCount[0]) {
                    return false;
                }
                WireBlockState wireState = ClientWireConverter.toWireBlockState(state);
                List<WireBlockPos> batch = readyBatches.computeIfAbsent(wireState, ignored -> new ArrayList<>(8));
                batch.add(wirePos);
                queuedBatchCount[0]++;
                if (batch.size() >= maxBatchSize) {
                    engine.scheduleMultiInstantBreak(
                            mc,
                            mineHotbar,
                            batch,
                            WireDirection.UP,
                            wireState,
                            true,
                            PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                    );
                    readyBatches.remove(wireState);
                    toolCache.clear();
                }
                return engine.canScheduleNewRequests() && queuedBatchCount[0] < maxQueuedThisTick;
            }

            if (allowNonInstant) {
                double distSqr = eye.distanceToSqr(
                        pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5
                );
                if (distSqr < fallbackDistSqr[0]) {
                    fallbackDistSqr[0] = distSqr;
                    fallbackNonInstant[0] = pos.immutable();
                }
            }
            return true;
        });

        if (!swapEnqueued[0] && !readyBatches.isEmpty()) {
            flushBreakBatches(mc, engine, mineHotbar, readyBatches, maxBatchSize, creative, player, minRemainingDurability);
        }

        if (allowNonInstant && fallbackNonInstant[0] != null && !engine.hasInFlightRequests()) {
            serialMiner.beginTarget(mc, level, player, fallbackNonInstant[0]);
        }
    }

    private static void flushBreakBatches(
            Minecraft mc,
            ClientPrinterStateEngine engine,
            byte mineHotbar,
            Map<WireBlockState, List<WireBlockPos>> readyBatches,
            int maxBatchSize,
            boolean creative,
            LocalPlayer player,
            int minRemainingDurability
    ) {
        for (Map.Entry<WireBlockState, List<WireBlockPos>> entry : readyBatches.entrySet()) {
            if (!engine.canScheduleNewRequests()) {
                break;
            }
            List<WireBlockPos> positions = entry.getValue();
            int offset = 0;
            while (offset < positions.size() && engine.canScheduleNewRequests()) {
                int budget = engine.remainingActionBudgetThisTick();
                if (budget <= 0) {
                    break;
                }
                int limit = Math.min(maxBatchSize, Math.min(budget, positions.size() - offset));
                if (!creative) {
                    int durAllowance = remainingDurabilityAllowance(
                            player, engine.optimisticSnapshot().getPlayerStack(mineHotbar), mineHotbar, minRemainingDurability
                    );
                    limit = Math.min(limit, durAllowance);
                    if (limit <= 0) {
                        break;
                    }
                }
                List<WireBlockPos> slice = positions.subList(offset, offset + limit);
                boolean scheduled = engine.scheduleMultiInstantBreak(
                        mc,
                        mineHotbar,
                        slice,
                        WireDirection.UP,
                        entry.getKey(),
                        !creative,
                        PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                );
                if (!scheduled) {
                    break;
                }
                offset += limit;
            }
        }
        readyBatches.clear();
    }

    private static int remainingDurabilityAllowance(
            LocalPlayer player,
            WireItemStack wireTool,
            byte hotbarSlot,
            int minRemainingDurability
    ) {
        if (player.hasInfiniteMaterials() || minRemainingDurability <= 0) {
            return PrinterConstants.MAX_BATCH_SIZE;
        }
        var nativeTool = player.getInventory().getItem(hotbarSlot);
        if (nativeTool.isEmpty() || !nativeTool.isDamageableItem() || wireTool.empty()) {
            return PrinterConstants.MAX_BATCH_SIZE;
        }
        int remaining = nativeTool.getMaxDamage() - wireTool.damage();
        return Math.max(0, remaining - minRemainingDurability);
    }

    private static boolean matchesFilter(String blockId, PrinterSettings.MineFilterMode mode, Set<String> filterIds) {
        return switch (mode) {
            case ALL -> true;
            case WHITELIST -> filterIds.contains(blockId);
            case BLACKLIST -> !filterIds.contains(blockId);
        };
    }
}
