package pwt.litematica.printer.client.mixin;

import fi.dy.masa.litematica.util.WorldUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pwt.litematica.printer.client.compat.EasyPlaceServerProtocolHandler;
import pwt.litematica.printer.client.compat.PlayerHeadPickHandler;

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

    @Inject(method = "doSchematicWorldPickBlock", at = @At("HEAD"), cancellable = true, remap = false)
    private static void pwt$onDoSchematicWorldPickBlock(
            boolean closest,
            Minecraft mc,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (closest && PlayerHeadPickHandler.get().tryHandleCtrlMiddleClick(mc)) {
            cir.setReturnValue(true);
        }
    }
}
