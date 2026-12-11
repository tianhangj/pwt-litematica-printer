package pwt.litematica.printer.client.config;

import fi.dy.masa.malilib.util.StringUtils;

/**
 * Config GUI tabs grouping PWT Litematica Printer options cleanly.
 */
public enum PrinterConfigTab {
    CORE("core"),
    QUEUE_AND_SLOTS("queue"),
    PRINT_AND_SPECIAL("print"),
    AUTO_INTERACT("interact"),
    MODES("modes"),
    HUD("hud"),
    HOTKEYS("hotkeys");

    private final String id;

    PrinterConfigTab(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public String getDisplayName() {
        return StringUtils.translate("pwt_printer.gui.tab." + id);
    }
}
