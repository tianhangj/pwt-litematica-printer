package pwt.litematica.printer.client.gui;

import fi.dy.masa.malilib.config.options.ConfigString;
import fi.dy.masa.malilib.config.options.ConfigStringList;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiTextFieldGeneric;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.StringUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterConfigs;
import pwt.litematica.printer.client.mode.bedrock.BedrockLayoutPlanner;
import pwt.litematica.printer.client.mode.print.FloatingCandlePlanner;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.common.logic.BedrockBreakBlockRules;
import pwt.litematica.printer.common.search.PinyinSearchMatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Registry-backed visual block/item selector grid supporting English IDs, localized names,
 * Mandarin full/initial pinyin search, and fuzzy subsequence matching.
 *
 * <p>Input events are dispatched exclusively through {@link ClientPlatformAdapter} to stay compatible
 * across Minecraft 26.1.2/26.2 (GLFW) and 26.3 (LWJGL SDL).
 */
public final class BlockItemSelectorScreen extends GuiBase {
    private static final int CELL_SIZE = 22;
    private static final int GRID_TOP = 64;
    private static final int GRID_BOTTOM_MARGIN = 34;
    private static final int SIDE_MARGIN = 14;
    private static final int SCROLLBAR_WIDTH = 6;

    private enum SelectorMode {
        SINGLE_FLOATING_CANDLE,
        MULTI_STANDARD,
        MULTI_BEDROCK_SUPPORT,
        MULTI_BEDROCK_BREAK
    }

    private record BlockEntry(
            String blockId,
            Block block,
            ItemStack iconStack,
            String localizedName,
            boolean serverSupported,
            boolean complianceValid,
            @Nullable String complianceReason,
            boolean forbidden
    ) {
    }

    private final SelectorMode mode;
    private final @Nullable ConfigString singleTarget;
    private final @Nullable ConfigStringList listTarget;

    private final List<BlockEntry> allEntries = new ArrayList<>();
    private final List<BlockEntry> filteredEntries = new ArrayList<>();
    private final Set<String> selectedIds = new LinkedHashSet<>();

    private GuiTextFieldGeneric searchField;
    private String searchQuery = "";
    private boolean filterSecondaryOnly;
    private int scrollRow;

    private int gridLeft = SIDE_MARGIN;
    private int gridTop = GRID_TOP;
    private int columns = 1;
    private int visibleRows = 1;
    private @Nullable BlockEntry hoveredEntry;

    private BlockItemSelectorScreen(
            @Nullable Screen parent,
            String titleKey,
            SelectorMode mode,
            @Nullable ConfigString singleTarget,
            @Nullable ConfigStringList listTarget
    ) {
        this.setParent(parent);
        this.setTitle(StringUtils.translate(titleKey));
        this.mode = mode;
        this.singleTarget = singleTarget;
        this.listTarget = listTarget;

        if (mode == SelectorMode.SINGLE_FLOATING_CANDLE && singleTarget != null) {
            String current = singleTarget.getStringValue();
            if (current != null && !current.isBlank()) {
                selectedIds.add(current.trim());
            }
        } else if (listTarget != null) {
            if (mode == SelectorMode.MULTI_BEDROCK_BREAK) {
                selectedIds.addAll(BedrockBreakBlockRules.sanitizeBreakBlockIds(
                        listTarget.getStrings(),
                        PrinterConfigs.BEDROCK_TEMP_SUPPORT_BLOCKS.getStrings()
                ));
            } else if (mode == SelectorMode.MULTI_BEDROCK_SUPPORT) {
                selectedIds.addAll(BedrockBreakBlockRules.normalizeBlockIds(listTarget.getStrings()));
            } else {
                for (String s : listTarget.getStrings()) {
                    if (s != null && !s.isBlank()) {
                        selectedIds.add(s.trim());
                    }
                }
            }
        }
        buildCatalog();
    }

    public static BlockItemSelectorScreen forFloatingCandleTempBlock(@Nullable Screen parent) {
        return new BlockItemSelectorScreen(
                parent,
                "pwt_printer.gui.title.selector.floating_candle",
                SelectorMode.SINGLE_FLOATING_CANDLE,
                PrinterConfigs.FLOATING_CANDLE_TEMP_BLOCK,
                null
        );
    }

    public static BlockItemSelectorScreen forStringList(
            @Nullable Screen parent,
            String titleKey,
            ConfigStringList targetConfig
    ) {
        return new BlockItemSelectorScreen(parent, titleKey, SelectorMode.MULTI_STANDARD, null, targetConfig);
    }

    public static BlockItemSelectorScreen forBedrockTempSupportBlocks(@Nullable Screen parent) {
        return new BlockItemSelectorScreen(
                parent,
                "pwt_printer.gui.title.selector.bedrock_support",
                SelectorMode.MULTI_BEDROCK_SUPPORT,
                null,
                PrinterConfigs.BEDROCK_TEMP_SUPPORT_BLOCKS
        );
    }

    public static BlockItemSelectorScreen forBedrockBreakBlocks(@Nullable Screen parent) {
        return new BlockItemSelectorScreen(
                parent,
                "pwt_printer.gui.title.selector.bedrock_break",
                SelectorMode.MULTI_BEDROCK_BREAK,
                null,
                PrinterConfigs.BEDROCK_BREAK_BLOCKS
        );
    }

    private void buildCatalog() {
        allEntries.clear();
        var compat = PrinterServerGuard.get().compatFilter();
        List<String> bedrockSupportIds = mode == SelectorMode.MULTI_BEDROCK_BREAK
                ? PrinterConfigs.BEDROCK_TEMP_SUPPORT_BLOCKS.getStrings()
                : List.of();
        for (Map.Entry<ResourceKey<Block>, Block> entry : BuiltInRegistries.BLOCK.entrySet()) {
            Identifier id = entry.getKey().identifier();
            Block block = entry.getValue();
            if (block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
                continue;
            }
            String blockId = id.toString();
            Item item = block.asItem();
            ItemStack stack = item != Items.AIR ? new ItemStack(item) : ItemStack.EMPTY;
            String localized = !stack.isEmpty() ? stack.getHoverName().getString() : block.getName().getString();
            boolean supported = compat.isBlockSupported(block);
            boolean complianceValid = true;
            String complianceReason = null;
            boolean forbidden = false;
            if (mode == SelectorMode.SINGLE_FLOATING_CANDLE) {
                FloatingCandlePlanner.TempSupportValidation validation = FloatingCandlePlanner.validateTempSupportBlock(block);
                complianceValid = validation.valid();
                complianceReason = validation.reason();
            } else if (mode == SelectorMode.MULTI_BEDROCK_SUPPORT) {
                BedrockLayoutPlanner.StaticSupportValidation validation = BedrockLayoutPlanner.validateTempSupportBlockStatic(block);
                complianceValid = validation.valid();
                complianceReason = validation.reason();
            } else if (mode == SelectorMode.MULTI_BEDROCK_BREAK) {
                forbidden = BedrockBreakBlockRules.isForbiddenBreakBlock(blockId, bedrockSupportIds);
            }
            allEntries.add(new BlockEntry(
                    blockId,
                    block,
                    stack,
                    localized,
                    supported,
                    complianceValid,
                    complianceReason,
                    forbidden
            ));
        }

        // Put selected items first, then compliant/allowed items, then by ID.
        allEntries.sort(Comparator
                .comparing((BlockEntry e) -> !selectedIds.contains(e.blockId()))
                .thenComparing(e -> mode == SelectorMode.SINGLE_FLOATING_CANDLE && !e.complianceValid())
                .thenComparing(e -> mode == SelectorMode.MULTI_BEDROCK_SUPPORT && !e.complianceValid())
                .thenComparing(e -> mode == SelectorMode.MULTI_BEDROCK_BREAK && e.forbidden())
                .thenComparing(BlockEntry::blockId));
        rebuildFiltered();
    }

    private void rebuildFiltered() {
        filteredEntries.clear();
        for (BlockEntry entry : allEntries) {
            if (filterSecondaryOnly) {
                if (mode == SelectorMode.SINGLE_FLOATING_CANDLE) {
                    if (!entry.complianceValid()) {
                        continue;
                    }
                } else if (!selectedIds.contains(entry.blockId())) {
                    continue;
                }
            }
            if (PinyinSearchMatcher.matches(searchQuery, entry.blockId(), entry.localizedName())) {
                filteredEntries.add(entry);
            }
        }
        clampScrollRow();
    }

    @Override
    public void initGui() {
        super.initGui();

        int searchWidth = Math.min(260, Math.max(120, this.getScreenWidth() - 260));
        this.searchField = new GuiTextFieldGeneric(SIDE_MARGIN, 30, searchWidth, 18, this.font);
        this.searchField.setMaxLengthWrapper(128);
        this.searchField.setValueWrapper(this.searchQuery);
        this.searchField.setFocusedWrapper(true);
        this.addTextField(this.searchField, field -> {
            this.searchQuery = field.getValueWrapper();
            this.scrollRow = 0;
            this.rebuildFiltered();
            return true;
        });

        boolean isSingleCandle = mode == SelectorMode.SINGLE_FLOATING_CANDLE;
        int btnX = SIDE_MARGIN + searchWidth + 8;
        String filterKey = isSingleCandle
                ? (filterSecondaryOnly ? "pwt_printer.gui.selector.filter_compliant_on" : "pwt_printer.gui.selector.filter_compliant_off")
                : (filterSecondaryOnly ? "pwt_printer.gui.selector.filter_selected_on" : "pwt_printer.gui.selector.filter_selected_off");
        String filterLabel = StringUtils.translate(filterKey);
        int filterW = this.getStringWidth(filterLabel) + 12;
        this.addButton(new ButtonGeneric(btnX, 29, filterW, 20, filterLabel), (b, m) -> {
            this.filterSecondaryOnly = !this.filterSecondaryOnly;
            this.scrollRow = 0;
            this.rebuildFiltered();
            this.initGui();
        });
        btnX += filterW + 4;

        if (!isSingleCandle) {
            String clearLabel = StringUtils.translate("pwt_printer.gui.selector.clear");
            int clearW = this.getStringWidth(clearLabel) + 12;
            this.addButton(new ButtonGeneric(btnX, 29, clearW, 20, clearLabel), (b, m) -> {
                this.selectedIds.clear();
                this.rebuildFiltered();
            });
        }

        int bottomY = this.getScreenHeight() - 26;
        String saveLabel = StringUtils.translate("pwt_printer.gui.selector.save");
        int saveW = Math.max(60, this.getStringWidth(saveLabel) + 14);
        String cancelLabel = StringUtils.translate("pwt_printer.gui.selector.cancel");
        int cancelW = Math.max(60, this.getStringWidth(cancelLabel) + 14);

        this.addButton(new ButtonGeneric(this.getScreenWidth() - SIDE_MARGIN - saveW, bottomY, saveW, 20, saveLabel),
                (b, m) -> saveAndClose());
        this.addButton(new ButtonGeneric(this.getScreenWidth() - SIDE_MARGIN - saveW - 6 - cancelW, bottomY, cancelW, 20, cancelLabel),
                (b, m) -> cancelAndClose());

        recomputeGridGeometry();
    }

    private void recomputeGridGeometry() {
        this.gridLeft = SIDE_MARGIN;
        this.gridTop = GRID_TOP;
        int usableWidth = Math.max(CELL_SIZE, this.getScreenWidth() - SIDE_MARGIN * 2 - SCROLLBAR_WIDTH - 4);
        int usableHeight = Math.max(CELL_SIZE, this.getScreenHeight() - GRID_TOP - GRID_BOTTOM_MARGIN);
        this.columns = Math.max(1, usableWidth / CELL_SIZE);
        this.visibleRows = Math.max(1, usableHeight / CELL_SIZE);
        clampScrollRow();
    }

    private int totalRows() {
        return Math.max(1, (filteredEntries.size() + columns - 1) / columns);
    }

    private int maxScrollRow() {
        return Math.max(0, totalRows() - visibleRows);
    }

    private void clampScrollRow() {
        int max = maxScrollRow();
        if (scrollRow < 0) {
            scrollRow = 0;
        } else if (scrollRow > max) {
            scrollRow = max;
        }
    }

    @Override
    protected void drawContents(GuiContext ctx, int mouseX, int mouseY, float partialTicks) {
        super.drawContents(ctx, mouseX, mouseY, partialTicks);

        // Search placeholder hint when empty
        if (this.searchQuery.isEmpty() && this.searchField != null) {
            this.drawString(
                    ctx,
                    StringUtils.translate("pwt_printer.gui.selector.search_hint"),
                    this.searchField.getXWrapper() + 6,
                    this.searchField.getYWrapper() + 5,
                    0xFF888888
            );
        }

        int gridWidth = columns * CELL_SIZE;
        int gridHeight = visibleRows * CELL_SIZE;
        ctx.fill(gridLeft - 2, gridTop - 2, gridLeft + gridWidth + 2, gridTop + gridHeight + 2, 0x8010141A);
        ctx.outline(gridLeft - 2, gridTop - 2, gridWidth + 4, gridHeight + 4, 0xFF3E4B5B);

        BlockEntry hovered = null;
        int startIndex = scrollRow * columns;
        int maxCells = visibleRows * columns;
        for (int i = 0; i < maxCells; i++) {
            int idx = startIndex + i;
            if (idx >= filteredEntries.size()) {
                break;
            }
            BlockEntry entry = filteredEntries.get(idx);
            int col = i % columns;
            int row = i / columns;
            int cellX = gridLeft + col * CELL_SIZE;
            int cellY = gridTop + row * CELL_SIZE;

            boolean isSelected = selectedIds.contains(entry.blockId());
            boolean isHovered = mouseX >= cellX && mouseX < cellX + CELL_SIZE
                    && mouseY >= cellY && mouseY < cellY + CELL_SIZE;
            if (isHovered) {
                hovered = entry;
            }

            boolean showCompliance = mode == SelectorMode.SINGLE_FLOATING_CANDLE || mode == SelectorMode.MULTI_BEDROCK_SUPPORT;
            int bgColor;
            if (entry.forbidden()) {
                bgColor = 0x664A1515;
            } else if (isSelected) {
                bgColor = (showCompliance && !entry.complianceValid()) ? 0xAA663C00 : 0xAA1B5E20;
            } else if (isHovered) {
                bgColor = 0x66405060;
            } else {
                bgColor = 0x44222831;
            }
            ctx.fill(cellX + 1, cellY + 1, cellX + CELL_SIZE - 1, cellY + CELL_SIZE - 1, bgColor);

            if (isSelected) {
                int borderColor = (showCompliance && !entry.complianceValid()) ? 0xFFFF9800 : 0xFF4CAF50;
                ctx.outline(cellX + 1, cellY + 1, CELL_SIZE - 2, CELL_SIZE - 2, borderColor);
            } else if (isHovered) {
                int hoverBorder = entry.forbidden() ? 0xFFE57373 : 0xFFD0DCE8;
                ctx.outline(cellX + 1, cellY + 1, CELL_SIZE - 2, CELL_SIZE - 2, hoverBorder);
            }

            if (!entry.iconStack().isEmpty()) {
                ctx.renderItem(entry.iconStack(), cellX + 3, cellY + 3);
            } else {
                String tag = abbreviateBlockId(entry.blockId());
                this.drawString(ctx, tag, cellX + 4, cellY + 7, 0xFFCCCCCC);
            }

            if (!entry.serverSupported() || entry.forbidden()) {
                ctx.fill(cellX + CELL_SIZE - 6, cellY + 2, cellX + CELL_SIZE - 2, cellY + 6, 0xFFE53935);
            } else if (showCompliance && !entry.complianceValid()) {
                ctx.fill(cellX + CELL_SIZE - 6, cellY + 2, cellX + CELL_SIZE - 2, cellY + 6, 0xFFFFB300);
            }
        }

        drawScrollbar(ctx, gridLeft + gridWidth + 5, gridTop, gridHeight);
        drawFooterStatus(ctx);
        this.hoveredEntry = hovered;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTicks) {
        this.hoveredEntry = null;
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTicks);
        if (this.hoveredEntry != null) {
            drawEntryTooltip(guiGraphics, this.hoveredEntry, mouseX, mouseY);
        }
    }

    private void drawScrollbar(GuiContext ctx, int x, int y, int height) {
        int total = totalRows();
        ctx.fill(x, y, x + SCROLLBAR_WIDTH, y + height, 0x661E242E);
        if (total <= visibleRows) {
            ctx.fill(x + 1, y + 1, x + SCROLLBAR_WIDTH - 1, y + height - 1, 0xAA6B7D92);
            return;
        }
        int thumbHeight = Math.max(14, (height * visibleRows) / total);
        int trackSpan = Math.max(1, height - thumbHeight);
        int maxScroll = maxScrollRow();
        int thumbY = y + (maxScroll > 0 ? (trackSpan * scrollRow) / maxScroll : 0);
        ctx.fill(x + 1, thumbY, x + SCROLLBAR_WIDTH - 1, thumbY + thumbHeight, 0xFF8FA6C0);
    }

    private void drawFooterStatus(GuiContext ctx) {
        int bottomTextY = this.getScreenHeight() - 21;
        if (mode == SelectorMode.SINGLE_FLOATING_CANDLE) {
            String current = selectedIds.isEmpty() ? "minecraft:slime_block" : selectedIds.iterator().next();
            BlockEntry selected = findEntryById(current);
            if (selected != null && !selected.complianceValid()) {
                String warn = StringUtils.translate(
                        "pwt_printer.gui.selector.candle_invalid",
                        current,
                        selected.complianceReason() == null ? "invalid" : selected.complianceReason()
                );
                this.drawStringWithShadow(ctx, warn, SIDE_MARGIN, bottomTextY, 0xFFFFAA00);
            } else {
                String ok = StringUtils.translate("pwt_printer.gui.selector.candle_valid", current);
                this.drawStringWithShadow(ctx, ok, SIDE_MARGIN, bottomTextY, 0xFF55FF55);
            }
        } else {
            String countInfo = StringUtils.translate(
                    "pwt_printer.gui.selector.selected_count",
                    selectedIds.size(),
                    filteredEntries.size()
            );
            this.drawStringWithShadow(ctx, countInfo, SIDE_MARGIN, bottomTextY, 0xFFE0E0E0);
        }
    }

    private void drawEntryTooltip(GuiGraphicsExtractor guiGraphics, BlockEntry entry, int mouseX, int mouseY) {
        Minecraft mc = Minecraft.getInstance();
        boolean advanced = mc.options != null && mc.options.advancedItemTooltips;
        List<Component> lines = new ArrayList<>();

        if (!entry.iconStack().isEmpty()) {
            lines.addAll(Screen.getTooltipFromItem(mc, entry.iconStack()));
            if (lines.isEmpty()) {
                lines.add(entry.iconStack().getHoverName());
            }
            if (advanced) {
                String itemId = BuiltInRegistries.ITEM.getKey(entry.iconStack().getItem()).toString();
                if (!entry.blockId().equals(itemId)) {
                    lines.add(Component.literal(entry.blockId()).withStyle(ChatFormatting.DARK_GRAY));
                }
            }
        } else {
            lines.add(entry.block().getName());
            if (advanced) {
                lines.add(Component.literal(entry.blockId()).withStyle(ChatFormatting.DARK_GRAY));
            }
        }

        if (selectedIds.contains(entry.blockId())) {
            lines.add(Component.literal(StringUtils.translate("pwt_printer.gui.selector.tooltip_selected"))
                    .withStyle(ChatFormatting.GREEN));
        }
        if (!entry.serverSupported()) {
            lines.add(Component.literal(StringUtils.translate("pwt_printer.gui.selector.tooltip_unsupported"))
                    .withStyle(ChatFormatting.RED));
        }
        if (entry.forbidden()) {
            lines.add(Component.literal(StringUtils.translate("pwt_printer.gui.selector.tooltip_bedrock_break_forbidden"))
                    .withStyle(ChatFormatting.RED));
        }
        if (mode == SelectorMode.SINGLE_FLOATING_CANDLE) {
            if (entry.complianceValid()) {
                lines.add(Component.literal(StringUtils.translate("pwt_printer.gui.selector.tooltip_candle_ok"))
                        .withStyle(ChatFormatting.GREEN));
            } else {
                String reason = entry.complianceReason() == null ? "invalid" : entry.complianceReason();
                lines.add(Component.literal(StringUtils.translate("pwt_printer.gui.selector.tooltip_candle_bad", reason))
                        .withStyle(ChatFormatting.GOLD));
            }
        } else if (mode == SelectorMode.MULTI_BEDROCK_SUPPORT) {
            if (entry.complianceValid()) {
                lines.add(Component.literal(StringUtils.translate("pwt_printer.gui.selector.tooltip_bedrock_support_ok"))
                        .withStyle(ChatFormatting.GREEN));
            } else {
                String reason = entry.complianceReason() == null ? "invalid" : entry.complianceReason();
                lines.add(Component.literal(StringUtils.translate("pwt_printer.gui.selector.tooltip_bedrock_support_bad", reason))
                        .withStyle(ChatFormatting.GOLD));
            }
        }

        guiGraphics.setTooltipForNextFrame(
                this.font,
                lines,
                entry.iconStack().isEmpty() ? Optional.empty() : entry.iconStack().getTooltipImage(),
                mouseX,
                mouseY,
                entry.iconStack().isEmpty() ? null : entry.iconStack().get(DataComponents.TOOLTIP_STYLE)
        );
    }

    @Override
    public boolean onMouseClicked(MouseButtonEvent click, boolean doubleClick) {
        if (super.onMouseClicked(click, doubleClick)) {
            return true;
        }
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        boolean primary = platform.isPrimaryMouseButton(click);
        boolean secondary = platform.isSecondaryMouseButton(click);
        if (!primary && !secondary) {
            return false;
        }
        int mx = (int) click.x();
        int my = (int) click.y();
        int gridWidth = columns * CELL_SIZE;
        int gridHeight = visibleRows * CELL_SIZE;
        if (mx < gridLeft || mx >= gridLeft + gridWidth || my < gridTop || my >= gridTop + gridHeight) {
            return false;
        }
        int col = (mx - gridLeft) / CELL_SIZE;
        int row = (my - gridTop) / CELL_SIZE;
        int index = (scrollRow + row) * columns + col;
        if (index < 0 || index >= filteredEntries.size()) {
            return false;
        }
        BlockEntry entry = filteredEntries.get(index);
        if (entry.forbidden()) {
            selectedIds.remove(entry.blockId());
            return true;
        }
        if (mode == SelectorMode.SINGLE_FLOATING_CANDLE) {
            selectedIds.clear();
            selectedIds.add(entry.blockId());
        } else if (secondary) {
            selectedIds.remove(entry.blockId());
        } else {
            if (selectedIds.contains(entry.blockId())) {
                selectedIds.remove(entry.blockId());
            } else {
                selectedIds.add(entry.blockId());
            }
        }
        return true;
    }

    @Override
    public boolean onMouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (super.onMouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)) {
            return true;
        }
        if (verticalAmount > 0) {
            scrollRow--;
        } else if (verticalAmount < 0) {
            scrollRow++;
        }
        clampScrollRow();
        return true;
    }

    @Override
    public boolean onKeyTyped(KeyEvent input) {
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        if (platform.isEscapeKey(input)) {
            cancelAndClose();
            return true;
        }
        if (super.onKeyTyped(input)) {
            return true;
        }
        if (platform.isConfirmKey(input) && (this.searchField == null || !this.searchField.isFocusedWrapper())) {
            saveAndClose();
            return true;
        }
        return false;
    }

    private void saveAndClose() {
        if (mode == SelectorMode.SINGLE_FLOATING_CANDLE && singleTarget != null) {
            String value = selectedIds.isEmpty() ? "minecraft:slime_block" : selectedIds.iterator().next();
            singleTarget.setStringValue(value);
        } else if (listTarget != null) {
            if (mode == SelectorMode.MULTI_BEDROCK_BREAK) {
                listTarget.setStrings(BedrockBreakBlockRules.sanitizeBreakBlockIds(
                        selectedIds,
                        PrinterConfigs.BEDROCK_TEMP_SUPPORT_BLOCKS.getStrings()
                ));
            } else {
                listTarget.setStrings(new ArrayList<>(selectedIds));
            }
        }
        PrinterConfigs.getInstance().syncAllToRuntime();
        PrinterConfigs.getInstance().save();
        closeToParent();
    }

    private void cancelAndClose() {
        closeToParent();
    }

    private void closeToParent() {
        Screen parent = this.getParent();
        if (parent != null) {
            GuiBase.openGui(parent);
        } else {
            ClientPlatformAdapter.get().setCurrentScreen(Minecraft.getInstance(), null);
        }
    }

    private @Nullable BlockEntry findEntryById(String id) {
        for (BlockEntry entry : allEntries) {
            if (entry.blockId().equals(id)) {
                return entry;
            }
        }
        return null;
    }

    private static String abbreviateBlockId(String blockId) {
        int colon = blockId.indexOf(':');
        String path = colon >= 0 ? blockId.substring(colon + 1) : blockId;
        if (path.isEmpty()) {
            return "?";
        }
        if (path.length() == 1) {
            return path.toUpperCase(Locale.ROOT);
        }
        return path.substring(0, 2).toUpperCase(Locale.ROOT);
    }
}
