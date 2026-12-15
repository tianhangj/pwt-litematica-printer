package pwt.litematica.printer.client.mode.mine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;

/**
 * Strictly serial single-target vanilla block-mining channel for non-instant-breakable
 * targets in {@code Mine} mode. Always waits for block confirmation or cleanly aborts
 * via {@code MultiPlayerGameMode#stopDestroyBlock()} to avoid server position mismatches.
 */
public final class SerialVanillaMiner {
    private @Nullable BlockPos activePos;
    private @Nullable Block activeBlock;
    private boolean started;
    private int ticksOnTarget;

    public boolean isActive() {
        return activePos != null;
    }

    public @Nullable BlockPos activePos() {
        return activePos;
    }

    public void reset(Minecraft mc) {
        if (started && mc.gameMode != null) {
            mc.gameMode.stopDestroyBlock();
        }
        activePos = null;
        activeBlock = null;
        started = false;
        ticksOnTarget = 0;
    }

    public boolean tickActive(Minecraft mc, ClientLevel level, LocalPlayer player, double reachDistance) {
        if (activePos == null || mc.gameMode == null) {
            return false;
        }
        BlockState currentState = level.getBlockState(activePos);
        if (currentState.isAir() || (activeBlock != null && !currentState.is(activeBlock))) {
            reset(mc);
            return false;
        }
        double reachSqr = (reachDistance + 0.5) * (reachDistance + 0.5);
        if (player.getEyePosition().distanceToSqr(
                activePos.getX() + 0.5, activePos.getY() + 0.5, activePos.getZ() + 0.5) > reachSqr) {
            reset(mc);
            return false;
        }

        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        byte mineHotbar = engine.mineHotbarSlot();
        if (PrinterSettings.get().mineAutoToolSwitch()) {
            ToolEvaluator.ToolCandidate best = ToolEvaluator.findBestTool(
                    player, level, engine.optimisticSnapshot(), currentState, mineHotbar, stack -> true
            );
            if (best == null) {
                reset(mc);
                return false;
            }
            ClientPrinterStateEngine.EnsureResult ensured = engine.ensureItemInHotbar(
                    mc, mineHotbar, best.itemId(), best.durabilityPredicate()
            );
            if (ensured != ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
                return true;
            }
            if (player.getInventory().getSelectedSlot() != mineHotbar) {
                player.getInventory().setSelectedSlot(mineHotbar);
            }
        } else {
            int minDurability = PrinterSettings.get().toolMinRemainingDurability();
            var held = player.getInventory().getItem(mineHotbar);
            var wire = engine.optimisticSnapshot().getPlayerStack(mineHotbar);
            if (!held.isEmpty() && !ToolEvaluator.hasEnoughDurability(held, wire, minDurability)) {
                reset(mc);
                return false;
            }
            if (player.getInventory().getSelectedSlot() != mineHotbar) {
                player.getInventory().setSelectedSlot(mineHotbar);
            }
        }

        Direction face = Direction.UP;
        if (!started) {
            started = mc.gameMode.startDestroyBlock(activePos, face);
            ticksOnTarget = 0;
        } else {
            mc.gameMode.continueDestroyBlock(activePos, face);
            ticksOnTarget++;
            if (ticksOnTarget > 400) {
                reset(mc);
                return false;
            }
        }
        return true;
    }

    public void beginTarget(Minecraft mc, ClientLevel level, LocalPlayer player, BlockPos pos) {
        if (activePos != null) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.getBlock().defaultDestroyTime() < 0.0F) {
            return;
        }
        activePos = pos.immutable();
        activeBlock = state.getBlock();
        started = false;
        ticksOnTarget = 0;
        tickActive(mc, level, player, PrinterSettings.get().reachDistance());
    }
}
