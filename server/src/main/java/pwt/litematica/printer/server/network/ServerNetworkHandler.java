package pwt.litematica.printer.server.network;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.common.protocol.ProtocolHelloS2C;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateS2C;
import pwt.litematica.printer.mcnet.PrinterPayloads;
import pwt.litematica.printer.server.command.PlayerHeadCommand;
import pwt.litematica.printer.server.executor.AtomicActionSequenceExecutor;
import pwt.litematica.printer.server.executor.ServerActionDispatcher;
import pwt.litematica.printer.server.executor.VerifiedSignUpdateExecutor;
import pwt.litematica.printer.server.security.ActionRateLimiter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Registers all custom payload codecs, lifecycle hooks, handshake announcements,
 * and Phase 2 stateless server execution handlers.
 */
public final class ServerNetworkHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(PrinterConstants.SERVER_MOD_ID + "/net");
    private static final String SUPPRESS_HELLO_PROP = "pwt.printer.server.suppressHello";
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);

    private static final ActionRateLimiter RATE_LIMITER = new ActionRateLimiter();
    private static final ServerSecurityGuard SECURITY_GUARD = new ServerSecurityGuard(RATE_LIMITER);

    private ServerNetworkHandler() {
    }

    public static void register() {
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        PrinterPayloads.registerAll();

        ServerTickEvents.END_SERVER_TICK.register(server -> RATE_LIMITER.resetTick());

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                PlayerHeadCommand.register(dispatcher, SECURITY_GUARD));

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (Boolean.getBoolean(SUPPRESS_HELLO_PROP)) {
                LOGGER.info("Suppressed ProtocolHelloS2C for {} (-D{}=true)", player.getScoreboardName(), SUPPRESS_HELLO_PROP);
                return;
            }
            int capabilities = FabricLoader.getInstance().isModLoaded("quickshulker")
                    ? PrinterConstants.CAPABILITY_QUICKSHULKER_SYNC
                    : 0;
            ProtocolHelloS2C hello = new ProtocolHelloS2C(
                    PrinterConstants.PROTOCOL_VERSION,
                    SharedConstants.getCurrentVersion().name(),
                    SharedConstants.getCurrentVersion().dataVersion().version(),
                    PrinterConstants.MAX_BATCH_SIZE,
                    SECURITY_GUARD.maxActionsPerTick(),
                    capabilities
            );
            sender.sendPacket(new PrinterPayloads.ProtocolHelloS2CPayload(hello));
            LOGGER.info(
                    "Sent ProtocolHelloS2C to {} (protocol={}, mc={}, dataVersion={}, capabilities={})",
                    player.getScoreboardName(),
                    hello.protocolVersion(),
                    hello.serverMcVersion(),
                    hello.serverDataVersion(),
                    hello.capabilities()
            );
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                RATE_LIMITER.clearPlayer(handler.getPlayer().getUUID()));

        registerC2SReceivers();
    }

    private static void registerC2SReceivers() {
        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.RequestInventorySyncC2SPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> ServerActionDispatcher.executeInventorySync(player, SECURITY_GUARD));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> sendIfConnected(player, new PrinterPayloads.VerifiedPlaceS2CPayload(
                    ServerActionDispatcher.executePlace(server, player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedMultiPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> sendIfConnected(player, new PrinterPayloads.VerifiedMultiPlaceS2CPayload(
                    ServerActionDispatcher.executeMultiPlace(server, player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapItemC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> sendIfConnected(player, new PrinterPayloads.SwapItemS2CPayload(
                    ServerActionDispatcher.executeSwap(player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapAndPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> sendIfConnected(player, new PrinterPayloads.SwapAndPlaceS2CPayload(
                    ServerActionDispatcher.executeSwapAndPlace(server, player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapAndMultiPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> sendIfConnected(player, new PrinterPayloads.SwapAndMultiPlaceS2CPayload(
                    ServerActionDispatcher.executeSwapAndMultiPlace(server, player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedInteractC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> sendIfConnected(player, new PrinterPayloads.VerifiedInteractS2CPayload(
                    ServerActionDispatcher.executeInteract(server, player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedInstantBreakC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> sendIfConnected(player, new PrinterPayloads.VerifiedInstantBreakS2CPayload(
                    ServerActionDispatcher.executeInstantBreak(server, player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedMultiInstantBreakC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> sendIfConnected(player, new PrinterPayloads.VerifiedMultiInstantBreakS2CPayload(
                    ServerActionDispatcher.executeMultiInstantBreak(server, player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedSignUpdateC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> VerifiedSignUpdateExecutor.executeAsync(server, player, SECURITY_GUARD, req, status ->
                    sendIfConnected(player, new PrinterPayloads.VerifiedSignUpdateS2CPayload(
                            new VerifiedSignUpdateS2C(req.requestId(), req.pos(), req.frontText(), status)
                    ))
            ));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.GivePlayerHeadC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> sendIfConnected(player, new PrinterPayloads.GivePlayerHeadS2CPayload(
                    ServerActionDispatcher.executeGivePlayerHead(player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.CreativePickItemC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> sendIfConnected(player, new PrinterPayloads.CreativePickItemS2CPayload(
                    ServerActionDispatcher.executeCreativePick(player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.MergeItemC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> sendIfConnected(player, new PrinterPayloads.MergeItemS2CPayload(
                    ServerActionDispatcher.executeMerge(player, SECURITY_GUARD, req)
            )));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.AtomicActionSequenceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                AtomicActionSequenceS2C resp = AtomicActionSequenceExecutor.execute(server, player, SECURITY_GUARD, req);
                sendIfConnected(player, new PrinterPayloads.AtomicActionSequenceS2CPayload(resp));
            });
        });
    }

    private static void sendIfConnected(ServerPlayer player, CustomPacketPayload payload) {
        if (!player.isRemoved() && player.connection != null) {
            ServerPlayNetworking.send(player, payload);
        }
    }
}
