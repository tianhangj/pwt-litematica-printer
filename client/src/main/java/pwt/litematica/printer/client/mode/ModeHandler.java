package pwt.litematica.printer.client.mode;

import net.minecraft.client.Minecraft;
import pwt.litematica.printer.client.config.PrinterMode;

/**
 * Contract for each printer automation mode (Print, Fluid, Fill, Mine, Bedrock).
 */
public interface ModeHandler {
    PrinterMode mode();

    default void onActivate(Minecraft mc) {
    }

    void onTick(Minecraft mc);

    default void onDeactivate(Minecraft mc) {
    }

    default boolean isBusy() {
        return false;
    }
}
