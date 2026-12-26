package pwt.litematica.printer.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;

/**
 * Detects local player container clicks and creative/pick-item actions so the printer state engine
 * immediately reconciles or triggers a drain-and-resync barrier.
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MixinMultiPlayerGameMode {
    @Inject(method = "handleContainerInput", at = @At("HEAD"))
    private void pwt$onHandleContainerInputPre(
            int containerId,
            int slotNum,
            int buttonNum,
            ContainerInput containerInput,
            Player player,
            CallbackInfo ci
    ) {
        ClientPrinterStateEngine.get().onLocalContainerClickPre(Minecraft.getInstance(), containerId, slotNum, player);
    }

    @Inject(method = "handleContainerInput", at = @At("TAIL"))
    private void pwt$onHandleContainerInputPost(
            int containerId,
            int slotNum,
            int buttonNum,
            ContainerInput containerInput,
            Player player,
            CallbackInfo ci
    ) {
        ClientPrinterStateEngine.get().onLocalContainerClickPost(Minecraft.getInstance(), containerId, slotNum, player);
    }

    @Inject(method = "handleCreativeModeItemAdd", at = @At("TAIL"))
    private void pwt$onHandleCreativeModeItemAdd(ItemStack clicked, int slot, CallbackInfo ci) {
        ClientPrinterStateEngine.get().onLocalCreativeModeItemAdd(Minecraft.getInstance(), clicked, slot);
    }

    @Inject(method = "handlePickItemFromBlock", at = @At("TAIL"))
    private void pwt$onHandlePickItemFromBlock(BlockPos pos, boolean includeData, CallbackInfo ci) {
        ClientPrinterStateEngine.get().onLocalPickItem(Minecraft.getInstance());
    }

    @Inject(method = "handlePickItemFromEntity", at = @At("TAIL"))
    private void pwt$onHandlePickItemFromEntity(Entity entity, boolean includeData, CallbackInfo ci) {
        ClientPrinterStateEngine.get().onLocalPickItem(Minecraft.getInstance());
    }
}
