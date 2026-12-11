package pwt.litematica.printer.server.compat;

import net.fabricmc.loader.api.FabricLoader;
import net.kyrptonaught.quickshulker.api.ItemInventoryContainer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import org.jetbrains.annotations.Nullable;

/**
 * Safe runtime facade for QuickShulker server integration.
 * All QuickShulker class references are isolated in {@link Impl} so the server module
 * still runs cleanly when QuickShulker is absent.
 */
public final class QuickShulkerServerCompat {
    private static final boolean QUICKSHULKER_LOADED = FabricLoader.getInstance().isModLoaded("quickshulker");

    private QuickShulkerServerCompat() {
    }

    public static boolean isLoaded() {
        return QUICKSHULKER_LOADED;
    }

    public static boolean isOpenQuickShulkerMenu(ServerPlayer player) {
        return QUICKSHULKER_LOADED && Impl.isOpenQuickShulkerMenu(player);
    }

    public static int getOpenQuickShulkerOuterSlot(ServerPlayer player) {
        return QUICKSHULKER_LOADED ? Impl.getOpenQuickShulkerOuterSlot(player) : -1;
    }

    public static @Nullable PrinterShulkerInventoryBridge getOpenShulkerBridge(ServerPlayer player) {
        return QUICKSHULKER_LOADED ? Impl.getOpenShulkerBridge(player) : null;
    }

    public static void closeOpenQuickShulkerMenu(ServerPlayer player) {
        if (QUICKSHULKER_LOADED && Impl.isOpenQuickShulkerMenu(player)) {
            player.closeContainer();
        }
    }

    public static void broadcastOpenShulkerChanges(ServerPlayer player) {
        if (QUICKSHULKER_LOADED && Impl.isOpenQuickShulkerMenu(player)) {
            player.containerMenu.broadcastChanges();
        }
    }

    private static final class Impl {
        private static boolean isOpenQuickShulkerMenu(ServerPlayer player) {
            return player.containerMenu instanceof ShulkerBoxMenu menu
                    && menu instanceof ItemInventoryContainer iic
                    && iic.hasItem()
                    && !menu.slots.isEmpty()
                    && menu.slots.getFirst().container instanceof PrinterShulkerInventoryBridge;
        }

        private static int getOpenQuickShulkerOuterSlot(ServerPlayer player) {
            if (!isOpenQuickShulkerMenu(player)) {
                return -1;
            }
            return ((ItemInventoryContainer) player.containerMenu).getUsedSlotInPlayerInv();
        }

        private static @Nullable PrinterShulkerInventoryBridge getOpenShulkerBridge(ServerPlayer player) {
            if (!isOpenQuickShulkerMenu(player)) {
                return null;
            }
            return (PrinterShulkerInventoryBridge) player.containerMenu.slots.getFirst().container;
        }
    }
}
