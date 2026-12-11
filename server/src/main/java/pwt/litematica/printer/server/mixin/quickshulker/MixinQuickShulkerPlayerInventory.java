package pwt.litematica.printer.server.mixin.quickshulker;

import net.kyrptonaught.quickshulker.api.ItemInventoryContainer;
import net.kyrptonaught.quickshulker.api.QuickOpenableRegistry;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Guards QuickShulker's {@code PlayerInventoryMixin.QS$hasRemainingSpaceForItem} against
 * an NPE when the open shulker slot has been swapped to an item without a QuickShulker registration.
 * Priority 900 ensures this runs before QuickShulker's default-priority (1000) RETURN injector.
 */
@Mixin(value = Inventory.class, priority = 900)
public abstract class MixinQuickShulkerPlayerInventory {
    @Shadow
    @Final
    public Player player;

    @Shadow
    public abstract ItemStack getItem(int slot);

    @Inject(
            method = "hasRemainingSpaceForItem(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z",
            at = @At("RETURN"),
            cancellable = true
    )
    private void pwt$guardNullQuickieOnHasRemainingSpace(
            ItemStack existingStack,
            ItemStack stack,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (!Boolean.TRUE.equals(cir.getReturnValue())) {
            return;
        }
        AbstractContainerMenu handler = player.containerMenu;
        if (handler instanceof ItemInventoryContainer iic && iic.hasItem()) {
            int usedSlot = iic.getUsedSlotInPlayerInv();
            if (usedSlot >= 0
                    && existingStack == this.getItem(usedSlot)
                    && QuickOpenableRegistry.getQuickie(stack.getItem()) == null) {
                cir.setReturnValue(true);
            }
        }
    }
}
