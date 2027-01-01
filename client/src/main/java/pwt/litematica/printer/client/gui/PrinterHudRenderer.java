package pwt.litematica.printer.client.gui;

import fi.dy.masa.malilib.gui.Message;
import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.render.MessageRenderer;
import fi.dy.masa.malilib.util.StringUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterOptionEntries;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.PrinterModeController;
import pwt.litematica.printer.client.mode.print.FloatingCandlePlanner;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scheduler.ScheduleMode;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.common.protocol.ProtocolHelloS2C;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Cross-version MaLiLib HUD overlay rendering printer status, companion server readiness,
 * circular queue depth, active slot/mode, high-version skip counts, and floating-candle warnings.
 */
public final class PrinterHudRenderer implements IRenderer {
    private static final PrinterHudRenderer INSTANCE = new PrinterHudRenderer();
    private static final long SHULKER_REMINDER_LIFETIME_MS = 86_400_000L;
    private static final long SHULKER_REMINDER_REFRESH_MS = 43_200_000L;

    private @Nullable MessageRenderer shulkerMessageRenderer;
    private @Nullable String shulkerMessageText;
    private @Nullable List<Integer> lastShulkerBlockedSlots;
    private @Nullable String lastShulkerLanguage;
    private int lastShulkerGuiWidth;
    private int shulkerMessageBoxWidth;
    private long shulkerMessageCreatedAtMs;

    // Cached floating-candle temp block validation (avoids registry lookup + sturdy checks every frame).
    private @Nullable String lastValidatedTempBlockId;
    private @Nullable FloatingCandlePlanner.TempSupportValidation lastTempBlockValidation;

    // Cached status HUD lines & measured width (rebuilt only when underlying values or language change).
    private List<HudLine> cachedLines = List.of();
    private int cachedMaxWidth;
    private boolean cacheValid;
    private boolean cachedEnabled;
    private @Nullable PrinterMode cachedMode;
    private @Nullable PrinterServerGuard.State cachedServerState;
    private @Nullable String cachedServerMcVersion;
    private int cachedServerProtocolVersion;
    private boolean cachedShowServerStatus;
    private boolean cachedShowQueueDetails;
    private int cachedInFlight;
    private int cachedMaxInFlight;
    private @Nullable ClientPrinterStateEngine.SchedulerState cachedEngineState;
    private int cachedDisplayHotbar;
    private @Nullable ScheduleMode cachedScheduleMode;
    private int cachedSkippedBlocks;
    private int cachedSkippedItems;
    private boolean cachedFloatingCandlesEnabled;
    private @Nullable String cachedTempBlockId;
    private @Nullable String cachedLanguage;

    private record HudLine(String text, int color) {
    }

    private PrinterHudRenderer() {
    }

    public static PrinterHudRenderer getInstance() {
        return INSTANCE;
    }

    @Override
    public void onExtractGuiOverlayPost(GuiContext ctx, float partialTicks, ProfilerFiller profiler) {
        Minecraft mc = Minecraft.getInstance();
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        if (mc.player == null || mc.level == null || platform.isGuiHidden(mc)) {
            clearShulkerReminder();
            return;
        }

        renderHotbarShulkerReminder(ctx, mc);

        if (platform.isHudHidden(mc)) {
            return;
        }

        PrinterSettings settings = PrinterSettings.get();
        int extraBottomRightOffset = renderStatusHud(ctx, mc, settings);
        MissingBlockHudRenderer.render(ctx, mc, settings, extraBottomRightOffset);
    }

    private void renderHotbarShulkerReminder(GuiContext ctx, Minecraft mc) {
        List<Integer> blockedSlots = PrinterModeController.get().cachedBlockedShulkerSlots();
        if (blockedSlots.isEmpty()) {
            clearShulkerReminder();
            return;
        }
        int guiWidth = ctx.guiWidth();
        String language = mc.getLanguageManager() != null ? mc.getLanguageManager().getSelected() : "";
        long now = System.currentTimeMillis();
        if (shulkerMessageRenderer == null
                || !blockedSlots.equals(lastShulkerBlockedSlots)
                || guiWidth != lastShulkerGuiWidth
                || !Objects.equals(language, lastShulkerLanguage)
                || (now - shulkerMessageCreatedAtMs) > SHULKER_REMINDER_REFRESH_MS) {
            StringBuilder slotsText = new StringBuilder(8);
            for (int i = 0; i < blockedSlots.size(); i++) {
                if (i > 0) {
                    slotsText.append(", ");
                }
                slotsText.append(blockedSlots.get(i) + 1);
            }
            String slotLabel = slotsText.toString();
            String translated = StringUtils.translate("pwt_printer.message.clear_hotbar_shulker_slot", slotLabel);
            int textWidth = mc.font.width(translated);
            int maxAllowedWidth = Math.max(120, guiWidth - 20);
            int boxWidth = Math.min(maxAllowedWidth, Math.min(400, textWidth + 24));

            if (shulkerMessageRenderer == null
                    || !translated.equals(shulkerMessageText)
                    || boxWidth != shulkerMessageBoxWidth
                    || (now - shulkerMessageCreatedAtMs) > SHULKER_REMINDER_REFRESH_MS) {
                MessageRenderer renderer = new MessageRenderer(0xA0000000, 0)
                        .setBackgroundStyle(true, false)
                        .setCentered(true, false)
                        .setExpandUp(true)
                        .setMessageBoxWidth(boxWidth);
                renderer.addMessage(
                        Message.MessageType.WARNING,
                        SHULKER_REMINDER_LIFETIME_MS,
                        "pwt_printer.message.clear_hotbar_shulker_slot",
                        slotLabel
                );
                shulkerMessageRenderer = renderer;
                shulkerMessageText = translated;
                shulkerMessageBoxWidth = boxWidth;
                shulkerMessageCreatedAtMs = now;
            }
            lastShulkerBlockedSlots = blockedSlots;
            lastShulkerGuiWidth = guiWidth;
            lastShulkerLanguage = language;
        }

        shulkerMessageRenderer.drawMessages(ctx, guiWidth / 2, ctx.guiHeight() - 76);
    }

    private void clearShulkerReminder() {
        shulkerMessageRenderer = null;
        shulkerMessageText = null;
        lastShulkerBlockedSlots = null;
        lastShulkerLanguage = null;
        lastShulkerGuiWidth = 0;
        shulkerMessageBoxWidth = 0;
        shulkerMessageCreatedAtMs = 0L;
    }

    private int renderStatusHud(GuiContext ctx, Minecraft mc, PrinterSettings settings) {
        PrinterSettings.HudDisplayMode displayMode = settings.hudDisplayMode();
        if (displayMode == PrinterSettings.HudDisplayMode.OFF) {
            return 0;
        }
        PrinterModeController controller = PrinterModeController.get();
        boolean enabled = controller.isEnabled();
        if (displayMode == PrinterSettings.HudDisplayMode.RUNNING_ONLY && !enabled) {
            return 0;
        }

        Font font = mc.font;
        refreshStatusCacheIfNeeded(mc, font, settings, controller, enabled);
        List<HudLine> lines = cachedLines;
        if (lines.isEmpty()) {
            return 0;
        }

        int padX = 5;
        int padY = 4;
        int lineHeight = 10;
        int boxW = cachedMaxWidth + padX * 2;
        int boxH = lines.size() * lineHeight + padY * 2 - 1;

        int screenW = ctx.guiWidth();
        int screenH = ctx.guiHeight();
        int offsetX = settings.hudOffsetX();
        int offsetY = settings.hudOffsetY();

        int boxX = switch (settings.hudPosition()) {
            case TOP_RIGHT, BOTTOM_RIGHT -> Math.max(2, screenW - boxW - offsetX);
            case TOP_LEFT, BOTTOM_LEFT -> offsetX;
        };
        int boxY = switch (settings.hudPosition()) {
            case BOTTOM_LEFT, BOTTOM_RIGHT -> Math.max(2, screenH - boxH - offsetY);
            case TOP_LEFT, TOP_RIGHT -> offsetY;
        };

        if (settings.hudDrawBackground()) {
            ctx.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xAA101418);
            ctx.outline(boxX, boxY, boxW, boxH, 0xCC3C4A5A);
        }

        int textY = boxY + padY;
        for (int i = 0, n = lines.size(); i < n; i++) {
            HudLine line = lines.get(i);
            ctx.drawString(font, line.text(), boxX + padX, textY, line.color(), true);
            textY += lineHeight;
        }

        return settings.hudPosition() == PrinterSettings.HudPosition.BOTTOM_RIGHT ? boxH + 4 : 0;
    }

    private void refreshStatusCacheIfNeeded(
            Minecraft mc,
            Font font,
            PrinterSettings settings,
            PrinterModeController controller,
            boolean enabled
    ) {
        PrinterMode mode = enabled ? controller.runningMode() : settings.activeMode();
        PrinterServerGuard guard = PrinterServerGuard.get();
        PrinterServerGuard.State serverState = guard.state();
        boolean serverReady = guard.isReady();
        ProtocolHelloS2C hello = guard.serverHello();
        String serverMcVersion = hello != null ? hello.serverMcVersion() : null;
        int serverProtocolVersion = hello != null ? hello.protocolVersion() : -1;
        boolean showServerStatus = settings.hudShowServerStatus();
        boolean showQueueDetails = settings.hudShowQueueDetails();

        int inFlight = 0;
        int maxInFlight = 0;
        ClientPrinterStateEngine.SchedulerState engineState = null;
        int displayHotbar = 0;
        ScheduleMode scheduleMode = null;
        if (showQueueDetails && serverReady) {
            ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
            inFlight = engine.inFlightCount();
            maxInFlight = engine.maxInFlightRequests();
            engineState = engine.state();
            scheduleMode = engine.scheduleMode();
            displayHotbar = ((mode == PrinterMode.MINE || mode == PrinterMode.BEDROCK)
                    ? engine.toolHotbarSlot()
                    : engine.printerHotbarSlot()) + 1;
        }

        var compat = guard.compatFilter();
        int skippedBlocks = serverReady ? compat.unsupportedBlockCount() : 0;
        int skippedItems = serverReady ? compat.unsupportedItemCount() : 0;
        boolean floatingCandlesEnabled = settings.floatingCandlesEnabled();
        String tempBlockId = floatingCandlesEnabled ? settings.floatingCandleTempBlockId() : null;
        String language = mc.getLanguageManager() != null ? mc.getLanguageManager().getSelected() : "";

        if (cacheValid
                && enabled == cachedEnabled
                && mode == cachedMode
                && serverState == cachedServerState
                && Objects.equals(serverMcVersion, cachedServerMcVersion)
                && serverProtocolVersion == cachedServerProtocolVersion
                && showServerStatus == cachedShowServerStatus
                && showQueueDetails == cachedShowQueueDetails
                && inFlight == cachedInFlight
                && maxInFlight == cachedMaxInFlight
                && engineState == cachedEngineState
                && displayHotbar == cachedDisplayHotbar
                && scheduleMode == cachedScheduleMode
                && skippedBlocks == cachedSkippedBlocks
                && skippedItems == cachedSkippedItems
                && floatingCandlesEnabled == cachedFloatingCandlesEnabled
                && Objects.equals(tempBlockId, cachedTempBlockId)
                && Objects.equals(language, cachedLanguage)) {
            return;
        }

        List<HudLine> lines = new ArrayList<>(5);
        String modeLabel = PrinterOptionEntries.ModeEntry.fromMode(mode).getDisplayName();
        String stateTag = StringUtils.translate(enabled ? "pwt_printer.hud.state_on" : "pwt_printer.hud.state_off");
        String header = StringUtils.translate("pwt_printer.hud.header", stateTag, modeLabel);
        lines.add(new HudLine(header, enabled ? 0xFF55FF55 : 0xFFCCCCCC));

        if (showServerStatus) {
            if (serverReady && serverMcVersion != null) {
                lines.add(new HudLine(
                        StringUtils.translate("pwt_printer.hud.server_ready", serverMcVersion),
                        0xFF80E5FF
                ));
            } else if (serverState == PrinterServerGuard.State.PROTOCOL_MISMATCH && hello != null) {
                lines.add(new HudLine(
                        StringUtils.translate("pwt_printer.hud.server_mismatch", serverProtocolVersion),
                        0xFFFFAA00
                ));
            } else {
                lines.add(new HudLine(
                        StringUtils.translate("pwt_printer.hud.server_missing"),
                        0xFFFF5555
                ));
            }
        }

        if (showQueueDetails && serverReady && engineState != null && scheduleMode != null) {
            lines.add(new HudLine(
                    StringUtils.translate(
                            "pwt_printer.hud.queue",
                            inFlight,
                            maxInFlight,
                            engineState.name(),
                            displayHotbar,
                            scheduleMode.name()
                    ),
                    0xFFD8DEE9
            ));
        }

        if (serverReady && (skippedBlocks > 0 || skippedItems > 0)) {
            lines.add(new HudLine(
                    StringUtils.translate("pwt_printer.hud.compat_skipped", skippedBlocks, skippedItems),
                    0xFFB0BEC5
            ));
        }

        if (floatingCandlesEnabled && tempBlockId != null) {
            FloatingCandlePlanner.TempSupportValidation validation = getCachedTempBlockValidation(tempBlockId);
            if (!validation.valid()) {
                lines.add(new HudLine(
                        StringUtils.translate(
                                "pwt_printer.hud.candle_warning",
                                tempBlockId,
                                validation.reason() == null ? "invalid" : validation.reason()
                        ),
                        0xFFFFAA00
                ));
            }
        }

        int maxWidth = 0;
        for (int i = 0, n = lines.size(); i < n; i++) {
            int w = font.width(lines.get(i).text());
            if (w > maxWidth) {
                maxWidth = w;
            }
        }

        cachedLines = lines;
        cachedMaxWidth = maxWidth;
        cachedEnabled = enabled;
        cachedMode = mode;
        cachedServerState = serverState;
        cachedServerMcVersion = serverMcVersion;
        cachedServerProtocolVersion = serverProtocolVersion;
        cachedShowServerStatus = showServerStatus;
        cachedShowQueueDetails = showQueueDetails;
        cachedInFlight = inFlight;
        cachedMaxInFlight = maxInFlight;
        cachedEngineState = engineState;
        cachedDisplayHotbar = displayHotbar;
        cachedScheduleMode = scheduleMode;
        cachedSkippedBlocks = skippedBlocks;
        cachedSkippedItems = skippedItems;
        cachedFloatingCandlesEnabled = floatingCandlesEnabled;
        cachedTempBlockId = tempBlockId;
        cachedLanguage = language;
        cacheValid = true;
    }

    private FloatingCandlePlanner.TempSupportValidation getCachedTempBlockValidation(String tempId) {
        if (Objects.equals(tempId, lastValidatedTempBlockId) && lastTempBlockValidation != null) {
            return lastTempBlockValidation;
        }
        Block block = ClientWireConverter.resolveBlockOrNull(tempId);
        FloatingCandlePlanner.TempSupportValidation validation = FloatingCandlePlanner.validateTempSupportBlock(block);
        lastValidatedTempBlockId = tempId;
        lastTempBlockValidation = validation;
        return validation;
    }
}
