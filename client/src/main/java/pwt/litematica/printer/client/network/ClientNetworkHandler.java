package pwt.litematica.printer.client.network;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import pwt.litematica.printer.client.compat.EasyPlaceServerProtocolHandler;
import pwt.litematica.printer.client.compat.PlayerHeadPickHandler;
import pwt.litematica.printer.client.mode.PrinterModeController;
import pwt.litematica.printer.client.mode.print.SignTextSyncPlanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.mcnet.PrinterPayloads;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Registers client play payload receivers, connection lifecycle resets, tick drivers, and handshake handling.
 */
public final class ClientNetworkHandler {
    private static final String SMOKE_CHECK_GUARD_PROP = "pwt.printer.client.smokeCheckGuard";
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);

    private static int smokeTicksRemaining = -1;

    private ClientNetworkHandler() {
    }

    public static void register() {
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        PrinterPayloads.registerAll();

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            PrinterModeController.get().onDisconnect();
            ClientPrinterStateEngine.get().reset();
            OptimisticBlockPlacementTracker.get().clearWithoutRollback();
            MissingBlockTracker.get().clear();
            SignTextSyncPlanner.get().clear();
            EasyPlaceServerProtocolHandler.get().clear();
            PlayerHeadPickHandler.get().clear();
            PrinterServerGuard.get().onJoinServer();
            if (Boolean.getBoolean(SMOKE_CHECK_GUARD_PROP)) {
                smokeTicksRemaining = 40;
            }
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            smokeTicksRemaining = -1;
            PrinterModeController.get().onDisconnect();
            ClientPrinterStateEngine.get().reset();
            OptimisticBlockPlacementTracker.get().clearWithoutRollback();
            MissingBlockTracker.get().clear();
            SignTextSyncPlanner.get().clear();
            EasyPlaceServerProtocolHandler.get().clear();
            PlayerHeadPickHandler.get().clear();
            PrinterServerGuard.get().onDisconnect();
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (smokeTicksRemaining > 0) {
                smokeTicksRemaining--;
                if (smokeTicksRemaining == 0 && mc.player != null) {
                    PrinterServerGuard.get().ensureReadyOrNotify(mc);
                }
            }
            ClientPrinterStateEngine.get().onClientTick(mc);
            OptimisticBlockPlacementTracker.get().onClientTick(mc);
            EasyPlaceServerProtocolHandler.get().onClientTick(mc);
            MissingBlockTracker.get().onClientTick(mc);
            PrinterModeController.get().onClientTick(mc);
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.ProtocolHelloS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> PrinterServerGuard.get().onServerHello(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedPlaceS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onVerifiedPlace(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedMultiPlaceS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onVerifiedMultiPlace(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapItemS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onSwapItem(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapAndPlaceS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onSwapAndPlace(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapAndMultiPlaceS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onSwapAndMultiPlace(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedInteractS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onVerifiedInteract(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedInstantBreakS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onVerifiedInstantBreak(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedMultiInstantBreakS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onVerifiedMultiInstantBreak(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedSignUpdateS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onVerifiedSignUpdate(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.GivePlayerHeadS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onGivePlayerHead(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.CreativePickItemS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onCreativePickItem(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.MergeItemS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onMergeItem(mc, payload.data()));
        });

        ClientPlayNetworking.registerGlobalReceiver(PrinterPayloads.AtomicActionSequenceS2CPayload.TYPE, (payload, context) -> {
            Minecraft mc = context.client();
            mc.execute(() -> ClientResponseDispatcher.onAtomicActionSequence(mc, payload.data()));
        });
    }
}
