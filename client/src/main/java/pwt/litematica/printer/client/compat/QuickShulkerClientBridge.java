package pwt.litematica.printer.client.compat;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.kyrptonaught.quickshulker.client.ClientUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.common.PrinterConstants;

import java.util.ArrayList;
import java.util.List;

/**
 * Cross-version (26.1.2 / 26.2 / 26.3) QuickShulker client coordination bridge.
 * All direct QuickShulker class calls live inside {@link QuickShulkerCalls}.
 */
public final class QuickShulkerClientBridge {
    private static final boolean QUICKSHULKER_LOADED = FabricLoader.getInstance().isModLoaded("quickshulker");
    private static final Identifier SUPPRESS_PHASE = Identifier.fromNamespaceAndPath(
            PrinterConstants.CHANNEL_NAMESPACE, "suppress_quickshulker_use"
    );
    private static boolean reentrantOpenBypass = false;

    private QuickShulkerClientBridge() {
    }

    public static void registerUseItemCoordinator() {
        if (!QUICKSHULKER_LOADED) {
            return;
        }
        UseItemCallback.EVENT.addPhaseOrdering(SUPPRESS_PHASE, Event.DEFAULT_PHASE);
        UseItemCallback.EVENT.register(SUPPRESS_PHASE, (player, level, hand) -> {
            if (level.isClientSide()
                    && ClientPrinterStateEngine.get().isSuppressingUseItemOpen()
                    && ClientWireConverter.isShulkerBoxItem(player.getItemInHand(hand))) {
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
    }

    public static boolean interceptCheckAndSend(ItemStack stack, int slot) {
        if (!QUICKSHULKER_LOADED || reentrantOpenBypass) {
            return false;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.isActive() && !engine.hasInFlightRequests()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (engine.hasInFlightRequests()) {
            ItemStack stackCopy = stack.copy();
            engine.requestExternalBarrier(mc, () -> {
                reentrantOpenBypass = true;
                try {
                    QuickShulkerCalls.checkAndSend(stackCopy, slot);
                } finally {
                    reentrantOpenBypass = false;
                }
            });
            return true;
        }
        engine.requestExternalBarrier(mc, null);
        return false;
    }

    public static void onClientBundleOperation(
            Player player,
            @Nullable ItemStack hostStack,
            @Nullable ItemStack otherStack
    ) {
        if (!QUICKSHULKER_LOADED || player == null || !player.level().isClientSide()) {
            return;
        }
        Inventory inv = player.getInventory();
        List<Integer> affected = new ArrayList<>(2);
        for (int outer : pwt.litematica.printer.client.state.InventorySnapshot.PLAYER_OUTER_SLOTS) {
            ItemStack slotStack = inv.getItem(outer);
            if ((hostStack != null && slotStack == hostStack)
                    || (otherStack != null && slotStack == otherStack)) {
                affected.add(outer);
            }
        }
        if (affected.isEmpty()) {
            // Fallback: trigger barrier sync when stack identity is a carried/menu copy.
            ClientPrinterStateEngine.get().requestExternalBarrier(Minecraft.getInstance(), null);
        } else {
            ClientPrinterStateEngine.get().onClientQuickShulkerBundle(player, affected);
        }
    }

    public static boolean interceptMouseDragStart() {
        if (!QUICKSHULKER_LOADED) {
            return false;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (engine.hasInFlightRequests()) {
            engine.requestExternalBarrier(Minecraft.getInstance(), null);
            return true;
        }
        return false;
    }

    private static final class QuickShulkerCalls {
        private static void checkAndSend(ItemStack stack, int slot) {
            ClientUtil.CheckAndSend(stack, slot);
        }
    }
}
