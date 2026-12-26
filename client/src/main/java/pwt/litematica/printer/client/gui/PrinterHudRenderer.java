package pwt.litematica.printer.client.gui;

import fi.dy.masa.malilib.gui.Message;
import fi.dy.masa.malilib.interfaces.IRenderer;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.render.MessageRenderer;
import fi.dy.masa.malilib.util.StringUtils;
import org.jetbrains.annotations.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.block.Block;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterOptionEntries;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.PrinterModeController;
import pwt.litematica.printer.client.mode.print.FloatingCandlePlanner;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;

import java.util.ArrayList;
import java.util.List;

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
    private int shulkerMessageBoxWidth;
    private long shulkerMessageCreatedAtMs;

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
        List<Integer> blockedSlots = PrinterModeController.get().activeBlockedShulkerSlots(mc);
        if (blockedSlots.isEmpty()) {
            clearShulkerReminder();
            return;
        }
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
        int maxAllowedWidth = Math.max(120, ctx.guiWidth() - 20);
        int boxWidth = Math.min(maxAllowedWidth, Math.min(400, textWidth + 24));
        long now = System.currentTimeMillis();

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

        shulkerMessageRenderer.drawMessages(ctx, ctx.guiWidth() / 2, ctx.guiHeight() - 76);
    }

    private void clearShulkerReminder() {
        shulkerMessageRenderer = null;
        shulkerMessageText = null;
        shulkerMessageBoxWidth = 0;
        shulkerMessageCreatedAtMs = 0L;
    }

    private static int renderStatusHud(GuiContext ctx, Minecraft mc, PrinterSettings settings) {
        PrinterSettings.HudDisplayMode displayMode = settings.hudDisplayMode();
        if (displayMode == PrinterSettings.HudDisplayMode.OFF) {
            return 0;
        }
        if (displayMode == PrinterSettings.HudDisplayMode.RUNNING_ONLY && !PrinterModeController.get().isEnabled()) {
            return 0;
        }

        List<HudLine> lines = buildLines(settings);
        if (lines.isEmpty()) {
            return 0;
        }

        Font font = mc.font;
        int maxWidth = 0;
        for (HudLine line : lines) {
            int w = font.width(line.text());
            if (w > maxWidth) {
                maxWidth = w;
            }
        }

        int padX = 5;
        int padY = 4;
        int lineHeight = 10;
        int boxW = maxWidth + padX * 2;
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
        for (HudLine line : lines) {
            ctx.drawString(font, line.text(), boxX + padX, textY, line.color(), true);
            textY += lineHeight;
        }

        return settings.hudPosition() == PrinterSettings.HudPosition.BOTTOM_RIGHT ? boxH + 4 : 0;
    }

    private static List<HudLine> buildLines(PrinterSettings settings) {
        List<HudLine> lines = new ArrayList<>(5);
        PrinterModeController controller = PrinterModeController.get();
        boolean enabled = controller.isEnabled();
        PrinterMode mode = enabled ? controller.runningMode() : settings.activeMode();
        String modeLabel = PrinterOptionEntries.ModeEntry.fromMode(mode).getDisplayName();

        String stateTag = StringUtils.translate(enabled ? "pwt_printer.hud.state_on" : "pwt_printer.hud.state_off");
        String header = StringUtils.translate("pwt_printer.hud.header", stateTag, modeLabel);
        lines.add(new HudLine(header, enabled ? 0xFF55FF55 : 0xFFCCCCCC));

        PrinterServerGuard guard = PrinterServerGuard.get();
        if (settings.hudShowServerStatus()) {
            if (guard.isReady() && guard.serverHello() != null) {
                lines.add(new HudLine(
                        StringUtils.translate("pwt_printer.hud.server_ready", guard.serverHello().serverMcVersion()),
                        0xFF80E5FF
                ));
            } else if (guard.state() == PrinterServerGuard.State.PROTOCOL_MISMATCH && guard.serverHello() != null) {
                lines.add(new HudLine(
                        StringUtils.translate("pwt_printer.hud.server_mismatch", guard.serverHello().protocolVersion()),
                        0xFFFFAA00
                ));
            } else {
                lines.add(new HudLine(
                        StringUtils.translate("pwt_printer.hud.server_missing"),
                        0xFFFF5555
                ));
            }
        }

        if (settings.hudShowQueueDetails() && guard.isReady()) {
            ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
            String schedLabel = engine.scheduleMode().name();
            int displayHotbar = ((mode == PrinterMode.MINE || mode == PrinterMode.BEDROCK)
                    ? engine.toolHotbarSlot()
                    : engine.printerHotbarSlot()) + 1;
            lines.add(new HudLine(
                    StringUtils.translate(
                            "pwt_printer.hud.queue",
                            engine.inFlightCount(),
                            engine.maxInFlightRequests(),
                            engine.state().name(),
                            displayHotbar,
                            schedLabel
                    ),
                    0xFFD8DEE9
            ));
        }

        var compat = guard.compatFilter();
        int skippedBlocks = compat.unsupportedBlockCount();
        int skippedItems = compat.unsupportedItemCount();
        if (guard.isReady() && (skippedBlocks > 0 || skippedItems > 0)) {
            lines.add(new HudLine(
                    StringUtils.translate("pwt_printer.hud.compat_skipped", skippedBlocks, skippedItems),
                    0xFFB0BEC5
            ));
        }

        if (settings.floatingCandlesEnabled()) {
            String tempId = settings.floatingCandleTempBlockId();
            Identifier id = Identifier.tryParse(tempId);
            Block block = id != null && BuiltInRegistries.BLOCK.containsKey(id)
                    ? BuiltInRegistries.BLOCK.getValue(id)
                    : null;
            var validation = FloatingCandlePlanner.validateTempSupportBlock(block);
            if (!validation.valid()) {
                lines.add(new HudLine(
                        StringUtils.translate(
                                "pwt_printer.hud.candle_warning",
                                tempId,
                                validation.reason() == null ? "invalid" : validation.reason()
                        ),
                        0xFFFFAA00
                ));
            }
        }
        return lines;
    }
}
