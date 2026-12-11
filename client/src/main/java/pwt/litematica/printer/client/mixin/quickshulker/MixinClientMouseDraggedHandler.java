package pwt.litematica.printer.client.mixin.quickshulker;

import net.kyrptonaught.quickshulker.util.MouseDraggedHandler;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pwt.litematica.printer.client.compat.QuickShulkerClientBridge;

/**
 * Intercepts QuickShulker's {@code MouseDraggedHandler#beforeMouseClick} across 26.1.2 / 26.2 / 26.3
 * to prevent drag-bundling from conflicting with in-flight printer requests.
 */
@Mixin(value = MouseDraggedHandler.class, remap = false)
public abstract class MixinClientMouseDraggedHandler {
    @Inject(method = "beforeMouseClick", at = @At("HEAD"), cancellable = true, remap = false)
    private static void pwt$beforeMouseClick(
            AbstractContainerScreen<?> screen,
            MouseButtonEvent click,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (QuickShulkerClientBridge.interceptMouseDragStart()) {
            cir.setReturnValue(false);
        }
    }
}
