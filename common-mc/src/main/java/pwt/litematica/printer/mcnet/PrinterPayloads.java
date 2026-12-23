package pwt.litematica.printer.mcnet;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceC2S;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.common.protocol.CreativePickItemC2S;
import pwt.litematica.printer.common.protocol.CreativePickItemS2C;
import pwt.litematica.printer.common.protocol.GivePlayerHeadC2S;
import pwt.litematica.printer.common.protocol.GivePlayerHeadS2C;
import pwt.litematica.printer.common.protocol.MergeItemC2S;
import pwt.litematica.printer.common.protocol.MergeItemS2C;
import pwt.litematica.printer.common.protocol.ProtocolHelloS2C;
import pwt.litematica.printer.common.protocol.RequestInventorySyncC2S;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapAndPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapItemC2S;
import pwt.litematica.printer.common.protocol.SwapItemS2C;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedInteractC2S;
import pwt.litematica.printer.common.protocol.VerifiedInteractS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateC2S;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateS2C;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Shared {@link CustomPacketPayload} types and binary {@link StreamCodec}s compiled identically
 * by {@code :server} and all {@code :client:*} nodes.
 * Registration is idempotent so singleplayer 26.1.2 (which bundles both modules) registers once.
 */
public final class PrinterPayloads {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private PrinterPayloads() {
    }

    private static Identifier channelId(String path) {
        return Identifier.fromNamespaceAndPath(PrinterConstants.CHANNEL_NAMESPACE, path);
    }

    private static <P extends CustomPacketPayload, D> StreamCodec<RegistryFriendlyByteBuf, P> codec(
            Function<P, D> extractor,
            Function<D, P> factory,
            BiConsumer<D, WireWriter> encoder,
            Function<WireReader, D> decoder
    ) {
        return StreamCodec.of(
                (buf, payload) -> encoder.accept(extractor.apply(payload), new McWireBuf(buf)),
                buf -> factory.apply(decoder.apply(new McWireBuf(buf)))
        );
    }

    public static void registerAll() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        PayloadTypeRegistry<RegistryFriendlyByteBuf> c2s = PayloadTypeRegistry.serverboundPlay();
        c2s.register(VerifiedPlaceC2SPayload.TYPE, VerifiedPlaceC2SPayload.CODEC);
        c2s.register(VerifiedMultiPlaceC2SPayload.TYPE, VerifiedMultiPlaceC2SPayload.CODEC);
        c2s.register(SwapItemC2SPayload.TYPE, SwapItemC2SPayload.CODEC);
        c2s.register(SwapAndPlaceC2SPayload.TYPE, SwapAndPlaceC2SPayload.CODEC);
        c2s.register(SwapAndMultiPlaceC2SPayload.TYPE, SwapAndMultiPlaceC2SPayload.CODEC);
        c2s.register(VerifiedInteractC2SPayload.TYPE, VerifiedInteractC2SPayload.CODEC);
        c2s.register(VerifiedInstantBreakC2SPayload.TYPE, VerifiedInstantBreakC2SPayload.CODEC);
        c2s.register(VerifiedMultiInstantBreakC2SPayload.TYPE, VerifiedMultiInstantBreakC2SPayload.CODEC);
        c2s.register(RequestInventorySyncC2SPayload.TYPE, RequestInventorySyncC2SPayload.CODEC);
        c2s.register(VerifiedSignUpdateC2SPayload.TYPE, VerifiedSignUpdateC2SPayload.CODEC);
        c2s.register(GivePlayerHeadC2SPayload.TYPE, GivePlayerHeadC2SPayload.CODEC);
        c2s.register(CreativePickItemC2SPayload.TYPE, CreativePickItemC2SPayload.CODEC);
        c2s.register(MergeItemC2SPayload.TYPE, MergeItemC2SPayload.CODEC);
        c2s.register(AtomicActionSequenceC2SPayload.TYPE, AtomicActionSequenceC2SPayload.CODEC);

        PayloadTypeRegistry<RegistryFriendlyByteBuf> s2c = PayloadTypeRegistry.clientboundPlay();
        s2c.register(ProtocolHelloS2CPayload.TYPE, ProtocolHelloS2CPayload.CODEC);
        s2c.register(VerifiedPlaceS2CPayload.TYPE, VerifiedPlaceS2CPayload.CODEC);
        s2c.register(VerifiedMultiPlaceS2CPayload.TYPE, VerifiedMultiPlaceS2CPayload.CODEC);
        s2c.register(SwapItemS2CPayload.TYPE, SwapItemS2CPayload.CODEC);
        s2c.register(SwapAndPlaceS2CPayload.TYPE, SwapAndPlaceS2CPayload.CODEC);
        s2c.register(SwapAndMultiPlaceS2CPayload.TYPE, SwapAndMultiPlaceS2CPayload.CODEC);
        s2c.register(VerifiedInteractS2CPayload.TYPE, VerifiedInteractS2CPayload.CODEC);
        s2c.register(VerifiedInstantBreakS2CPayload.TYPE, VerifiedInstantBreakS2CPayload.CODEC);
        s2c.register(VerifiedMultiInstantBreakS2CPayload.TYPE, VerifiedMultiInstantBreakS2CPayload.CODEC);
        s2c.register(VerifiedSignUpdateS2CPayload.TYPE, VerifiedSignUpdateS2CPayload.CODEC);
        s2c.register(GivePlayerHeadS2CPayload.TYPE, GivePlayerHeadS2CPayload.CODEC);
        s2c.register(CreativePickItemS2CPayload.TYPE, CreativePickItemS2CPayload.CODEC);
        s2c.register(MergeItemS2CPayload.TYPE, MergeItemS2CPayload.CODEC);
        s2c.register(AtomicActionSequenceS2CPayload.TYPE, AtomicActionSequenceS2CPayload.CODEC);
    }

    public record ProtocolHelloS2CPayload(ProtocolHelloS2C data) implements CustomPacketPayload {
        public static final Type<ProtocolHelloS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_PROTOCOL_HELLO_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, ProtocolHelloS2CPayload> CODEC = codec(
                ProtocolHelloS2CPayload::data, ProtocolHelloS2CPayload::new, ProtocolHelloS2C::encode, ProtocolHelloS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedPlaceC2SPayload(VerifiedPlaceC2S data) implements CustomPacketPayload {
        public static final Type<VerifiedPlaceC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_PLACE_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedPlaceC2SPayload> CODEC = codec(
                VerifiedPlaceC2SPayload::data, VerifiedPlaceC2SPayload::new, VerifiedPlaceC2S::encode, VerifiedPlaceC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedPlaceS2CPayload(VerifiedPlaceS2C data) implements CustomPacketPayload {
        public static final Type<VerifiedPlaceS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_PLACE_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedPlaceS2CPayload> CODEC = codec(
                VerifiedPlaceS2CPayload::data, VerifiedPlaceS2CPayload::new, VerifiedPlaceS2C::encode, VerifiedPlaceS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedMultiPlaceC2SPayload(VerifiedMultiPlaceC2S data) implements CustomPacketPayload {
        public static final Type<VerifiedMultiPlaceC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_MULTI_PLACE_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedMultiPlaceC2SPayload> CODEC = codec(
                VerifiedMultiPlaceC2SPayload::data, VerifiedMultiPlaceC2SPayload::new, VerifiedMultiPlaceC2S::encode, VerifiedMultiPlaceC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedMultiPlaceS2CPayload(VerifiedMultiPlaceS2C data) implements CustomPacketPayload {
        public static final Type<VerifiedMultiPlaceS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_MULTI_PLACE_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedMultiPlaceS2CPayload> CODEC = codec(
                VerifiedMultiPlaceS2CPayload::data, VerifiedMultiPlaceS2CPayload::new, VerifiedMultiPlaceS2C::encode, VerifiedMultiPlaceS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SwapItemC2SPayload(SwapItemC2S data) implements CustomPacketPayload {
        public static final Type<SwapItemC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_SWAP_ITEM_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, SwapItemC2SPayload> CODEC = codec(
                SwapItemC2SPayload::data, SwapItemC2SPayload::new, SwapItemC2S::encode, SwapItemC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SwapItemS2CPayload(SwapItemS2C data) implements CustomPacketPayload {
        public static final Type<SwapItemS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_SWAP_ITEM_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, SwapItemS2CPayload> CODEC = codec(
                SwapItemS2CPayload::data, SwapItemS2CPayload::new, SwapItemS2C::encode, SwapItemS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SwapAndPlaceC2SPayload(SwapAndPlaceC2S data) implements CustomPacketPayload {
        public static final Type<SwapAndPlaceC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_SWAP_AND_PLACE_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, SwapAndPlaceC2SPayload> CODEC = codec(
                SwapAndPlaceC2SPayload::data, SwapAndPlaceC2SPayload::new, SwapAndPlaceC2S::encode, SwapAndPlaceC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SwapAndPlaceS2CPayload(SwapAndPlaceS2C data) implements CustomPacketPayload {
        public static final Type<SwapAndPlaceS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_SWAP_AND_PLACE_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, SwapAndPlaceS2CPayload> CODEC = codec(
                SwapAndPlaceS2CPayload::data, SwapAndPlaceS2CPayload::new, SwapAndPlaceS2C::encode, SwapAndPlaceS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SwapAndMultiPlaceC2SPayload(SwapAndMultiPlaceC2S data) implements CustomPacketPayload {
        public static final Type<SwapAndMultiPlaceC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_SWAP_AND_MULTI_PLACE_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, SwapAndMultiPlaceC2SPayload> CODEC = codec(
                SwapAndMultiPlaceC2SPayload::data, SwapAndMultiPlaceC2SPayload::new, SwapAndMultiPlaceC2S::encode, SwapAndMultiPlaceC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SwapAndMultiPlaceS2CPayload(SwapAndMultiPlaceS2C data) implements CustomPacketPayload {
        public static final Type<SwapAndMultiPlaceS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_SWAP_AND_MULTI_PLACE_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, SwapAndMultiPlaceS2CPayload> CODEC = codec(
                SwapAndMultiPlaceS2CPayload::data, SwapAndMultiPlaceS2CPayload::new, SwapAndMultiPlaceS2C::encode, SwapAndMultiPlaceS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedInteractC2SPayload(VerifiedInteractC2S data) implements CustomPacketPayload {
        public static final Type<VerifiedInteractC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_INTERACT_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedInteractC2SPayload> CODEC = codec(
                VerifiedInteractC2SPayload::data, VerifiedInteractC2SPayload::new, VerifiedInteractC2S::encode, VerifiedInteractC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedInteractS2CPayload(VerifiedInteractS2C data) implements CustomPacketPayload {
        public static final Type<VerifiedInteractS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_INTERACT_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedInteractS2CPayload> CODEC = codec(
                VerifiedInteractS2CPayload::data, VerifiedInteractS2CPayload::new, VerifiedInteractS2C::encode, VerifiedInteractS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedInstantBreakC2SPayload(VerifiedInstantBreakC2S data) implements CustomPacketPayload {
        public static final Type<VerifiedInstantBreakC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_INSTANT_BREAK_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedInstantBreakC2SPayload> CODEC = codec(
                VerifiedInstantBreakC2SPayload::data, VerifiedInstantBreakC2SPayload::new, VerifiedInstantBreakC2S::encode, VerifiedInstantBreakC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedInstantBreakS2CPayload(VerifiedInstantBreakS2C data) implements CustomPacketPayload {
        public static final Type<VerifiedInstantBreakS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_INSTANT_BREAK_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedInstantBreakS2CPayload> CODEC = codec(
                VerifiedInstantBreakS2CPayload::data, VerifiedInstantBreakS2CPayload::new, VerifiedInstantBreakS2C::encode, VerifiedInstantBreakS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedMultiInstantBreakC2SPayload(VerifiedMultiInstantBreakC2S data) implements CustomPacketPayload {
        public static final Type<VerifiedMultiInstantBreakC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_MULTI_INSTANT_BREAK_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedMultiInstantBreakC2SPayload> CODEC = codec(
                VerifiedMultiInstantBreakC2SPayload::data, VerifiedMultiInstantBreakC2SPayload::new, VerifiedMultiInstantBreakC2S::encode, VerifiedMultiInstantBreakC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedMultiInstantBreakS2CPayload(VerifiedMultiInstantBreakS2C data) implements CustomPacketPayload {
        public static final Type<VerifiedMultiInstantBreakS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_MULTI_INSTANT_BREAK_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedMultiInstantBreakS2CPayload> CODEC = codec(
                VerifiedMultiInstantBreakS2CPayload::data, VerifiedMultiInstantBreakS2CPayload::new, VerifiedMultiInstantBreakS2C::encode, VerifiedMultiInstantBreakS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record RequestInventorySyncC2SPayload(RequestInventorySyncC2S data) implements CustomPacketPayload {
        public static final Type<RequestInventorySyncC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_REQUEST_INVENTORY_SYNC_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestInventorySyncC2SPayload> CODEC = codec(
                RequestInventorySyncC2SPayload::data, RequestInventorySyncC2SPayload::new, RequestInventorySyncC2S::encode, RequestInventorySyncC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedSignUpdateC2SPayload(VerifiedSignUpdateC2S data) implements CustomPacketPayload {
        public static final Type<VerifiedSignUpdateC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_SIGN_UPDATE_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedSignUpdateC2SPayload> CODEC = codec(
                VerifiedSignUpdateC2SPayload::data, VerifiedSignUpdateC2SPayload::new, VerifiedSignUpdateC2S::encode, VerifiedSignUpdateC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record VerifiedSignUpdateS2CPayload(VerifiedSignUpdateS2C data) implements CustomPacketPayload {
        public static final Type<VerifiedSignUpdateS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_VERIFIED_SIGN_UPDATE_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, VerifiedSignUpdateS2CPayload> CODEC = codec(
                VerifiedSignUpdateS2CPayload::data, VerifiedSignUpdateS2CPayload::new, VerifiedSignUpdateS2C::encode, VerifiedSignUpdateS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record GivePlayerHeadC2SPayload(GivePlayerHeadC2S data) implements CustomPacketPayload {
        public static final Type<GivePlayerHeadC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_GIVE_PLAYER_HEAD_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, GivePlayerHeadC2SPayload> CODEC = codec(
                GivePlayerHeadC2SPayload::data, GivePlayerHeadC2SPayload::new, GivePlayerHeadC2S::encode, GivePlayerHeadC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record GivePlayerHeadS2CPayload(GivePlayerHeadS2C data) implements CustomPacketPayload {
        public static final Type<GivePlayerHeadS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_GIVE_PLAYER_HEAD_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, GivePlayerHeadS2CPayload> CODEC = codec(
                GivePlayerHeadS2CPayload::data, GivePlayerHeadS2CPayload::new, GivePlayerHeadS2C::encode, GivePlayerHeadS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CreativePickItemC2SPayload(CreativePickItemC2S data) implements CustomPacketPayload {
        public static final Type<CreativePickItemC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_CREATIVE_PICK_ITEM_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, CreativePickItemC2SPayload> CODEC = codec(
                CreativePickItemC2SPayload::data, CreativePickItemC2SPayload::new, CreativePickItemC2S::encode, CreativePickItemC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CreativePickItemS2CPayload(CreativePickItemS2C data) implements CustomPacketPayload {
        public static final Type<CreativePickItemS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_CREATIVE_PICK_ITEM_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, CreativePickItemS2CPayload> CODEC = codec(
                CreativePickItemS2CPayload::data, CreativePickItemS2CPayload::new, CreativePickItemS2C::encode, CreativePickItemS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record MergeItemC2SPayload(MergeItemC2S data) implements CustomPacketPayload {
        public static final Type<MergeItemC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_MERGE_ITEM_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, MergeItemC2SPayload> CODEC = codec(
                MergeItemC2SPayload::data, MergeItemC2SPayload::new, MergeItemC2S::encode, MergeItemC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record MergeItemS2CPayload(MergeItemS2C data) implements CustomPacketPayload {
        public static final Type<MergeItemS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_MERGE_ITEM_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, MergeItemS2CPayload> CODEC = codec(
                MergeItemS2CPayload::data, MergeItemS2CPayload::new, MergeItemS2C::encode, MergeItemS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record AtomicActionSequenceC2SPayload(AtomicActionSequenceC2S data) implements CustomPacketPayload {
        public static final Type<AtomicActionSequenceC2SPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_ATOMIC_ACTION_SEQUENCE_C2S));
        public static final StreamCodec<RegistryFriendlyByteBuf, AtomicActionSequenceC2SPayload> CODEC = codec(
                AtomicActionSequenceC2SPayload::data,
                AtomicActionSequenceC2SPayload::new,
                AtomicActionSequenceC2S::encode,
                AtomicActionSequenceC2S::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record AtomicActionSequenceS2CPayload(AtomicActionSequenceS2C data) implements CustomPacketPayload {
        public static final Type<AtomicActionSequenceS2CPayload> TYPE = new Type<>(channelId(PrinterConstants.CHANNEL_ATOMIC_ACTION_SEQUENCE_S2C));
        public static final StreamCodec<RegistryFriendlyByteBuf, AtomicActionSequenceS2CPayload> CODEC = codec(
                AtomicActionSequenceS2CPayload::data,
                AtomicActionSequenceS2CPayload::new,
                AtomicActionSequenceS2C::encode,
                AtomicActionSequenceS2C::decode
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
