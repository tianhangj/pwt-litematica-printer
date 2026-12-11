package pwt.litematica.printer.server.mixin.quickshulker;

import net.kyrptonaught.quickshulker.util.BundleHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ensures server-side QuickShulker bundle/unbundle/transfer actions immediately broadcast
 * inventory menu changes to the player.
 */
@Mixin(value = BundleHelper.class, remap = false)
public abstract class MixinServerBundleHelper {
    @Inject(
            method = "bundleItemIntoStack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterBundleNoSlot(
            Player player,
            ItemStack hostStack,
            ItemStack insertStack,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        pwt$syncPlayerMenu(player, cir);
    }

    @Inject(
            method = "bundleItemIntoStack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterBundleWithSlot(
            Player player,
            ItemStack hostStack,
            ItemStack insertStack,
            Slot slot,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        pwt$syncPlayerMenu(player, cir);
    }

    @Inject(
            method = "unbundleStackIntoSlot(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterUnbundle(
            Player player,
            ItemStack hostStack,
            Slot unbundleSlot,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        pwt$syncPlayerMenu(player, cir);
    }

    @Inject(
            method = "transferItemsToShulker(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
            at = @At("RETURN"),
            remap = false
    )
    private static void pwt$afterTransfer(
            Player player,
            ItemStack hostStack,
            ItemStack insertStack,
            CallbackInfoReturnable<Boolean> cir,
            CallbackInfo ci
    ) {
        pwt$syncPlayerMenu(player, cir);
    }

    private static void pwt$syncPlayerMenu(Player player, CallbackInfoReturnable<Boolean> cir) {
        if (player instanceof ServerPlayer serverPlayer && cir != null && Boolean.TRUE.equals(cir.getReturnValue())) {
            serverPlayer.inventoryMenu.broadcastChanges();
            if (serverPlayer.containerMenu != serverPlayer.inventoryMenu) {
                serverPlayer.containerMenu.broadcastChanges();
            }
        }
    }
}
