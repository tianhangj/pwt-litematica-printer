package pwt.litematica.printer.client.mixin.quickshulker;

import net.kyrptonaught.quickshulker.client.ClientUtil;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pwt.litematica.printer.client.compat.QuickShulkerClientBridge;

/**
 * Intercepts QuickShulker's stable {@code ClientUtil#CheckAndSend} entry across 26.1.2 / 26.2 / 26.3
 * to drain in-flight printer requests before opening a shulker GUI.
 */
@Mixin(value = ClientUtil.class, remap = false)
public abstract class MixinClientQuickShulkerUtil {
    @Inject(method = "CheckAndSend", at = @At("HEAD"), cancellable = true, remap = false)
    private static void pwt$onCheckAndSend(ItemStack stack, int slot, CallbackInfoReturnable<Boolean> cir) {
        if (QuickShulkerClientBridge.interceptCheckAndSend(stack, slot)) {
            cir.setReturnValue(true);
        }
    }
}
