package pwt.litematica.printer.server.mixin.quickshulker;

import net.kyrptonaught.shulkerutils.ItemStackInventory;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pwt.litematica.printer.server.compat.PrinterShulkerInventoryBridge;

/**
 * Synchronizes QuickShulker's live {@link ItemStackInventory} with server-side printer swaps
 * and guards against missing {@code DataComponents.CONTAINER} components.
 */
@Mixin(value = ItemStackInventory.class, remap = false)
public abstract class MixinItemStackInventory implements PrinterShulkerInventoryBridge {
    @Mutable
    @Shadow
    @Final
    protected ItemStack itemStack;

    @Shadow
    @Final
    protected int SIZE;

    @Inject(method = "getStacks", at = @At("HEAD"), cancellable = true, remap = false)
    private static void pwt$guardNullContainer(ItemStack usedStack, int size, CallbackInfoReturnable<NonNullList<ItemStack>> cir) {
        ItemContainerContents contents = usedStack.get(DataComponents.CONTAINER);
        if (contents == null) {
            cir.setReturnValue(NonNullList.withSize(size, ItemStack.EMPTY));
        }
    }

    @Override
    public ItemStack printer$getBackedStack() {
        return this.itemStack;
    }

    @Override
    public void printer$setBackedStack(ItemStack stack) {
        this.itemStack = stack;
    }

    @Override
    public void printer$reloadFromStack() {
        SimpleContainer container = (SimpleContainer) (Object) this;
        NonNullList<ItemStack> fresh = NonNullList.withSize(this.SIZE, ItemStack.EMPTY);
        ItemContainerContents contents = this.itemStack.get(DataComponents.CONTAINER);
        if (contents != null) {
            contents.copyInto(fresh);
        }
        NonNullList<ItemStack> backing = container.getItems();
        int limit = Math.min(backing.size(), fresh.size());
        for (int i = 0; i < limit; i++) {
            backing.set(i, fresh.get(i));
        }
        container.setChanged();
    }

    @Override
    public ItemStack printer$getSlotDirect(int slot) {
        return ((SimpleContainer) (Object) this).getItem(slot);
    }

    @Override
    public void printer$setSlotDirect(int slot, ItemStack stack) {
        ((SimpleContainer) (Object) this).setItem(slot, stack);
    }
}
