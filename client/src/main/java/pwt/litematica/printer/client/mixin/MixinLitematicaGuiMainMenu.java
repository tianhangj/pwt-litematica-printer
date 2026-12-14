package pwt.litematica.printer.client.mixin;

import fi.dy.masa.litematica.gui.GuiMainMenu;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.util.StringUtils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pwt.litematica.printer.client.gui.PrinterConfigGui;

/**
 * Adds a "Printer Settings" button to Litematica's main menu in the third column,
 * aligned horizontally with Area Editor and Schematic Manager.
 */
@Mixin(value = GuiMainMenu.class, remap = false)
public abstract class MixinLitematicaGuiMainMenu extends GuiBase {
    @Invoker(value = "getButtonWidth", remap = false)
    protected abstract int pwt$invokeGetButtonWidth();

    @Inject(method = "initGui", at = @At("RETURN"), remap = false)
    private void pwt$onInitGui(CallbackInfo ci) {
        int width = this.pwt$invokeGetButtonWidth();
        int x = 12 + (width + 20) * 2;
        int y = 30 + 88;
        ButtonGeneric button = new ButtonGeneric(
                x,
                y,
                width,
                20,
                StringUtils.translate("pwt_printer.gui.button.printer_settings")
        );
        this.addButton(button, (btn, mouseButton) -> {
            PrinterConfigGui gui = new PrinterConfigGui();
            gui.setParent(this);
            GuiBase.openGui(gui);
        });
    }
}
