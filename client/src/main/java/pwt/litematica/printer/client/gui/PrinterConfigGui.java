package pwt.litematica.printer.client.gui;

import fi.dy.masa.malilib.MaLiLibConfigs;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.config.IConfigResettable;
import fi.dy.masa.malilib.config.IConfigStringList;
import fi.dy.masa.malilib.config.IConfigValue;
import fi.dy.masa.malilib.config.options.ConfigStringList;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.button.ConfigButtonStringList;
import fi.dy.masa.malilib.gui.interfaces.IConfigInfoProvider;
import fi.dy.masa.malilib.gui.interfaces.IKeybindConfigGui;
import fi.dy.masa.malilib.gui.widgets.WidgetConfigOption;
import fi.dy.masa.malilib.gui.widgets.WidgetListConfigOptions;
import fi.dy.masa.malilib.gui.widgets.WidgetListConfigOptionsBase;
import fi.dy.masa.malilib.gui.wrappers.TextFieldType;
import fi.dy.masa.malilib.render.GuiContext;
import fi.dy.masa.malilib.util.StringUtils;
import pwt.litematica.printer.client.config.PrinterConfigTab;
import pwt.litematica.printer.client.config.PrinterConfigs;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.common.PrinterConstants;

import java.util.List;

/**
 * MaLiLib-backed tabbed configuration GUI for PWT Litematica Printer.
 */
public final class PrinterConfigGui extends GuiConfigsBase {
    private static PrinterConfigTab currentTab = PrinterConfigTab.CORE;

    public PrinterConfigGui() {
        super(10, 50, PrinterConstants.MOD_ID, null, "pwt_printer.gui.title.configs", PrinterConstants.MOD_ID);
    }

    @Override
    public void initGui() {
        super.initGui();
        this.clearOptions();

        int x = 10;
        int y = 26;
        for (PrinterConfigTab tab : PrinterConfigTab.values()) {
            String label = tab.getDisplayName();
            int width = this.getStringWidth(label) + 10;
            if (x + width > this.getScreenWidth() - 10) {
                x = 10;
                y += 22;
            }
            ButtonGeneric button = new ButtonGeneric(x, y, width, 20, label);
            button.setEnabled(tab != currentTab);
            this.addButton(button, (btn, mouseButton) -> {
                currentTab = tab;
                this.reCreateListWidget();
                if (this.getListWidget() != null) {
                    this.getListWidget().resetScrollbarPosition();
                }
                this.initGui();
            });
            x += width + 2;
        }
    }

    @Override
    protected WidgetListConfigOptions createListWidget(int listX, int listY) {
        return new WidgetListConfigOptions(
                listX,
                listY,
                this.getBrowserWidth(),
                this.getBrowserHeight(),
                this.getConfigWidth(),
                0.0f,
                this.useKeybindSearch(),
                this
        ) {
            @Override
            protected WidgetConfigOption createListEntryWidget(
                    int x,
                    int y,
                    int listIndex,
                    boolean isOdd,
                    ConfigOptionWrapper wrapper
            ) {
                return new PrinterWidgetConfigOption(
                        x,
                        y,
                        this.browserEntryWidth,
                        this.browserEntryHeight,
                        this.maxLabelWidth,
                        this.configWidth,
                        wrapper,
                        listIndex,
                        this.parent,
                        this
                );
            }
        };
    }

    @Override
    public void drawContents(GuiContext ctx, int mouseX, int mouseY, float partialTicks) {
        super.drawContents(ctx, mouseX, mouseY, partialTicks);
        drawServerStatusBadge(ctx);
    }

    private void drawServerStatusBadge(GuiContext ctx) {
        PrinterServerGuard guard = PrinterServerGuard.get();
        String badge;
        int color;
        if (guard.isReady() && guard.serverHello() != null) {
            badge = StringUtils.translate(
                    "pwt_printer.gui.badge.server_ready",
                    guard.serverHello().serverMcVersion()
            );
            color = 0xFF55FF55;
        } else if (guard.state() == PrinterServerGuard.State.PROTOCOL_MISMATCH) {
            badge = StringUtils.translate("pwt_printer.gui.badge.server_mismatch");
            color = 0xFFFFAA00;
        } else {
            badge = StringUtils.translate("pwt_printer.gui.badge.server_locked");
            color = 0xFFFF5555;
        }
        int width = this.getStringWidth(badge);
        boolean switcherEnabled = MaLiLibConfigs.Generic.ENABLE_CONFIG_SWITCHER.getBooleanValue();
        int rightEdge = switcherEnabled ? this.getScreenWidth() - 162 : this.getScreenWidth() - 12;
        int x = rightEdge - width;
        if (x > this.getStringWidth(this.getTitleString()) + 24) {
            this.drawStringWithShadow(ctx, badge, x, 9, color);
        }
    }

    @Override
    protected boolean useKeybindSearch() {
        return currentTab == PrinterConfigTab.HOTKEYS;
    }

    @Override
    public List<ConfigOptionWrapper> getConfigs() {
        List<? extends IConfigBase> options = PrinterConfigs.getOptionsForTab(currentTab);
        return ConfigOptionWrapper.createFor(options);
    }

    @Override
    protected void onSettingsChanged() {
        super.onSettingsChanged();
        PrinterConfigs.getInstance().syncAllToRuntime();
        PrinterConfigs.getInstance().save();
    }

    /**
     * Custom config option row widget that places a block-selector button inline alongside
     * regular controls for block/list options instead of placing buttons at the top-right.
     */
    private static final class PrinterWidgetConfigOption extends WidgetConfigOption {
        private PrinterWidgetConfigOption(
                int x,
                int y,
                int width,
                int height,
                int labelWidth,
                int configWidth,
                ConfigOptionWrapper wrapper,
                int listIndex,
                IKeybindConfigGui host,
                WidgetListConfigOptionsBase<?, ?> parent
        ) {
            super(x, y, width, height, labelWidth, configWidth, wrapper, listIndex, host, parent);
        }

        @Override
        protected void addConfigOption(int x, int y, int labelWidth, int configWidth, IConfigBase config) {
            boolean isCandleTemp = config == PrinterConfigs.FLOATING_CANDLE_TEMP_BLOCK;
            String listTitleKey = selectorTitleKeyFor(config);
            if (!isCandleTemp && listTitleKey == null) {
                super.addConfigOption(x, y, labelWidth, configWidth, config);
                return;
            }

            // Note: WidgetConfigOption's super constructor invokes this method before subclass fields initialize.
            this.addLabel(x, y + 8, labelWidth, 8, 0xFFFFFFFF, config.getConfigGuiDisplayName());
            addInlineConfigComment(x, y + 6, labelWidth, config);

            int controlX = x + labelWidth + 10;
            int controlY = y + 1;
            int controlH = 20;
            int resetX = controlX + configWidth + 2;

            String selectLabel = StringUtils.translate("pwt_printer.gui.button.select_block");
            int selectBtnW = Math.max(48, this.getStringWidth(selectLabel) + 10);
            int mainControlW = Math.max(60, configWidth - selectBtnW - 2);

            PrinterConfigGui parentGui = (PrinterConfigGui) this.host;
            if (isCandleTemp) {
                this.addConfigTextFieldEntry(
                        controlX,
                        controlY,
                        resetX,
                        mainControlW,
                        controlH,
                        (IConfigValue) config,
                        TextFieldType.STRING.setMaxLength(this.maxTextfieldTextLength)
                );
                ButtonGeneric selectBtn = new ButtonGeneric(
                        controlX + mainControlW + 2,
                        controlY,
                        selectBtnW,
                        controlH,
                        selectLabel
                );
                this.addButton(selectBtn, (btn, mouseButton) ->
                        GuiBase.openGui(BlockItemSelectorScreen.forFloatingCandleTempBlock(parentGui))
                );
            } else {
                ConfigButtonStringList listBtn = new ConfigButtonStringList(
                        controlX,
                        controlY,
                        mainControlW,
                        controlH,
                        (IConfigStringList) config,
                        this.host,
                        this.host.getDialogHandler()
                );
                this.addConfigButtonEntry(resetX, controlY, (IConfigResettable) config, listBtn);
                ButtonGeneric selectBtn = new ButtonGeneric(
                        controlX + mainControlW + 2,
                        controlY,
                        selectBtnW,
                        controlH,
                        selectLabel
                );
                this.addButton(selectBtn, (btn, mouseButton) ->
                        GuiBase.openGui(openSelectorForList(parentGui, listTitleKey, (ConfigStringList) config))
                );
            }
        }

        private static BlockItemSelectorScreen openSelectorForList(
                PrinterConfigGui parentGui,
                String listTitleKey,
                ConfigStringList config
        ) {
            if (config == PrinterConfigs.BEDROCK_TEMP_SUPPORT_BLOCKS) {
                return BlockItemSelectorScreen.forBedrockTempSupportBlocks(parentGui);
            }
            if (config == PrinterConfigs.BEDROCK_BREAK_BLOCKS) {
                return BlockItemSelectorScreen.forBedrockBreakBlocks(parentGui);
            }
            return BlockItemSelectorScreen.forStringList(parentGui, listTitleKey, config);
        }

        private void addInlineConfigComment(int x, int y, int labelWidth, IConfigBase config) {
            IConfigInfoProvider hoverInfoProvider = this.host.getHoverInfoProvider();
            String commentStr = hoverInfoProvider != null
                    ? hoverInfoProvider.getHoverInfo(config)
                    : config.getComment();
            if (commentStr != null && !commentStr.isEmpty()) {
                this.addConfigComment(x, y, labelWidth, 12, commentStr);
            }
        }

        private static String selectorTitleKeyFor(IConfigBase config) {
            if (config == PrinterConfigs.FLUID_REPLACEMENT_BLOCKS) {
                return "pwt_printer.gui.title.selector.fluid";
            }
            if (config == PrinterConfigs.FILL_BLOCKS) {
                return "pwt_printer.gui.title.selector.fill";
            }
            if (config == PrinterConfigs.MINE_FILTER_BLOCKS) {
                return "pwt_printer.gui.title.selector.mine";
            }
            if (config == PrinterConfigs.BEDROCK_TEMP_SUPPORT_BLOCKS) {
                return "pwt_printer.gui.title.selector.bedrock_support";
            }
            if (config == PrinterConfigs.BEDROCK_BREAK_BLOCKS) {
                return "pwt_printer.gui.title.selector.bedrock_break";
            }
            return null;
        }
    }
}
