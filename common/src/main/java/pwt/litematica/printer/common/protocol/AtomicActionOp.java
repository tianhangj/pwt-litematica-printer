package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Single synchronous mod operation embedded inside {@link AtomicActionSequenceC2S}.
 * Supports all synchronous mod action types (excluding vanilla packets and async sign updates).
 */
public sealed interface AtomicActionOp permits
        AtomicActionOp.Place,
        AtomicActionOp.MultiPlace,
        AtomicActionOp.Swap,
        AtomicActionOp.SwapAndPlace,
        AtomicActionOp.SwapAndMultiPlace,
        AtomicActionOp.Interact,
        AtomicActionOp.InstantBreak,
        AtomicActionOp.CreativePick,
        AtomicActionOp.Merge,
        AtomicActionOp.GivePlayerHead,
        AtomicActionOp.RequestInventorySync {

    byte TYPE_PLACE = 0;
    byte TYPE_MULTI_PLACE = 1;
    byte TYPE_SWAP = 2;
    byte TYPE_SWAP_AND_PLACE = 3;
    byte TYPE_SWAP_AND_MULTI_PLACE = 4;
    byte TYPE_INTERACT = 5;
    byte TYPE_INSTANT_BREAK = 6;
    byte TYPE_CREATIVE_PICK = 7;
    byte TYPE_MERGE = 8;
    byte TYPE_GIVE_PLAYER_HEAD = 9;
    byte TYPE_REQUEST_INVENTORY_SYNC = 10;

    byte wireType();

    int actionCost();

    void encode(WireWriter out);

    static AtomicActionOp decode(WireReader in) {
        byte type = in.readByte();
        return switch (type) {
            case TYPE_PLACE -> new Place(VerifiedPlaceC2S.decode(in));
            case TYPE_MULTI_PLACE -> new MultiPlace(VerifiedMultiPlaceC2S.decode(in));
            case TYPE_SWAP -> new Swap(SwapItemC2S.decode(in));
            case TYPE_SWAP_AND_PLACE -> new SwapAndPlace(SwapAndPlaceC2S.decode(in));
            case TYPE_SWAP_AND_MULTI_PLACE -> new SwapAndMultiPlace(SwapAndMultiPlaceC2S.decode(in));
            case TYPE_INTERACT -> new Interact(VerifiedInteractC2S.decode(in));
            case TYPE_INSTANT_BREAK -> new InstantBreak(VerifiedInstantBreakC2S.decode(in));
            case TYPE_CREATIVE_PICK -> new CreativePick(CreativePickItemC2S.decode(in));
            case TYPE_MERGE -> new Merge(MergeItemC2S.decode(in));
            case TYPE_GIVE_PLAYER_HEAD -> new GivePlayerHead(GivePlayerHeadC2S.decode(in));
            case TYPE_REQUEST_INVENTORY_SYNC -> new RequestInventorySync(RequestInventorySyncC2S.decode(in));
            default -> throw new IllegalArgumentException("Unsupported AtomicActionOp type: " + type);
        };
    }

    record Place(VerifiedPlaceC2S request) implements AtomicActionOp {
        public Place {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_PLACE;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_PLACE);
            request.encode(out);
        }
    }

    record MultiPlace(VerifiedMultiPlaceC2S request) implements AtomicActionOp {
        public MultiPlace {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_MULTI_PLACE;
        }

        @Override
        public int actionCost() {
            return request.entries().size();
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_MULTI_PLACE);
            request.encode(out);
        }
    }

    record Swap(SwapItemC2S request) implements AtomicActionOp {
        public Swap {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_SWAP;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_SWAP);
            request.encode(out);
        }
    }

    record SwapAndPlace(SwapAndPlaceC2S request) implements AtomicActionOp {
        public SwapAndPlace {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_SWAP_AND_PLACE;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_SWAP_AND_PLACE);
            request.encode(out);
        }
    }

    record SwapAndMultiPlace(SwapAndMultiPlaceC2S request) implements AtomicActionOp {
        public SwapAndMultiPlace {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_SWAP_AND_MULTI_PLACE;
        }

        @Override
        public int actionCost() {
            return request.entries().size();
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_SWAP_AND_MULTI_PLACE);
            request.encode(out);
        }
    }

    record Interact(VerifiedInteractC2S request) implements AtomicActionOp {
        public Interact {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_INTERACT;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_INTERACT);
            request.encode(out);
        }
    }

    record InstantBreak(VerifiedInstantBreakC2S request) implements AtomicActionOp {
        public InstantBreak {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_INSTANT_BREAK;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_INSTANT_BREAK);
            request.encode(out);
        }
    }

    record CreativePick(CreativePickItemC2S request) implements AtomicActionOp {
        public CreativePick {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_CREATIVE_PICK;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_CREATIVE_PICK);
            request.encode(out);
        }
    }

    record Merge(MergeItemC2S request) implements AtomicActionOp {
        public Merge {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_MERGE;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_MERGE);
            request.encode(out);
        }
    }

    record GivePlayerHead(GivePlayerHeadC2S request) implements AtomicActionOp {
        public GivePlayerHead {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_GIVE_PLAYER_HEAD;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_GIVE_PLAYER_HEAD);
            request.encode(out);
        }
    }

    record RequestInventorySync(RequestInventorySyncC2S request) implements AtomicActionOp {
        public RequestInventorySync {
            Objects.requireNonNull(request, "request");
        }

        @Override
        public byte wireType() {
            return TYPE_REQUEST_INVENTORY_SYNC;
        }

        @Override
        public int actionCost() {
            return 1;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(TYPE_REQUEST_INVENTORY_SYNC);
            request.encode(out);
        }
    }
}
