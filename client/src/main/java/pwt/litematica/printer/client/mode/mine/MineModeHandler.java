package pwt.litematica.printer.client.mode.mine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ModeHandler;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireDirection;

import java.util.List;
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
    public void onDeactivate(Minecraft mc) {
        scanner.reset();
        serialMiner.reset(mc);
    }

    @Override
    public boolean isBusy() {
        return serialMiner.isActive();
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
                settings.respectRenderLayer(),
                platform
        );
        if (activeBoxes.isEmpty()) {
            return;
        }

        boolean creative = player.hasInfiniteMaterials();
        boolean autoTool = settings.mineAutoToolSwitch();
        boolean allowNonInstant = settings.mineAllowNonInstant() && !creative;
        byte mineHotbar = engine.mineHotbarSlot();
        PrinterSettings.MineFilterMode filterMode = settings.mineFilterMode();
        Set<String> filterIds = settings.mineFilterBlockIds();

        final BlockPos[] fallbackNonInstant = {null};
        final double[] fallbackDistSqr = {Double.MAX_VALUE};

        scanner.scan(activeBoxes, settings.scanTimeBudgetMs(), TimeBudgetedAreaScanner.ScanOrder.TOP_DOWN, pos -> {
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
            if (!matchesFilter(blockId, filterMode, filterIds)) {
                return true;
            }
            WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(pos);
            if (engine.isPosPendingOrCooldown(wirePos)) {
                return true;
            }

            if (creative) {
                engine.scheduleInstantBreak(
                        mc,
                        mineHotbar,
                        wirePos,
                        WireDirection.UP,
                        ClientWireConverter.toWireBlockState(state),
                        false,
                        PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                );
                return engine.canScheduleNewRequests();
            }

            ToolEvaluator.ToolCandidate candidate = autoTool
                    ? ToolEvaluator.findBestTool(player, level, engine.optimisticSnapshot(), state, mineHotbar, s -> true)
                    : slotCandidate(player, level, state, engine, mineHotbar);

            if (candidate == null) {
                return true;
            }

            if (ToolEvaluator.isInstantBreakProgress(candidate.destroyProgress())) {
                if (autoTool) {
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

        if (allowNonInstant && fallbackNonInstant[0] != null && !engine.hasInFlightRequests()) {
            serialMiner.beginTarget(mc, level, player, fallbackNonInstant[0]);
        }
    }

    private static @Nullable ToolEvaluator.ToolCandidate slotCandidate(
            LocalPlayer player,
            ClientLevel level,
            BlockState state,
            ClientPrinterStateEngine engine,
            int slot
    ) {
        var held = player.getInventory().getItem(slot);
        int minDurability = PrinterSettings.get().toolMinRemainingDurability();
        var wire = engine.optimisticSnapshot().getPlayerStack(slot);
        if (!held.isEmpty() && !ToolEvaluator.hasEnoughDurability(held, wire, minDurability)) {
            return null;
        }
        float progress = ToolEvaluator.estimateDestroyProgress(player, level, state, held);
        if (progress <= 0.0F) {
            return null;
        }
        String itemId = held.isEmpty() ? "" : ClientWireConverter.getItemId(held.getItem());
        return new ToolEvaluator.ToolCandidate(
                itemId,
                pwt.litematica.printer.common.wire.SlotRef.playerSlot(slot),
                held,
                progress,
                ToolEvaluator.durabilityFilter(held, minDurability)
        );
    }

    private static boolean matchesFilter(String blockId, PrinterSettings.MineFilterMode mode, Set<String> filterIds) {
        return switch (mode) {
            case ALL -> true;
            case WHITELIST -> filterIds.contains(blockId);
            case BLACKLIST -> !filterIds.contains(blockId);
        };
    }
}
