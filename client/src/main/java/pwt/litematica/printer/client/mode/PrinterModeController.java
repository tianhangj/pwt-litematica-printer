package pwt.litematica.printer.client.mode;

import fi.dy.masa.malilib.util.StringUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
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
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.DirtyRegionTracker;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Coordinates enabling/disabling the printer, clean mode transitions with zero
 * residual state, and per-tick execution of the active {@link ModeHandler}.
 */
public final class PrinterModeController {
    private static final PrinterModeController INSTANCE = new PrinterModeController();
    private static final int IDLE_MERGE_DELAY_TICKS = 4;

    private final Map<PrinterMode, ModeHandler> handlers = new EnumMap<>(PrinterMode.class);
    private boolean enabled;
    private PrinterMode runningMode = PrinterMode.NONE;
    private int idleTicks;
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

    public synchronized boolean isEnabled() {
        return enabled;
    }

    public synchronized PrinterMode runningMode() {
        return runningMode;
    }

    public synchronized boolean toggle(Minecraft mc) {
        return setEnabled(mc, !enabled);
    }

    public synchronized boolean setEnabled(Minecraft mc, boolean enable) {
        if (!enable) {
            deactivateActiveHandler(mc);
            enabled = false;
            runningMode = PrinterMode.NONE;
            idleTicks = 0;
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
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        int hotbarSlot = targetMode == PrinterMode.MINE ? engine.mineHotbarSlot() : engine.printerHotbarSlot();
        if (ClientWireConverter.isShulkerBoxItem(mc.player.getInventory().getItem(hotbarSlot))) {
            notifyHotbarShulkerBlocked(mc, hotbarSlot);
            notifyEnabledState(false);
            return false;
        }
        if (!engine.isActive() && !engine.enable(mc)) {
            notifyEnabledState(false);
            return false;
        }
        enabled = true;
        if (runningMode != targetMode) {
            deactivateActiveHandler(mc);
            idleTicks = 0;
            runningMode = targetMode;
            ModeHandler handler = handlers.get(runningMode);
            if (handler != null) {
                handler.onActivate(mc);
            }
        }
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
            idleTicks = 0;
            DirtyRegionTracker.get().clear();
            runningMode = normalized;
            ModeHandler handler = handlers.get(runningMode);
            if (handler != null) {
                handler.onActivate(mc);
            }
        }
    }

    public synchronized void onDisconnect() {
        deactivateActiveHandler(Minecraft.getInstance());
        enabled = false;
        runningMode = PrinterMode.NONE;
        idleTicks = 0;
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
        idleTicks = 0;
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
        runningMode = PrinterMode.NONE;
        idleTicks = 0;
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
            runningMode = PrinterMode.NONE;
            idleTicks = 0;
            DirtyRegionTracker.get().clear();
            ClientPrinterStateEngine.get().reset();
            notifyEnabledState(false);
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        int blockedSlot = engine.consumeHotbarShulkerBlockedSlot();
        if (blockedSlot >= 0) {
            idleTicks = 0;
            setEnabled(mc, false);
            notifyHotbarShulkerBlocked(mc, blockedSlot);
            return;
        }
        if (!engine.canScheduleNewRequests()) {
            idleTicks = 0;
            return;
        }
        PrinterMode configured = PrinterSettings.get().activeMode();
        if (configured != runningMode) {
            setMode(mc, configured);
            if (!enabled) {
                return;
            }
        }
        int actionsBefore = engine.actionsDispatchedThisTick();
        ModeHandler handler = handlers.get(runningMode);
        if (handler != null) {
            handler.onTick(mc);
        }
        int postTickBlockedSlot = engine.consumeHotbarShulkerBlockedSlot();
        if (postTickBlockedSlot >= 0) {
            idleTicks = 0;
            setEnabled(mc, false);
            notifyHotbarShulkerBlocked(mc, postTickBlockedSlot);
            return;
        }
        boolean modeIdle = engine.actionsDispatchedThisTick() == actionsBefore
                && (handler == null || !handler.isBusy());
        if (modeIdle) {
            if (idleTicks < IDLE_MERGE_DELAY_TICKS) {
                idleTicks++;
            }
            if (idleTicks >= IDLE_MERGE_DELAY_TICKS) {
                engine.tryScheduleIdleMerge(mc);
            }
        } else {
            idleTicks = 0;
        }
    }

    private static void notifyHotbarShulkerBlocked(Minecraft mc, int hotbarSlot) {
        Component msg = Component.literal(StringUtils.translate(
                "pwt_printer.message.clear_hotbar_shulker_slot",
                hotbarSlot + 1
        ));
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        platform.showOverlayMessage(mc, msg, false);
        if (mc.player != null) {
            platform.sendChatMessage(mc, msg);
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
