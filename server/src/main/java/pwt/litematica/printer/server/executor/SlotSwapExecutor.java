package pwt.litematica.printer.server.executor;

import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.server.compat.PrinterShulkerInventoryBridge;
import pwt.litematica.printer.server.compat.QuickShulkerServerCompat;
import pwt.litematica.printer.server.protocol.ServerWireConverter;

/**
 * Executes atomic inventory and shulker-box slot swaps on the 26.1.2 server.
 * Prevents nested shulkers, preserves {@code DataComponents.CONTAINER} (even when empty),
 * and synchronizes live open QuickShulker menus.
 */
public final class SlotSwapExecutor {
    private SlotSwapExecutor() {
    }

    public static SwapStatus executeSwap(ServerPlayer player, SlotRef slotA, SlotRef slotB) {
        return executeSwap(player, slotA, slotB, true);
    }

    public static SwapStatus executeSwap(
            ServerPlayer player,
            SlotRef slotA,
            SlotRef slotB,
            boolean broadcastPlayerInventory
    ) {
        if (!SlotRef.isValidOuterSlot(slotA.outerSlot()) || !SlotRef.isValidOuterSlot(slotB.outerSlot())) {
            return SwapStatus.INVALID_SLOT;
        }
        if (slotA.equals(slotB)) {
            return SwapStatus.SUCCESS;
        }
        if (isSelfNestedRef(slotA, slotB) || isSelfNestedRef(slotB, slotA)) {
            return SwapStatus.NESTED_SHULKER_FORBIDDEN;
        }

        Inventory inv = player.getInventory();
        int openQuickShulkerSlot = QuickShulkerServerCompat.getOpenQuickShulkerOuterSlot(player);
        if (openQuickShulkerSlot >= 0
                && ((slotA.kind() == SlotRef.Kind.PLAYER_INV && slotA.outerSlot() == openQuickShulkerSlot)
                || (slotB.kind() == SlotRef.Kind.PLAYER_INV && slotB.outerSlot() == openQuickShulkerSlot))) {
            QuickShulkerServerCompat.closeOpenQuickShulkerMenu(player);
            openQuickShulkerSlot = -1;
        }

        if (slotA.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
            SwapStatus checkA = validateShulkerOuter(inv.getItem(slotA.outerSlot()));
            if (checkA != SwapStatus.SUCCESS) {
                return checkA;
            }
        }
        if (slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
            SwapStatus checkB = validateShulkerOuter(inv.getItem(slotB.outerSlot()));
            if (checkB != SwapStatus.SUCCESS) {
                return checkB;
            }
        }

        PrinterShulkerInventoryBridge openBridge = openQuickShulkerSlot >= 0
                ? QuickShulkerServerCompat.getOpenShulkerBridge(player)
                : null;

        ItemStack stackA = readSlotStack(inv, slotA, openQuickShulkerSlot, openBridge);
        ItemStack stackB = readSlotStack(inv, slotB, openQuickShulkerSlot, openBridge);

        if (slotA.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && !canFitInsideShulker(stackB)) {
            return SwapStatus.NESTED_SHULKER_FORBIDDEN;
        }
        if (slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && !canFitInsideShulker(stackA)) {
            return SwapStatus.NESTED_SHULKER_FORBIDDEN;
        }

        if (slotA.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && slotA.outerSlot() == slotB.outerSlot()) {
            writeSameShulkerPair(inv, slotA.outerSlot(), slotA.innerSlot(), slotB.innerSlot(), stackB, stackA, openQuickShulkerSlot, openBridge);
        } else {
            writeSlotStack(inv, slotA, stackB, openQuickShulkerSlot, openBridge);
            writeSlotStack(inv, slotB, stackA, openQuickShulkerSlot, openBridge);
        }

        inv.setChanged();
        if (broadcastPlayerInventory) {
            player.inventoryMenu.broadcastChanges();
        }
        if (openQuickShulkerSlot >= 0) {
            QuickShulkerServerCompat.broadcastOpenShulkerChanges(player);
        }
        return SwapStatus.SUCCESS;
    }

    static boolean isSelfNestedRef(SlotRef playerSide, SlotRef shulkerSide) {
        return playerSide.kind() == SlotRef.Kind.PLAYER_INV
                && shulkerSide.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && playerSide.outerSlot() == shulkerSide.outerSlot();
    }

    static SwapStatus validateShulkerOuter(ItemStack outer) {
        if (!ServerWireConverter.isShulkerBoxItem(outer)) {
            return SwapStatus.NOT_SHULKER_BOX;
        }
        if (outer.getCount() != 1) {
            return SwapStatus.INVALID_SLOT;
        }
        return SwapStatus.SUCCESS;
    }

    static boolean canFitInsideShulker(ItemStack stack) {
        if (stack.isEmpty()) {
            return true;
        }
        return !ServerWireConverter.isShulkerBoxItem(stack) && stack.getItem().canFitInsideContainerItems();
    }

    static ItemStack readSlotStack(
            Inventory inv,
            SlotRef ref,
            int openQuickShulkerSlot,
            @Nullable PrinterShulkerInventoryBridge openBridge
    ) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            return inv.getItem(ref.outerSlot()).copy();
        }
        if (openBridge != null && ref.outerSlot() == openQuickShulkerSlot) {
            return openBridge.printer$getSlotDirect(ref.innerSlot()).copy();
        }
        ItemStack outer = inv.getItem(ref.outerSlot());
        NonNullList<ItemStack> items = copyContainerItems(outer);
        return items.get(ref.innerSlot()).copy();
    }

    static void writeSlotStack(
            Inventory inv,
            SlotRef ref,
            ItemStack newStack,
            int openQuickShulkerSlot,
            @Nullable PrinterShulkerInventoryBridge openBridge
    ) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            inv.setItem(ref.outerSlot(), newStack);
            return;
        }
        if (openBridge != null && ref.outerSlot() == openQuickShulkerSlot) {
            openBridge.printer$setSlotDirect(ref.innerSlot(), newStack);
            return;
        }
        ItemStack outer = inv.getItem(ref.outerSlot());
        NonNullList<ItemStack> items = copyContainerItems(outer);
        items.set(ref.innerSlot(), newStack);
        outer.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
    }

    static void writeSameShulkerPair(
            Inventory inv,
            int outerSlot,
            int innerA,
            int innerB,
            ItemStack newA,
            ItemStack newB,
            int openQuickShulkerSlot,
            @Nullable PrinterShulkerInventoryBridge openBridge
    ) {
        if (openBridge != null && outerSlot == openQuickShulkerSlot) {
            openBridge.printer$setSlotDirect(innerA, newA);
            openBridge.printer$setSlotDirect(innerB, newB);
            return;
        }
        ItemStack outer = inv.getItem(outerSlot);
        NonNullList<ItemStack> items = copyContainerItems(outer);
        items.set(innerA, newA);
        items.set(innerB, newB);
        outer.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
    }

    static NonNullList<ItemStack> copyContainerItems(ItemStack outer) {
        NonNullList<ItemStack> items = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
        ItemContainerContents contents = outer.get(DataComponents.CONTAINER);
        if (contents != null) {
            contents.copyInto(items);
        }
        return items;
    }
}
