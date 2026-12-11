package pwt.litematica.printer.client.config;

import fi.dy.masa.malilib.config.ConfigManager;
import fi.dy.masa.malilib.event.InputEventHandler;
import fi.dy.masa.malilib.event.RenderEventHandler;
import fi.dy.masa.malilib.interfaces.IInitializationHandler;
import fi.dy.masa.malilib.registry.Registry;
import fi.dy.masa.malilib.util.data.ModInfo;
import pwt.litematica.printer.client.gui.PrinterConfigGui;
import pwt.litematica.printer.client.gui.PrinterHudRenderer;
import pwt.litematica.printer.common.PrinterConstants;

/**
 * MaLiLib initialization handler wiring configs, config screen factory,
 * keybind provider, and HUD renderer.
 */
public final class PrinterInitHandler implements IInitializationHandler {
    @Override
    public void registerModHandlers() {
        PrinterConfigs configs = PrinterConfigs.getInstance();
        ConfigManager.getInstance().registerConfigHandler(PrinterConstants.MOD_ID, configs);

        Registry.CONFIG_SCREEN.registerConfigScreenFactory(new ModInfo(
                PrinterConstants.MOD_ID,
                "PWT Litematica Printer",
                PrinterConfigGui::new
        ));

        InputEventHandler.getKeybindManager().registerKeybindProvider(PrinterInputHandler.getInstance());
        RenderEventHandler.getInstance().registerInGameGuiRenderer(PrinterHudRenderer.getInstance());

        configs.attachCallbacks();
    }
}
