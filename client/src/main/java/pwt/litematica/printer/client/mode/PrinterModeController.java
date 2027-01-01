package pwt.litematica.printer.client.mode;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import pwt.litematica.printer.client.compat.EasyPlaceServerProtocolHandler;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.bedrock.BedrockModeHandler;
import pwt.litematica.printer.client.mode.fill.FillModeHandler;
import pwt.litematica.printer.client.mode.fluid.FluidModeHandler;
import pwt.litematica.printer.client.mode.mine.MineModeHandler;
import pwt.litematica.printer.client.mode.print.PrintModeHandler;
import pwt.litematica.printer.client.mode.print.SignTextSyncPlanner;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.scan.DirtyRegionTracker;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Coordinates enabling/disabling the printer, clean mode transitions with zero
 * residual state, and per-tick execution of the active {@link ModeHandler}.
 */
public final class PrinterModeController {
    private static final PrinterModeController INSTANCE = new PrinterModeController();

    private final Map<PrinterMode, ModeHandler> handlers = new EnumMap<>(PrinterMode.class);
    private volatile boolean enabled;
    private boolean pausedByShulkerSlot;
    private volatile PrinterMode runningMode = PrinterMode.NONE;
    private volatile List<Integer> cachedBlockedShulkerSlots = List.of();
    private volatile Consumer<Boolean> enabledStateListener;

    private PrinterModeController() {
        register(new PrintModeHandler());
        register(new FluidModeHandler());
        register(new FillModeHandler());
        register(new MineModeHandler());
        register(new BedrockModeHandler());
    }

    public static PrinterModeController get() {
        return INSTANCE;
    }

    private void register(ModeHandler handler) {
        handlers.put(handler.mode(), handler);
    }

    public void setEnabledStateListener(Consumer<Boolean> listener) {
        this.enabledStateListener = listener;
    }

    private void notifyEnabledState(boolean state) {
        Consumer<Boolean> listener = this.enabledStateListener;
        if (listener != null) {
            listener.accept(state);
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public PrinterMode runningMode() {
        return runningMode;
    }

    public List<Integer> cachedBlockedShulkerSlots() {
        return enabled ? cachedBlockedShulkerSlots : List.of();
    }

    public synchronized boolean toggle(Minecraft mc) {
        return setEnabled(mc, !enabled);
    }

    public synchronized boolean setEnabled(Minecraft mc, boolean enable) {
        if (!enable) {
            deactivateActiveHandler(mc);
            enabled = false;
            pausedByShulkerSlot = false;
            runningMode = PrinterMode.NONE;
            cachedBlockedShulkerSlots = List.of();
            DirtyRegionTracker.get().clear();
            ClientPrinterStateEngine.get().disable(mc);
            notifyEnabledState(false);
            return false;
        }
        PrinterMode targetMode = PrinterSettings.get().activeMode();
        if (targetMode == PrinterMode.NONE) {
            notifyEnabledState(false);
            return false;
        }
        if (!PrinterServerGuard.get().ensureReadyOrNotify(mc) || mc.player == null || mc.level == null) {
            notifyEnabledState(false);
            return false;
        }
        if (enabled) {
            if (runningMode != targetMode) {
                setMode(mc, targetMode);
            }
            notifyEnabledState(true);
            return true;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.enable(mc)) {
            notifyEnabledState(false);
            return false;
        }
        enabled = true;
        if (runningMode != targetMode) {
            deactivateActiveHandler(mc);
            runningMode = targetMode;
            ModeHandler handler = handlers.get(runningMode);
            if (handler != null) {
                handler.onActivate(mc);
            }
        }
        cachedBlockedShulkerSlots = activeBlockedShulkerSlots(mc);
        notifyEnabledState(true);
        return true;
    }

    public synchronized void setMode(Minecraft mc, PrinterMode newMode) {
        PrinterMode normalized = newMode == null ? PrinterMode.NONE : newMode;
        PrinterSettings.get().setActiveMode(normalized);
        if (!enabled) {
            return;
        }
        if (normalized == PrinterMode.NONE) {
            setEnabled(mc, false);
            return;
        }
        if (runningMode != normalized) {
            deactivateActiveHandler(mc);
            pausedByShulkerSlot = false;
            cachedBlockedShulkerSlots = List.of();
            DirtyRegionTracker.get().clear();
            ClientPrinterStateEngine.get().clearBlockedHotbarShulkerSlot();
            runningMode = normalized;
            ModeHandler handler = handlers.get(runningMode);
            if (handler != null) {
                handler.onActivate(mc);
            }
            cachedBlockedShulkerSlots = activeBlockedShulkerSlots(mc);
        }
    }

    public synchronized void onDisconnect() {
        deactivateActiveHandler(Minecraft.getInstance());
        enabled = false;
        pausedByShulkerSlot = false;
        runningMode = PrinterMode.NONE;
        cachedBlockedShulkerSlots = List.of();
        DirtyRegionTracker.get().clear();
        OptimisticBlockPlacementTracker.get().clearWithoutRollback();
        notifyEnabledState(false);
    }

    public synchronized void onEnterWorld(Minecraft mc) {
        if (PrinterSettings.get().autoDisablePrinter()) {
            forceDisableOnLifecycleEvent(mc);
        }
    }

    public synchronized void onRespawn(Minecraft mc) {
        pausedByShulkerSlot = false;
        cachedBlockedShulkerSlots = List.of();
        DirtyRegionTracker.get().clear();
        OptimisticBlockPlacementTracker.get().clearWithoutRollback();
        SignTextSyncPlanner.get().clear();
        EasyPlaceServerProtocolHandler.get().clear();
        if (PrinterSettings.get().autoDisablePrinter()) {
            forceDisableOnLifecycleEvent(mc);
            return;
        }
        if (enabled) {
            deactivateActiveHandler(mc);
            ModeHandler handler = handlers.get(runningMode);
            if (handler != null) {
                handler.onActivate(mc);
            }
            ClientPrinterStateEngine.get().onRespawnKeepActive(mc);
        }
    }

    private void forceDisableOnLifecycleEvent(Minecraft mc) {
        deactivateActiveHandler(mc);
        enabled = false;
        pausedByShulkerSlot = false;
        runningMode = PrinterMode.NONE;
        cachedBlockedShulkerSlots = List.of();
        DirtyRegionTracker.get().clear();
        SignTextSyncPlanner.get().clear();
        EasyPlaceServerProtocolHandler.get().clear();
        ClientPrinterStateEngine.get().reset();
        notifyEnabledState(false);
    }

    public synchronized void onClientTick(Minecraft mc) {
        if (!enabled) {
            return;
        }
        if (mc.player == null || mc.level == null || !PrinterServerGuard.get().isReady()) {
            deactivateActiveHandler(mc);
            enabled = false;
            pausedByShulkerSlot = false;
            runningMode = PrinterMode.NONE;
            cachedBlockedShulkerSlots = List.of();
            DirtyRegionTracker.get().clear();
            ClientPrinterStateEngine.get().reset();
            notifyEnabledState(false);
            return;
        }
        PrinterMode configured = PrinterSettings.get().activeMode();
        if (configured != runningMode) {
            setMode(mc, configured);
            if (!enabled) {
                return;
            }
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        List<Integer> blockedSlots = activeBlockedShulkerSlots(mc);
        cachedBlockedShulkerSlots = blockedSlots;
        if (!blockedSlots.isEmpty()) {
            pausedByShulkerSlot = true;
            pauseActiveHandler(mc);
            return;
        }
        if (pausedByShulkerSlot || engine.blockedHotbarShulkerSlot() >= 0) {
            pausedByShulkerSlot = false;
            engine.onShulkerSlotCleared(mc);
        }
        if (!engine.canScheduleNewRequests()) {
            return;
        }
        long tickStartNanos = System.nanoTime();
        ModeHandler handler = handlers.get(runningMode);
        if (handler != null) {
            handler.onTick(mc);
        }
        if (engine.blockedHotbarShulkerSlot() >= 0) {
            pausedByShulkerSlot = true;
            cachedBlockedShulkerSlots = activeBlockedShulkerSlots(mc);
            pauseActiveHandler(mc);
            return;
        }
        if (PrinterSettings.get().idleMergePartialStacks()) {
            long scanBudgetNanos = (long) (PrinterSettings.get().scanTimeBudgetMs() * 1_000_000.0);
            while (System.nanoTime() - tickStartNanos < scanBudgetNanos && engine.canScheduleNewRequests()) {
                if (!engine.tryScheduleIdleMerge(mc)) {
                    break;
                }
            }
        }
    }

    public synchronized List<Integer> activeBlockedShulkerSlots(Minecraft mc) {
        if (!enabled || mc == null || mc.player == null || runningMode == PrinterMode.NONE) {
            return List.of();
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        int printSlot = engine.printerHotbarSlot();
        int toolSlot = engine.toolHotbarSlot();
        List<Integer> candidates = new ArrayList<>(3);
        switch (runningMode) {
            case MINE, BEDROCK -> candidates.add(toolSlot);
            case FLUID, FILL -> candidates.add(printSlot);
            case PRINT -> {
                candidates.add(printSlot);
                if (toolSlot != printSlot && usesToolSlotInPrintMode(PrinterSettings.get())) {
                    candidates.add(toolSlot);
                }
            }
            default -> {
            }
        }
        int engineBlocked = engine.blockedHotbarShulkerSlot();
        if (engineBlocked >= 0
                && (engineBlocked == printSlot || engineBlocked == toolSlot)
                && !candidates.contains(engineBlocked)) {
            candidates.add(engineBlocked);
        }

        List<Integer> blocked = null;
        for (int slot : candidates) {
            if (isSlotBlockedByShulker(mc.player, engine, slot)) {
                if (blocked == null) {
                    blocked = new ArrayList<>(2);
                }
                blocked.add(slot);
            }
        }
        return blocked == null ? List.of() : blocked;
    }

    private static boolean isSlotBlockedByShulker(Player player, ClientPrinterStateEngine engine, int hotbarSlot) {
        if (hotbarSlot < 0 || hotbarSlot >= 9) {
            return false;
        }
        ItemStack liveStack = player.getInventory().getItem(hotbarSlot);
        if (!ClientWireConverter.isShulkerBoxItem(liveStack)) {
            return false;
        }
        return !(player.hasInfiniteMaterials() && engine.isCreativePickedEmptyShulkerSlot(hotbarSlot, liveStack));
    }

    private static boolean usesToolSlotInPrintMode(PrinterSettings settings) {
        return settings.placeWaterWithIce()
                || settings.autoStripLogs()
                || settings.autoPathShovelTop()
                || settings.autoTillFarmland()
                || settings.autoCarvePumpkin()
                || settings.autoIgnite()
                || settings.autoLightNetherPortal();
    }

    private void pauseActiveHandler(Minecraft mc) {
        if (runningMode != PrinterMode.NONE) {
            ModeHandler active = handlers.get(runningMode);
            if (active != null) {
                active.onPause(mc);
            }
        }
    }

    private void deactivateActiveHandler(Minecraft mc) {
        if (runningMode != PrinterMode.NONE) {
            ModeHandler active = handlers.get(runningMode);
            if (active != null) {
                active.onDeactivate(mc);
            }
        }
    }
}
