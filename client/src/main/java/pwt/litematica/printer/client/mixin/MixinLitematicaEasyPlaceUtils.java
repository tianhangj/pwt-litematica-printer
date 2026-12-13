package pwt.litematica.printer.client.mixin;

import fi.dy.masa.litematica.util.EasyPlaceUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pwt.litematica.printer.client.compat.EasyPlaceServerProtocolHandler;

/**
 * Intercepts post-rewrite Litematica Easy Place ({@code EasyPlaceUtils#handleEasyPlace}) when
 * server-protocol Easy Place is enabled and a compatible companion server is ready.
 */
@Mixin(value = EasyPlaceUtils.class, remap = false)
public abstract class MixinLitematicaEasyPlaceUtils {
    @Inject(method = "handleEasyPlace", at = @At("HEAD"), cancellable = true, remap = false)
    private static void pwt$onHandleEasyPlace(CallbackInfoReturnable<InteractionResult> cir) {
        InteractionResult result = EasyPlaceServerProtocolHandler.get().tryHandleEasyPlace(Minecraft.getInstance(), true);
        if (result != null) {
            cir.setReturnValue(result);
        }
    }
}
