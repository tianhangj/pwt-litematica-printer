package pwt.litematica.printer.client.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pwt.litematica.printer.client.compat.PlayerHeadPickHandler;

/**
 * Intercepts vanilla Ctrl+Middle-Click pick block/entity to obtain player heads
 * from player entities or world player head blocks via the companion server.
 */
@Mixin(Minecraft.class)
public abstract class MixinMinecraft {
    @Inject(method = "pickBlockOrEntity", at = @At("HEAD"), cancellable = true)
    private void pwt$onPickBlockOrEntity(CallbackInfo ci) {
        if (PlayerHeadPickHandler.get().tryHandleCtrlMiddleClick((Minecraft) (Object) this)) {
            ci.cancel();
        }
    }
}
