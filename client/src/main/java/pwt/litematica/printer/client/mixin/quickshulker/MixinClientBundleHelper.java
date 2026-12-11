package pwt.litematica.printer.client.mixin.quickshulker;

import net.kyrptonaught.quickshulker.util.BundleHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pwt.litematica.printer.client.compat.QuickShulkerClientBridge;

/**
 * Captures client-side QuickShulker {@code BundleHelper} bundle/unbundle/transfer actions
 * across 26.1.2 / 26.2 / 26.3 and notifies {@code ClientPrinterStateEngine}.
 */
@Mixin(value = BundleHelper.class, remap = false)
public abstract class MixinClientBundleHelper {
    @Inject(
            method = "bundleItemIntoStack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterClientBundleNoSlot(
            Player player,
            ItemStack hostStack,
            ItemStack insertStack,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        if (cir != null && Boolean.TRUE.equals(cir.getReturnValue())) {
            QuickShulkerClientBridge.onClientBundleOperation(player, hostStack, insertStack);
        }
    }

    @Inject(
            method = "bundleItemIntoStack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterClientBundleWithSlot(
            Player player,
            ItemStack hostStack,
            ItemStack insertStack,
            Slot slot,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        if (cir != null && Boolean.TRUE.equals(cir.getReturnValue())) {
            QuickShulkerClientBridge.onClientBundleOperation(player, hostStack, insertStack);
        }
    }

    @Inject(
            method = "unbundleStackIntoSlot(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterClientUnbundle(
            Player player,
            ItemStack hostStack,
            Slot unbundleSlot,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        if (cir != null && Boolean.TRUE.equals(cir.getReturnValue())) {
            QuickShulkerClientBridge.onClientBundleOperation(player, hostStack, unbundleSlot != null ? unbundleSlot.getItem() : null);
        }
    }

    @Inject(
            method = "transferItemsToShulker(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterClientTransfer(
            Player player,
            ItemStack hostStack,
            ItemStack insertStack,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        if (cir != null && Boolean.TRUE.equals(cir.getReturnValue())) {
            QuickShulkerClientBridge.onClientBundleOperation(player, hostStack, insertStack);
        }
    }
}
