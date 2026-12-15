package pwt.litematica.printer.server.network;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.CreativePickItemS2C;
import pwt.litematica.printer.common.protocol.CreativePickItemStatus;
import pwt.litematica.printer.common.protocol.GivePlayerHeadS2C;
import pwt.litematica.printer.common.protocol.InteractStatus;
import pwt.litematica.printer.common.protocol.MergeItemS2C;
import pwt.litematica.printer.common.protocol.MergeStatus;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.PlayerHeadStatus;
import pwt.litematica.printer.common.protocol.ProtocolHelloS2C;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapItemS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedInteractS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateS2C;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.mcnet.PrinterPayloads;
import pwt.litematica.printer.server.command.PlayerHeadCommand;
import pwt.litematica.printer.server.executor.AtomicActionSequenceExecutor;
import pwt.litematica.printer.server.executor.CreativePickItemExecutor;
import pwt.litematica.printer.server.executor.GivePlayerHeadExecutor;
import pwt.litematica.printer.server.executor.SlotMergeExecutor;
import pwt.litematica.printer.server.executor.SlotSwapExecutor;
import pwt.litematica.printer.server.executor.VerifiedInstantBreakExecutor;
import pwt.litematica.printer.server.executor.VerifiedInteractExecutor;
import pwt.litematica.printer.server.executor.VerifiedPlaceExecutor;
import pwt.litematica.printer.server.executor.VerifiedSignUpdateExecutor;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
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
            context.server().execute(() -> {
                if (SECURITY_GUARD.checkPlayerAndBudget(player, 1, false) == ServerSecurityGuard.PreCheckResult.OK) {
                    player.inventoryMenu.broadcastFullState();
                }
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                PlaceStatus status = VerifiedPlaceExecutor.executeSingle(
                        server,
                        player,
                        SECURITY_GUARD,
                        req.hotbarSlot(),
                        req.itemId(),
                        req.blockId(),
                        req.targetState(),
                        req.pos(),
                        req.flags(),
                        false
                );
                WireHand hand = (req.flags() & PrinterConstants.PLACE_FLAG_USE_OFFHAND) != 0
                        ? WireHand.OFF_HAND
                        : WireHand.MAIN_HAND;
                WireItemStack hotbar = ServerWireConverter.readPlayerHandSnapshot(player, hand, req.hotbarSlot());
                ServerPlayNetworking.send(player, new PrinterPayloads.VerifiedPlaceS2CPayload(
                        new VerifiedPlaceS2C(req.requestId(), status, hotbar)
                ));
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedMultiPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                VerifiedPlaceExecutor.MultiPlaceResult result = VerifiedPlaceExecutor.executeBatch(
                        server,
                        player,
                        SECURITY_GUARD,
                        req.hotbarSlot(),
                        req.itemId(),
                        req.entries(),
                        false
                );
                WireItemStack hotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                ServerPlayNetworking.send(player, new PrinterPayloads.VerifiedMultiPlaceS2CPayload(
                        new VerifiedMultiPlaceS2C(req.requestId(), result.successMask(), result.failReasons(), hotbar)
                ));
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapItemC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                ServerSecurityGuard.PreCheckResult check = SECURITY_GUARD.checkPlayerAndBudget(player, 1, true);
                SwapStatus status = check == ServerSecurityGuard.PreCheckResult.OK
                        ? SlotSwapExecutor.executeSwap(player, req.slotA(), req.slotB())
                        : toSwapStatus(check);
                WireItemStack afterA = ServerWireConverter.readSlotSnapshot(player, req.slotA());
                WireItemStack afterB = ServerWireConverter.readSlotSnapshot(player, req.slotB());
                ServerPlayNetworking.send(player, new PrinterPayloads.SwapItemS2CPayload(
                        new SwapItemS2C(req.requestId(), status, afterA, afterB)
                ));
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapAndPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                boolean useOffhand = (req.flags() & PrinterConstants.PLACE_FLAG_USE_OFFHAND) != 0;
                ServerSecurityGuard.PreCheckResult check = SECURITY_GUARD.checkPlayerAndBudget(player, 1, true);
                SwapStatus swapStatus;
                PlaceStatus placeStatus;
                if (check != ServerSecurityGuard.PreCheckResult.OK) {
                    swapStatus = toSwapStatus(check);
                    placeStatus = VerifiedPlaceExecutor.toPlaceStatus(check);
                } else if (!useOffhand && !ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
                    swapStatus = SwapStatus.INVALID_SLOT;
                    placeStatus = PlaceStatus.ITEM_MISMATCH;
                } else {
                    SlotRef dest = SlotRef.playerSlot(useOffhand ? PrinterConstants.OFFHAND_SLOT : req.hotbarSlot());
                    swapStatus = SlotSwapExecutor.executeSwap(player, req.sourceSlot(), dest);
                    if (swapStatus == SwapStatus.SUCCESS) {
                        placeStatus = VerifiedPlaceExecutor.executeSingle(
                                server,
                                player,
                                SECURITY_GUARD,
                                req.hotbarSlot(),
                                req.itemId(),
                                req.targetState().blockId(),
                                req.targetState(),
                                req.pos(),
                                req.flags(),
                                true
                        );
                    } else {
                        placeStatus = PlaceStatus.ITEM_MISMATCH;
                    }
                }
                WireItemStack afterSource = ServerWireConverter.readSlotSnapshot(player, req.sourceSlot());
                WireHand hand = useOffhand ? WireHand.OFF_HAND : WireHand.MAIN_HAND;
                WireItemStack afterHotbar = ServerWireConverter.readPlayerHandSnapshot(player, hand, req.hotbarSlot());
                ServerPlayNetworking.send(player, new PrinterPayloads.SwapAndPlaceS2CPayload(
                        new SwapAndPlaceS2C(req.requestId(), swapStatus, placeStatus, afterSource, afterHotbar)
                ));
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.SwapAndMultiPlaceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                ServerSecurityGuard.PreCheckResult check = SECURITY_GUARD.checkPlayerAndBudget(
                        player, req.entries().size(), true
                );
                SwapStatus swapStatus;
                long successMask = 0L;
                if (check != ServerSecurityGuard.PreCheckResult.OK) {
                    swapStatus = toSwapStatus(check);
                } else if (!ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
                    swapStatus = SwapStatus.INVALID_SLOT;
                } else {
                    swapStatus = SlotSwapExecutor.executeSwap(player, req.sourceSlot(), SlotRef.playerSlot(req.hotbarSlot()));
                    if (swapStatus == SwapStatus.SUCCESS) {
                        VerifiedPlaceExecutor.MultiPlaceResult result = VerifiedPlaceExecutor.executeBatch(
                                server,
                                player,
                                SECURITY_GUARD,
                                req.hotbarSlot(),
                                req.itemId(),
                                req.entries(),
                                true
                        );
                        successMask = result.successMask();
                    }
                }
                WireItemStack afterSource = ServerWireConverter.readSlotSnapshot(player, req.sourceSlot());
                WireItemStack afterHotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                ServerPlayNetworking.send(player, new PrinterPayloads.SwapAndMultiPlaceS2CPayload(
                        new SwapAndMultiPlaceS2C(req.requestId(), swapStatus, successMask, afterSource, afterHotbar)
                ));
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedInteractC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                InteractStatus status = VerifiedInteractExecutor.execute(server, player, SECURITY_GUARD, req);
                ServerLevel level = player.level();
                BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
                WireBlockState actualAfter = level.isInWorldBounds(pos)
                        ? ServerWireConverter.toWireBlockState(level.getBlockState(pos))
                        : WireBlockState.of("minecraft:air");
                WireItemStack afterHand = ServerWireConverter.readPlayerHandSnapshot(player, req.hand(), req.hotbarSlot());
                ServerPlayNetworking.send(player, new PrinterPayloads.VerifiedInteractS2CPayload(
                        new VerifiedInteractS2C(req.requestId(), status, actualAfter, afterHand)
                ));
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedInstantBreakC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                BreakStatus status = VerifiedInstantBreakExecutor.execute(server, player, SECURITY_GUARD, req);
                ServerLevel level = player.level();
                BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
                BlockState current = level.isInWorldBounds(pos) ? level.getBlockState(pos) : null;
                WireBlockState actualAfter = current != null
                        ? ServerWireConverter.toWireBlockState(current)
                        : WireBlockState.of("minecraft:air");
                WireItemStack afterHotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                ServerPlayNetworking.send(player, new PrinterPayloads.VerifiedInstantBreakS2CPayload(
                        new VerifiedInstantBreakS2C(req.requestId(), status, actualAfter, afterHotbar)
                ));
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.VerifiedSignUpdateC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> VerifiedSignUpdateExecutor.executeAsync(server, player, SECURITY_GUARD, req, status -> {
                if (!player.isRemoved() && player.connection != null) {
                    ServerPlayNetworking.send(player, new PrinterPayloads.VerifiedSignUpdateS2CPayload(
                            new VerifiedSignUpdateS2C(req.requestId(), req.pos(), req.frontText(), status)
                    ));
                }
            }));
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.GivePlayerHeadC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                PlayerHeadStatus status = GivePlayerHeadExecutor.execute(
                        player, SECURITY_GUARD, req.mode(), req.value(), 1
                );
                if (!player.isRemoved() && player.connection != null) {
                    ServerPlayNetworking.send(player, new PrinterPayloads.GivePlayerHeadS2CPayload(
                            new GivePlayerHeadS2C(req.requestId(), status)
                    ));
                }
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.CreativePickItemC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                CreativePickItemStatus status = CreativePickItemExecutor.execute(player, SECURITY_GUARD, req);
                WireItemStack hotbar = ServerWireConverter.readPlayerHotbarSnapshot(player, req.hotbarSlot());
                if (!player.isRemoved() && player.connection != null) {
                    ServerPlayNetworking.send(player, new PrinterPayloads.CreativePickItemS2CPayload(
                            new CreativePickItemS2C(req.requestId(), status, hotbar)
                    ));
                }
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.MergeItemC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                ServerSecurityGuard.PreCheckResult check = SECURITY_GUARD.checkPlayerAndBudget(player, 1, true);
                MergeStatus status = check == ServerSecurityGuard.PreCheckResult.OK
                        ? SlotMergeExecutor.executeMerge(player, req.slotA(), req.slotB())
                        : toMergeStatus(check);
                WireItemStack afterA = ServerWireConverter.readSlotSnapshot(player, req.slotA());
                WireItemStack afterB = ServerWireConverter.readSlotSnapshot(player, req.slotB());
                if (!player.isRemoved() && player.connection != null) {
                    ServerPlayNetworking.send(player, new PrinterPayloads.MergeItemS2CPayload(
                            new MergeItemS2C(req.requestId(), status, afterA, afterB)
                    ));
                }
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(PrinterPayloads.AtomicActionSequenceC2SPayload.TYPE, (payload, context) -> {
            var req = payload.data();
            ServerPlayer player = context.player();
            MinecraftServer server = context.server();
            server.execute(() -> {
                AtomicActionSequenceS2C resp = AtomicActionSequenceExecutor.execute(server, player, SECURITY_GUARD, req);
                if (!player.isRemoved() && player.connection != null) {
                    ServerPlayNetworking.send(player, new PrinterPayloads.AtomicActionSequenceS2CPayload(resp));
                }
            });
        });
    }

    private static SwapStatus toSwapStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> SwapStatus.SUCCESS;
            case NO_PERMISSION -> SwapStatus.NO_PERMISSION;
            case PLAYER_INVALID -> SwapStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> SwapStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> SwapStatus.RATE_LIMITED;
            case OUT_OF_RANGE, OUT_OF_BOUNDS, PROTECTED -> SwapStatus.INVALID_SLOT;
        };
    }

    private static MergeStatus toMergeStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> MergeStatus.SUCCESS;
            case NO_PERMISSION -> MergeStatus.NO_PERMISSION;
            case PLAYER_INVALID -> MergeStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> MergeStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> MergeStatus.RATE_LIMITED;
            case OUT_OF_RANGE, OUT_OF_BOUNDS, PROTECTED -> MergeStatus.INVALID_SLOT;
        };
    }
}
