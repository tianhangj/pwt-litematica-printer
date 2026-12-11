package pwt.litematica.printer.client.compat.modmenu;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.minecraft.client.gui.screens.Screen;
import pwt.litematica.printer.client.gui.PrinterConfigGui;
import pwt.litematica.printer.common.PrinterConstants;

import java.util.Map;

/**
 * Mod Menu integration entrypoint exposing {@link PrinterConfigGui} for both the
 * versioned client mod ID and the universal wrapper mod ID.
 */
public final class PrinterModMenuApiImpl implements ModMenuApi {
    private static ConfigScreenFactory<Screen> createFactory() {
        return parent -> {
            PrinterConfigGui gui = new PrinterConfigGui();
            gui.setParent(parent);
            return gui;
        };
    }

    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return createFactory();
    }

    @Override
    public Map<String, ConfigScreenFactory<?>> getProvidedConfigScreenFactories() {
        return Map.of(PrinterConstants.MOD_ID + "-wrapper", createFactory());
    }
}
