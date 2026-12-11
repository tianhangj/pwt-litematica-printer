package pwt.litematica.printer.client.config;

import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.IKeybindManager;
import fi.dy.masa.malilib.hotkeys.IKeybindProvider;
import pwt.litematica.printer.common.PrinterConstants;

/**
 * Registers PWT Litematica Printer keybinds with MaLiLib's keybind manager.
 */
public final class PrinterInputHandler implements IKeybindProvider {
    private static final PrinterInputHandler INSTANCE = new PrinterInputHandler();

    private PrinterInputHandler() {
    }

    public static PrinterInputHandler getInstance() {
        return INSTANCE;
    }

    @Override
    public void addKeysToMap(IKeybindManager manager) {
        for (IHotkey hotkey : PrinterConfigs.ALL_HOTKEYS) {
            manager.addKeybindToMap(hotkey.getKeybind());
        }
    }

    @Override
    public void addHotkeys(IKeybindManager manager) {
        manager.addHotkeysForCategory(
                PrinterConstants.MOD_ID,
                "pwt_printer.hotkeys.category",
                PrinterConfigs.ALL_HOTKEYS
        );
    }
}
