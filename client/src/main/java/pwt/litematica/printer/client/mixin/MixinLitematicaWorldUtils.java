package pwt.litematica.printer.client.mixin;

import fi.dy.masa.litematica.util.WorldUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pwt.litematica.printer.client.compat.EasyPlaceServerProtocolHandler;

/**
 * Intercepts legacy Litematica Easy Place ({@code WorldUtils#doEasyPlaceAction}) when
 * server-protocol Easy Place is enabled and a compatible companion server is ready.
 */
@Mixin(value = WorldUtils.class, remap = false)
public abstract class MixinLitematicaWorldUtils {
    @Inject(method = "doEasyPlaceAction", at = @At("HEAD"), cancellable = true, remap = false)
    private static void pwt$onDoEasyPlaceAction(Minecraft mc, CallbackInfoReturnable<InteractionResult> cir) {
        InteractionResult result = EasyPlaceServerProtocolHandler.get().tryHandleEasyPlace(mc, false);
        if (result != null) {
            cir.setReturnValue(result);
        }
    }
}
