package pwt.litematica.printer.server.executor;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.protocol.MergeStatus;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.server.compat.PrinterShulkerInventoryBridge;
import pwt.litematica.printer.server.compat.QuickShulkerServerCompat;

/**
 * Executes atomic inventory and shulker-box slot merges ({@code slotA -> slotB}) on the 26.1.2 server.
 * Matches vanilla {@link ItemStack#isSameItemSameComponents} semantics, supports moving into an empty target slot,
 * prevents nested shulkers, and synchronizes live open QuickShulker menus.
 */
public final class SlotMergeExecutor {
    public record MergeComputeResult(
            MergeStatus status,
            ItemStack afterA,
            ItemStack afterB
    ) {
    }

    private SlotMergeExecutor() {
    }

    public static MergeComputeResult computeMerge(ItemStack stackA, ItemStack stackB, boolean destIsShulker) {
        ItemStack a = stackA == null ? ItemStack.EMPTY : stackA.copy();
        ItemStack b = stackB == null ? ItemStack.EMPTY : stackB.copy();
        if (a.isEmpty()) {
            return new MergeComputeResult(MergeStatus.NO_OP, ItemStack.EMPTY, b);
        }
        if (destIsShulker && !SlotSwapExecutor.canFitInsideShulker(a)) {
            return new MergeComputeResult(MergeStatus.NESTED_SHULKER_FORBIDDEN, a, b);
        }
        if (b.isEmpty()) {
            int maxStack = Math.max(1, a.getMaxStackSize());
            int transfer = Math.min(a.getCount(), maxStack);
            ItemStack moved = a.split(transfer);
            return new MergeComputeResult(MergeStatus.SUCCESS, a.isEmpty() ? ItemStack.EMPTY : a, moved);
        }
        if (!ItemStack.isSameItemSameComponents(a, b)) {
            return new MergeComputeResult(MergeStatus.INCOMPATIBLE_ITEMS, a, b);
        }
        if (!b.isStackable()) {
            return new MergeComputeResult(MergeStatus.TARGET_FULL, a, b);
        }
        int space = b.getMaxStackSize() - b.getCount();
        if (space <= 0) {
            return new MergeComputeResult(MergeStatus.TARGET_FULL, a, b);
        }
        int transfer = Math.min(a.getCount(), space);
        a.shrink(transfer);
        b.grow(transfer);
        return new MergeComputeResult(MergeStatus.SUCCESS, a.isEmpty() ? ItemStack.EMPTY : a, b);
    }

    public static MergeStatus executeMerge(ServerPlayer player, SlotRef slotA, SlotRef slotB) {
        if (!SlotRef.isValidOuterSlot(slotA.outerSlot()) || !SlotRef.isValidOuterSlot(slotB.outerSlot())) {
            return MergeStatus.INVALID_SLOT;
        }
        if (slotA.equals(slotB)) {
            return MergeStatus.NO_OP;
        }
        if (SlotSwapExecutor.isSelfNestedRef(slotA, slotB) || SlotSwapExecutor.isSelfNestedRef(slotB, slotA)) {
            return MergeStatus.NESTED_SHULKER_FORBIDDEN;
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
            SwapStatus checkA = SlotSwapExecutor.validateShulkerOuter(inv.getItem(slotA.outerSlot()));
            if (checkA != SwapStatus.SUCCESS) {
                return checkA == SwapStatus.NOT_SHULKER_BOX ? MergeStatus.NOT_SHULKER_BOX : MergeStatus.INVALID_SLOT;
            }
        }
        if (slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
            SwapStatus checkB = SlotSwapExecutor.validateShulkerOuter(inv.getItem(slotB.outerSlot()));
            if (checkB != SwapStatus.SUCCESS) {
                return checkB == SwapStatus.NOT_SHULKER_BOX ? MergeStatus.NOT_SHULKER_BOX : MergeStatus.INVALID_SLOT;
            }
        }

        PrinterShulkerInventoryBridge openBridge = openQuickShulkerSlot >= 0
                ? QuickShulkerServerCompat.getOpenShulkerBridge(player)
                : null;

        ItemStack stackA = SlotSwapExecutor.readSlotStack(inv, slotA, openQuickShulkerSlot, openBridge);
        ItemStack stackB = SlotSwapExecutor.readSlotStack(inv, slotB, openQuickShulkerSlot, openBridge);
        MergeComputeResult result = computeMerge(stackA, stackB, slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER);
        if (result.status() != MergeStatus.SUCCESS) {
            return result.status();
        }

        if (slotA.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && slotB.kind() == SlotRef.Kind.SHULKER_IN_PLAYER
                && slotA.outerSlot() == slotB.outerSlot()) {
            SlotSwapExecutor.writeSameShulkerPair(
                    inv,
                    slotA.outerSlot(),
                    slotA.innerSlot(),
                    slotB.innerSlot(),
                    result.afterA(),
                    result.afterB(),
                    openQuickShulkerSlot,
                    openBridge
            );
        } else {
            SlotSwapExecutor.writeSlotStack(inv, slotA, result.afterA(), openQuickShulkerSlot, openBridge);
            SlotSwapExecutor.writeSlotStack(inv, slotB, result.afterB(), openQuickShulkerSlot, openBridge);
        }

        inv.setChanged();
        player.inventoryMenu.broadcastChanges();
        if (openQuickShulkerSlot >= 0) {
            QuickShulkerServerCompat.broadcastOpenShulkerChanges(player);
        }
        return MergeStatus.SUCCESS;
    }
}
