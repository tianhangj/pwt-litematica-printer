package pwt.litematica.printer.common.protocol;

import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.Objects;

/**
 * Per-step execution result returned inside {@link AtomicActionSequenceS2C}.
 */
public sealed interface AtomicActionResult permits
        AtomicActionResult.Place,
        AtomicActionResult.MultiPlace,
        AtomicActionResult.Swap,
        AtomicActionResult.SwapAndPlace,
        AtomicActionResult.SwapAndMultiPlace,
        AtomicActionResult.Interact,
        AtomicActionResult.InstantBreak,
        AtomicActionResult.CreativePick,
        AtomicActionResult.Merge,
        AtomicActionResult.GivePlayerHead,
        AtomicActionResult.InventorySync {

    byte wireType();

    boolean succeeded();

    void encode(WireWriter out);

    static AtomicActionResult decode(WireReader in) {
        byte type = in.readByte();
        return switch (type) {
            case AtomicActionOp.TYPE_PLACE -> new Place(VerifiedPlaceS2C.decode(in));
            case AtomicActionOp.TYPE_MULTI_PLACE -> new MultiPlace(VerifiedMultiPlaceS2C.decode(in));
            case AtomicActionOp.TYPE_SWAP -> new Swap(SwapItemS2C.decode(in));
            case AtomicActionOp.TYPE_SWAP_AND_PLACE -> new SwapAndPlace(SwapAndPlaceS2C.decode(in));
            case AtomicActionOp.TYPE_SWAP_AND_MULTI_PLACE -> new SwapAndMultiPlace(SwapAndMultiPlaceS2C.decode(in));
            case AtomicActionOp.TYPE_INTERACT -> new Interact(VerifiedInteractS2C.decode(in));
            case AtomicActionOp.TYPE_INSTANT_BREAK -> new InstantBreak(VerifiedInstantBreakS2C.decode(in));
            case AtomicActionOp.TYPE_CREATIVE_PICK -> new CreativePick(CreativePickItemS2C.decode(in));
            case AtomicActionOp.TYPE_MERGE -> new Merge(MergeItemS2C.decode(in));
            case AtomicActionOp.TYPE_GIVE_PLAYER_HEAD -> new GivePlayerHead(GivePlayerHeadS2C.decode(in));
            case AtomicActionOp.TYPE_REQUEST_INVENTORY_SYNC -> new InventorySync(in.readBoolean());
            default -> throw new IllegalArgumentException("Unsupported AtomicActionResult type: " + type);
        };
    }

    record Place(VerifiedPlaceS2C response) implements AtomicActionResult {
        public Place {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_PLACE;
        }

        @Override
        public boolean succeeded() {
            return response.status() == PlaceStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_PLACE);
            response.encode(out);
        }
    }

    record MultiPlace(VerifiedMultiPlaceS2C response) implements AtomicActionResult {
        public MultiPlace {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_MULTI_PLACE;
        }

        @Override
        public boolean succeeded() {
            return response.successMask() != 0L;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_MULTI_PLACE);
            response.encode(out);
        }
    }

    record Swap(SwapItemS2C response) implements AtomicActionResult {
        public Swap {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_SWAP;
        }

        @Override
        public boolean succeeded() {
            return response.status() == SwapStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_SWAP);
            response.encode(out);
        }
    }

    record SwapAndPlace(SwapAndPlaceS2C response) implements AtomicActionResult {
        public SwapAndPlace {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_SWAP_AND_PLACE;
        }

        @Override
        public boolean succeeded() {
            return response.swapStatus() == SwapStatus.SUCCESS
                    && response.placeStatus() == PlaceStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_SWAP_AND_PLACE);
            response.encode(out);
        }
    }

    record SwapAndMultiPlace(SwapAndMultiPlaceS2C response) implements AtomicActionResult {
        public SwapAndMultiPlace {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_SWAP_AND_MULTI_PLACE;
        }

        @Override
        public boolean succeeded() {
            return response.swapStatus() == SwapStatus.SUCCESS && response.successMask() != 0L;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_SWAP_AND_MULTI_PLACE);
            response.encode(out);
        }
    }

    record Interact(VerifiedInteractS2C response) implements AtomicActionResult {
        public Interact {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_INTERACT;
        }

        @Override
        public boolean succeeded() {
            return response.status() == InteractStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_INTERACT);
            response.encode(out);
        }
    }

    record InstantBreak(VerifiedInstantBreakS2C response) implements AtomicActionResult {
        public InstantBreak {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_INSTANT_BREAK;
        }

        @Override
        public boolean succeeded() {
            return response.status() == BreakStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_INSTANT_BREAK);
            response.encode(out);
        }
    }

    record CreativePick(CreativePickItemS2C response) implements AtomicActionResult {
        public CreativePick {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_CREATIVE_PICK;
        }

        @Override
        public boolean succeeded() {
            return response.status() == CreativePickItemStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_CREATIVE_PICK);
            response.encode(out);
        }
    }

    record Merge(MergeItemS2C response) implements AtomicActionResult {
        public Merge {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_MERGE;
        }

        @Override
        public boolean succeeded() {
            return response.status() == MergeStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_MERGE);
            response.encode(out);
        }
    }

    record GivePlayerHead(GivePlayerHeadS2C response) implements AtomicActionResult {
        public GivePlayerHead {
            Objects.requireNonNull(response, "response");
        }

        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_GIVE_PLAYER_HEAD;
        }

        @Override
        public boolean succeeded() {
            return response.status() == PlayerHeadStatus.SUCCESS;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_GIVE_PLAYER_HEAD);
            response.encode(out);
        }
    }

    record InventorySync(boolean ok) implements AtomicActionResult {
        @Override
        public byte wireType() {
            return AtomicActionOp.TYPE_REQUEST_INVENTORY_SYNC;
        }

        @Override
        public boolean succeeded() {
            return ok;
        }

        @Override
        public void encode(WireWriter out) {
            out.writeByte(AtomicActionOp.TYPE_REQUEST_INVENTORY_SYNC);
            out.writeBoolean(ok);
        }
    }
}
