package pwt.litematica.printer.client.gui;

import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.StringUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore.Entry;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore.RequirementKind;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Renders the Missing Block Record HUD in the bottom-right corner, modeled after
 * Litematica's Material List HUD (item icon + localized item name, no quantities).
 */
public final class MissingBlockHudRenderer {
    private static final int CONTENT_MARGIN = 4;
    private static final int HEADER_HEIGHT = 12;
    private static final int LINE_HEIGHT = 16;
    private static final int OVERFLOW_HEIGHT = 12;
    private static final int BG_COLOR = 0xA0000000;
    private static final int TEXT_COLOR = 0xFFFFFFFF;
    private static final int OVERFLOW_COLOR = 0xFFAAAAAA;

    private record RenderRow(ItemStack stack, String name) {
    }

    private MissingBlockHudRenderer() {
    }

    public static void render(
            GuiContext ctx,
            Minecraft mc,
            PrinterSettings settings,
            int extraBottomOffsetPx
    ) {
        if (!settings.missingBlockRecordEnabled() || mc.player == null || mc.level == null) {
            return;
        }
        List<Entry> entries = MissingBlockTracker.get().snapshot();
        if (entries.isEmpty()) {
            return;
        }
        double scale = settings.missingBlockHudScale();
        if (scale <= 0.0) {
            return;
        }

        int maxLines = settings.missingBlockHudMaxLines();
        int visibleCount = Math.min(entries.size(), maxLines);
        boolean hasOverflow = entries.size() > visibleCount;

        Font font = mc.font;
        List<RenderRow> rows = new ArrayList<>(visibleCount);
        int maxNameWidth = 0;
        for (int i = 0; i < visibleCount; i++) {
            Entry entry = entries.get(i);
            ItemStack iconStack = buildDisplayStack(entry);
            String name = !iconStack.isEmpty() ? iconStack.getHoverName().getString() : entry.itemId();
            if (entry.kind() == RequirementKind.EMPTY_SHULKER) {
                name = name + StringUtils.translate("pwt_printer.hud.missing_blocks.empty_shulker_suffix");
            }
            maxNameWidth = Math.max(maxNameWidth, font.width(name));
            rows.add(new RenderRow(iconStack, name));
        }

        String title = GuiBase.TXT_BOLD
                + StringUtils.translate("pwt_printer.hud.missing_blocks.title")
                + GuiBase.TXT_RST;
        String overflowText = hasOverflow
                ? StringUtils.translate("pwt_printer.hud.missing_blocks.more", entries.size() - visibleCount)
                : null;

        int contentWidth = Math.max(font.width(title) + 4, 18 + maxNameWidth + 4);
        if (overflowText != null) {
            contentWidth = Math.max(contentWidth, 18 + font.width(overflowText) + 4);
        }
        int contentHeight = HEADER_HEIGHT + visibleCount * LINE_HEIGHT + (hasOverflow ? OVERFLOW_HEIGHT : 0);
        int boxW = contentWidth + CONTENT_MARGIN * 2;
        int boxH = contentHeight + CONTENT_MARGIN * 2;

        int screenW = (int) (ctx.guiWidth() / scale);
        int screenH = (int) (ctx.guiHeight() / scale);
        int offsetX = (int) (settings.missingBlockHudOffsetX() / scale);
        int offsetY = (int) ((settings.missingBlockHudOffsetY() + Math.max(0, extraBottomOffsetPx)) / scale);

        int boxX = Math.max(2, screenW - boxW - offsetX);
        int boxY = Math.max(2, screenH - boxH - offsetY);
        int contentX = boxX + CONTENT_MARGIN;
        int contentY = boxY + CONTENT_MARGIN;

        boolean scaled = scale != 1.0;
        if (scaled) {
            ctx.pose().pushMatrix();
            ctx.pose().scale((float) scale, (float) scale);
        }
        try {
            boolean drawBg = settings.hudDrawBackground();
            if (drawBg) {
                ctx.fill(boxX, boxY, boxX + boxW, boxY + boxH, BG_COLOR);
            }

            int iconY = contentY + HEADER_HEIGHT;
            for (RenderRow row : rows) {
                if (!row.stack().isEmpty()) {
                    ctx.renderItem(row.stack(), contentX, iconY);
                }
                iconY += LINE_HEIGHT;
            }

            boolean shadow = !drawBg;
            ctx.drawString(font, title, contentX + 2, contentY + 2, TEXT_COLOR, shadow);

            int textX = contentX + 18;
            int textY = contentY + 16;
            for (RenderRow row : rows) {
                ctx.drawString(font, row.name(), textX, textY, TEXT_COLOR, shadow);
                textY += LINE_HEIGHT;
            }
            if (overflowText != null) {
                ctx.drawString(font, overflowText, textX, textY, OVERFLOW_COLOR, shadow);
            }
        } finally {
            if (scaled) {
                ctx.pose().popMatrix();
            }
        }
    }

    private static ItemStack buildDisplayStack(Entry entry) {
        Optional<Item> itemOpt = ClientWireConverter.resolveItem(entry.itemId());
        if (itemOpt.isEmpty()) {
            return ItemStack.EMPTY;
        }
        Item item = itemOpt.get();
        if (entry.kind() == RequirementKind.WATER_POTION && item == Items.POTION) {
            return PotionContents.createItemStack(Items.POTION, Potions.WATER);
        }
        return new ItemStack(item);
    }
}
