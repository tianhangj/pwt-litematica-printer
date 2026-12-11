package pwt.litematica.printer.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;

/**
 * Detects local player container clicks so conflicting slots trigger a drain-and-resync barrier.
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MixinMultiPlayerGameMode {
    @Inject(method = "handleContainerInput", at = @At("HEAD"))
    private void pwt$onHandleContainerInput(
            int containerId,
            int slotNum,
            int buttonNum,
            ContainerInput containerInput,
            Player player,
            CallbackInfo ci
    ) {
        ClientPrinterStateEngine.get().onLocalContainerClick(Minecraft.getInstance(), containerId, slotNum, player);
    }
}
