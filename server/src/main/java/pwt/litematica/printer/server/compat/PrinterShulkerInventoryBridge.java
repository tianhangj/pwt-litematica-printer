package pwt.litematica.printer.server.compat;

import net.minecraft.world.item.ItemStack;

/**
 * Bridge implemented by QuickShulker's {@code ItemStackInventory} via mixin so the
 * server execution engine can synchronize live open shulker menus without importing QuickShulker types directly.
 */
public interface PrinterShulkerInventoryBridge {
    ItemStack printer$getBackedStack();

    void printer$setBackedStack(ItemStack stack);

    void printer$reloadFromStack();

    ItemStack printer$getSlotDirect(int slot);

    void printer$setSlotDirect(int slot, ItemStack stack);
}
