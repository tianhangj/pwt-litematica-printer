package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.compat.Vanilla2612Catalog;
import pwt.litematica.printer.common.logic.PlayerHeadValidation;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.CreativePickItemC2S;
import pwt.litematica.printer.common.protocol.CreativePickItemS2C;
import pwt.litematica.printer.common.protocol.CreativePickItemStatus;
import pwt.litematica.printer.common.protocol.GivePlayerHeadC2S;
import pwt.litematica.printer.common.protocol.GivePlayerHeadS2C;
import pwt.litematica.printer.common.protocol.InteractStatus;
import pwt.litematica.printer.common.protocol.MergeItemC2S;
import pwt.litematica.printer.common.protocol.MergeItemS2C;
import pwt.litematica.printer.common.protocol.MergeStatus;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.PlayerHeadMode;
import pwt.litematica.printer.common.protocol.PlayerHeadStatus;
import pwt.litematica.printer.common.protocol.ProtocolHelloS2C;
import pwt.litematica.printer.common.protocol.RequestInventorySyncC2S;
import pwt.litematica.printer.common.protocol.SignUpdateStatus;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapAndPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapItemC2S;
import pwt.litematica.printer.common.protocol.SwapItemS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedInteractC2S;
import pwt.litematica.printer.common.protocol.VerifiedInteractS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateC2S;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateS2C;
import pwt.litematica.printer.common.wire.ByteArrayWireBuf;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.common.wire.WireReader;
import pwt.litematica.printer.common.wire.WireWriter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WireProtocolCodecTest {
    private static <T> T roundTrip(T value, BiConsumer<T, WireWriter> encoder, Function<WireReader, T> decoder) {
        ByteArrayWireBuf writer = new ByteArrayWireBuf();
        encoder.accept(value, writer);
        ByteArrayWireBuf reader = new ByteArrayWireBuf(writer.toByteArray());
        T decoded = decoder.apply(reader);
        assertEquals(0, reader.readableBytes(), "Trailing unread bytes after decode");
        return decoded;
    }

    @Test
    void roundTripsWirePrimitivesAndItemVariants() {
        WireBlockPos pos = new WireBlockPos(-12345, 319, 987654);
        assertEquals(pos, roundTrip(pos, WireBlockPos::encode, WireBlockPos::decode));

        SlotRef playerSlot = SlotRef.playerSlot(40);
        SlotRef shulkerSlot = SlotRef.shulkerSlot(15, 26);
        assertEquals(playerSlot, roundTrip(playerSlot, SlotRef::encode, SlotRef::decode));
        assertEquals(shulkerSlot, roundTrip(shulkerSlot, SlotRef::encode, SlotRef::decode));

        WireBlockState state = new WireBlockState("minecraft:oak_stairs", Map.of("facing", "east", "half", "top"));
        assertEquals(state, roundTrip(state, WireBlockState::encode, WireBlockState::decode));

        assertEquals(WireItemStack.EMPTY, roundTrip(WireItemStack.EMPTY, WireItemStack::encode, WireItemStack::decode));

        WireItemStack damagedPick = new WireItemStack(false, "minecraft:diamond_pickaxe", 1, 42, null, false, null);
        assertEquals(damagedPick, roundTrip(damagedPick, WireItemStack::encode, WireItemStack::decode));

        WireItemStack waterBottle = new WireItemStack(false, "minecraft:potion", 1, 0, "minecraft:water", false, null);
        assertEquals(waterBottle, roundTrip(waterBottle, WireItemStack::encode, WireItemStack::decode));

        List<WireItemStack> boxSlots = new ArrayList<>(Collections.nCopies(27, WireItemStack.EMPTY));
        boxSlots.set(0, WireItemStack.of("minecraft:stone", 64));
        boxSlots.set(26, waterBottle);
        WireItemStack shulker = new WireItemStack(false, "minecraft:shulker_box", 1, 0, null, true, boxSlots);
        WireItemStack decodedShulker = roundTrip(shulker, WireItemStack::encode, WireItemStack::decode);
        assertEquals(shulker, decodedShulker);
        assertFalse(decodedShulker.isContainerEmpty());

        WireItemStack emptyShulker = new WireItemStack(
                false,
                "minecraft:white_shulker_box",
                1,
                0,
                null,
                false,
                Collections.nCopies(27, WireItemStack.EMPTY)
        );
        assertTrue(emptyShulker.isContainerEmpty());
        assertTrue(roundTrip(emptyShulker, WireItemStack::encode, WireItemStack::decode).isContainerEmpty());
    }

    @Test
    void roundTripsAll16Packets() {
        WireBlockPos pos = new WireBlockPos(10, 64, -20);
        WireBlockState oakStairs = new WireBlockState("minecraft:oak_stairs", Map.of("facing", "north"));
        WireBlockState air = WireBlockState.of("minecraft:air");
        WireItemStack stone = WireItemStack.of("minecraft:stone", 63);
        List<PlaceEntry> entries = List.of(
                new PlaceEntry(pos, oakStairs),
                new PlaceEntry(new WireBlockPos(11, 64, -20), WireBlockState.of("minecraft:stone"))
        );

        ProtocolHelloS2C hello = new ProtocolHelloS2C(PrinterConstants.PROTOCOL_VERSION, "26.1.2", 4790, 64, 128, PrinterConstants.CAPABILITY_QUICKSHULKER_SYNC);
        assertEquals(hello, roundTrip(hello, ProtocolHelloS2C::encode, ProtocolHelloS2C::decode));

        VerifiedPlaceC2S vpC2S = new VerifiedPlaceC2S(101, (byte) 3, pos, "minecraft:oak_stairs", "minecraft:oak_stairs", oakStairs, (byte) 1);
        assertEquals(vpC2S, roundTrip(vpC2S, VerifiedPlaceC2S::encode, VerifiedPlaceC2S::decode));

        VerifiedPlaceS2C vpS2C = new VerifiedPlaceS2C(101, PlaceStatus.SUCCESS, stone);
        assertEquals(vpS2C, roundTrip(vpS2C, VerifiedPlaceS2C::encode, VerifiedPlaceS2C::decode));

        VerifiedMultiPlaceC2S vmpC2S = new VerifiedMultiPlaceC2S(102, (byte) 0, "minecraft:stone", entries);
        assertEquals(vmpC2S, roundTrip(vmpC2S, VerifiedMultiPlaceC2S::encode, VerifiedMultiPlaceC2S::decode));

        VerifiedMultiPlaceS2C vmpS2C = new VerifiedMultiPlaceS2C(102, 0b11L, new byte[]{0, 0}, stone);
        VerifiedMultiPlaceS2C decodedVmpS2C = roundTrip(vmpS2C, VerifiedMultiPlaceS2C::encode, VerifiedMultiPlaceS2C::decode);
        assertEquals(vmpS2C.requestId(), decodedVmpS2C.requestId());
        assertEquals(vmpS2C.successMask(), decodedVmpS2C.successMask());
        assertArrayEquals(vmpS2C.perEntryFailReasons(), decodedVmpS2C.perEntryFailReasons());
        assertEquals(vmpS2C.afterHotbarStack(), decodedVmpS2C.afterHotbarStack());

        SwapItemC2S swapC2S = new SwapItemC2S(103, SlotRef.playerSlot(0), SlotRef.shulkerSlot(10, 5));
        assertEquals(swapC2S, roundTrip(swapC2S, SwapItemC2S::encode, SwapItemC2S::decode));

        SwapItemS2C swapS2C = new SwapItemS2C(103, SwapStatus.SUCCESS, stone, WireItemStack.EMPTY);
        assertEquals(swapS2C, roundTrip(swapS2C, SwapItemS2C::encode, SwapItemS2C::decode));

        SwapAndPlaceC2S sapC2S = new SwapAndPlaceC2S(104, SlotRef.shulkerSlot(9, 1), (byte) 2, pos, "minecraft:oak_stairs", oakStairs, (byte) 0);
        assertEquals(sapC2S, roundTrip(sapC2S, SwapAndPlaceC2S::encode, SwapAndPlaceC2S::decode));

        SwapAndPlaceS2C sapS2C = new SwapAndPlaceS2C(104, SwapStatus.SUCCESS, PlaceStatus.UNKNOWN_BLOCK, WireItemStack.EMPTY, stone);
        assertEquals(sapS2C, roundTrip(sapS2C, SwapAndPlaceS2C::encode, SwapAndPlaceS2C::decode));

        SwapAndMultiPlaceC2S sampC2S = new SwapAndMultiPlaceC2S(105, SlotRef.playerSlot(18), (byte) 4, "minecraft:stone", entries);
        assertEquals(sampC2S, roundTrip(sampC2S, SwapAndMultiPlaceC2S::encode, SwapAndMultiPlaceC2S::decode));

        SwapAndMultiPlaceS2C sampS2C = new SwapAndMultiPlaceS2C(105, SwapStatus.SUCCESS, 0b01L, WireItemStack.EMPTY, stone);
        assertEquals(sampS2C, roundTrip(sampS2C, SwapAndMultiPlaceS2C::encode, SwapAndMultiPlaceS2C::decode));

        VerifiedInteractC2S viC2S = new VerifiedInteractC2S(106, WireHand.MAIN_HAND, (byte) 1, pos, WireDirection.UP, "minecraft:flint_and_steel", air, (byte) 0);
        assertEquals(viC2S, roundTrip(viC2S, VerifiedInteractC2S::encode, VerifiedInteractC2S::decode));

        VerifiedInteractS2C viS2C = new VerifiedInteractS2C(106, InteractStatus.UNSAFE_EXPLOSION_BLOCKED, air, stone);
        assertEquals(viS2C, roundTrip(viS2C, VerifiedInteractS2C::encode, VerifiedInteractS2C::decode));
        VerifiedInteractS2C viRejectS2C = new VerifiedInteractS2C(106, InteractStatus.NO_PERMISSION, null, stone);
        assertEquals(viRejectS2C, roundTrip(viRejectS2C, VerifiedInteractS2C::encode, VerifiedInteractS2C::decode));
        assertNull(roundTrip(viRejectS2C, VerifiedInteractS2C::encode, VerifiedInteractS2C::decode).actualAfter());

        VerifiedInstantBreakC2S vibC2S = new VerifiedInstantBreakC2S(107, (byte) 5, pos, WireDirection.NORTH, WireBlockState.of("minecraft:slime_block"), (byte) 0);
        assertEquals(vibC2S, roundTrip(vibC2S, VerifiedInstantBreakC2S::encode, VerifiedInstantBreakC2S::decode));
        assertFalse(vibC2S.switchSelectedSlot());

        VerifiedInstantBreakC2S vibSwitchC2S = new VerifiedInstantBreakC2S(107, (byte) 0, pos, WireDirection.UP, WireBlockState.of("minecraft:stone"), PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT);
        assertEquals(vibSwitchC2S, roundTrip(vibSwitchC2S, VerifiedInstantBreakC2S::encode, VerifiedInstantBreakC2S::decode));
        assertTrue(vibSwitchC2S.switchSelectedSlot());

        VerifiedInstantBreakS2C vibS2C = new VerifiedInstantBreakS2C(107, BreakStatus.NOT_INSTANT_BREAKABLE, air, stone);
        assertEquals(vibS2C, roundTrip(vibS2C, VerifiedInstantBreakS2C::encode, VerifiedInstantBreakS2C::decode));
        VerifiedInstantBreakS2C vibRejectS2C = new VerifiedInstantBreakS2C(107, BreakStatus.RATE_LIMITED, null, stone);
        assertEquals(vibRejectS2C, roundTrip(vibRejectS2C, VerifiedInstantBreakS2C::encode, VerifiedInstantBreakS2C::decode));
        assertNull(roundTrip(vibRejectS2C, VerifiedInstantBreakS2C::encode, VerifiedInstantBreakS2C::decode).actualAfter());

        VerifiedMultiInstantBreakC2S vmibC2S = new VerifiedMultiInstantBreakC2S(
                1071,
                (byte) 2,
                WireDirection.UP,
                WireBlockState.of("minecraft:stone"),
                PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT,
                List.of(pos, new WireBlockPos(11, 64, -20))
        );
        assertEquals(vmibC2S, roundTrip(vmibC2S, VerifiedMultiInstantBreakC2S::encode, VerifiedMultiInstantBreakC2S::decode));
        assertTrue(vmibC2S.switchSelectedSlot());

        VerifiedMultiInstantBreakS2C vmibAllOkS2C = new VerifiedMultiInstantBreakS2C(1071, 0b11L, new byte[0], stone);
        VerifiedMultiInstantBreakS2C decodedVmibAllOk = roundTrip(vmibAllOkS2C, VerifiedMultiInstantBreakS2C::encode, VerifiedMultiInstantBreakS2C::decode);
        assertEquals(vmibAllOkS2C.requestId(), decodedVmibAllOk.requestId());
        assertEquals(vmibAllOkS2C.successMask(), decodedVmibAllOk.successMask());
        assertArrayEquals(new byte[0], decodedVmibAllOk.perEntryFailReasons());
        assertEquals(vmibAllOkS2C.afterHotbarStack(), decodedVmibAllOk.afterHotbarStack());

        VerifiedMultiInstantBreakS2C vmibPartialS2C = new VerifiedMultiInstantBreakS2C(
                1072, 0b01L, new byte[]{BreakStatus.SUCCESS.wireId(), BreakStatus.NOT_INSTANT_BREAKABLE.wireId()}, stone
        );
        VerifiedMultiInstantBreakS2C decodedVmibPartial = roundTrip(vmibPartialS2C, VerifiedMultiInstantBreakS2C::encode, VerifiedMultiInstantBreakS2C::decode);
        assertArrayEquals(vmibPartialS2C.perEntryFailReasons(), decodedVmibPartial.perEntryFailReasons());

        RequestInventorySyncC2S syncC2S = new RequestInventorySyncC2S(108);
        assertEquals(syncC2S, roundTrip(syncC2S, RequestInventorySyncC2S::encode, RequestInventorySyncC2S::decode));

        VerifiedSignUpdateC2S signFrontC2S = new VerifiedSignUpdateC2S(
                109,
                pos,
                true,
                List.of("第一行", "Line 2", "", "End!")
        );
        assertEquals(signFrontC2S, roundTrip(signFrontC2S, VerifiedSignUpdateC2S::encode, VerifiedSignUpdateC2S::decode));

        VerifiedSignUpdateC2S signBackC2S = new VerifiedSignUpdateC2S(
                110,
                pos,
                false,
                List.of("", "背面文字", "Test", "")
        );
        assertEquals(signBackC2S, roundTrip(signBackC2S, VerifiedSignUpdateC2S::encode, VerifiedSignUpdateC2S::decode));

        for (SignUpdateStatus status : SignUpdateStatus.values()) {
            VerifiedSignUpdateS2C signS2C = new VerifiedSignUpdateS2C(111, pos, status.ordinal() % 2 == 0, status);
            assertEquals(signS2C, roundTrip(signS2C, VerifiedSignUpdateS2C::encode, VerifiedSignUpdateS2C::decode));
        }

        String sampleTexture = "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZDQyODhlOGIzZTgxNmRmZmYxZjMxYThmNDRjNzgwNTNiNmJlNGI5MmVmODY4OGI0NTNkM2U1NTk3ZmFmNjdmMiJ9fX0=";
        GivePlayerHeadC2S headNameC2S = new GivePlayerHeadC2S(112, PlayerHeadMode.PLAYER_NAME, "NCHacker");
        assertEquals(headNameC2S, roundTrip(headNameC2S, GivePlayerHeadC2S::encode, GivePlayerHeadC2S::decode));

        GivePlayerHeadC2S headTextureC2S = new GivePlayerHeadC2S(113, PlayerHeadMode.TEXTURE, sampleTexture);
        assertEquals(headTextureC2S, roundTrip(headTextureC2S, GivePlayerHeadC2S::encode, GivePlayerHeadC2S::decode));

        for (PlayerHeadStatus status : PlayerHeadStatus.values()) {
            GivePlayerHeadS2C headS2C = new GivePlayerHeadS2C(114, status);
            assertEquals(headS2C, roundTrip(headS2C, GivePlayerHeadS2C::encode, GivePlayerHeadS2C::decode));
        }

        CreativePickItemC2S pickStoneC2S = new CreativePickItemC2S(115, (byte) 2, "minecraft:stone", 1, null);
        assertEquals(pickStoneC2S, roundTrip(pickStoneC2S, CreativePickItemC2S::encode, CreativePickItemC2S::decode));

        CreativePickItemC2S pickWaterPotionC2S = new CreativePickItemC2S(116, (byte) 8, "minecraft:potion", 1, "minecraft:water");
        assertEquals(pickWaterPotionC2S, roundTrip(pickWaterPotionC2S, CreativePickItemC2S::encode, CreativePickItemC2S::decode));

        for (CreativePickItemStatus status : CreativePickItemStatus.values()) {
            CreativePickItemS2C pickS2C = new CreativePickItemS2C(117, status, stone);
            assertEquals(pickS2C, roundTrip(pickS2C, CreativePickItemS2C::encode, CreativePickItemS2C::decode));
        }

        MergeItemC2S mergeC2S = new MergeItemC2S(118, SlotRef.shulkerSlot(35, 26), SlotRef.playerSlot(9));
        assertEquals(mergeC2S, roundTrip(mergeC2S, MergeItemC2S::encode, MergeItemC2S::decode));

        for (MergeStatus status : MergeStatus.values()) {
            MergeItemS2C mergeS2C = new MergeItemS2C(119, status, WireItemStack.EMPTY, stone);
            assertEquals(mergeS2C, roundTrip(mergeS2C, MergeItemS2C::encode, MergeItemS2C::decode));
        }
    }

    @Test
    void validatesPlayerHeadNamesTexturesAndCommandParsing() {
        String sampleTexture = "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZDQyODhlOGIzZTgxNmRmZmYxZjMxYThmNDRjNzgwNTNiNmJlNGI5MmVmODY4OGI0NTNkM2U1NTk3ZmFmNjdmMiJ9fX0=";

        assertTrue(PlayerHeadValidation.isValidPlayerName("NCHacker"));
        assertFalse(PlayerHeadValidation.isValidPlayerName(""));
        assertFalse(PlayerHeadValidation.isValidPlayerName("TooLongPlayerName17"));
        assertFalse(PlayerHeadValidation.isValidPlayerName("Bad Name"));

        assertTrue(PlayerHeadValidation.isValidTextureValue(sampleTexture));
        assertFalse(PlayerHeadValidation.isValidTextureValue(""));
        assertFalse(PlayerHeadValidation.isValidTextureValue("not-json-base64!"));
        assertFalse(PlayerHeadValidation.isValidTextureValue("aGVsbG8=")); // "hello"

        var parsedSingle = PlayerHeadValidation.parseTextureCommandArg(sampleTexture);
        assertNotNull(parsedSingle);
        assertEquals(sampleTexture, parsedSingle.textureValue());
        assertEquals(1, parsedSingle.count());

        var parsedQuotedWithCount = PlayerHeadValidation.parseTextureCommandArg("\"" + sampleTexture + "\" 16");
        assertNotNull(parsedQuotedWithCount);
        assertEquals(sampleTexture, parsedQuotedWithCount.textureValue());
        assertEquals(16, parsedQuotedWithCount.count());

        assertNull(PlayerHeadValidation.parseTextureCommandArg(sampleTexture + " 0"));
        assertNull(PlayerHeadValidation.parseTextureCommandArg(sampleTexture + " 65"));
        assertNull(PlayerHeadValidation.parseTextureCommandArg(sampleTexture + " 1 extra"));
        assertNull(PlayerHeadValidation.parseTextureCommandArg("invalid_base64"));
    }

    @Test
    void enforcesValidationBounds() {
        assertThrows(IllegalArgumentException.class, () -> SlotRef.playerSlot(36));
        assertThrows(IllegalArgumentException.class, () -> SlotRef.shulkerSlot(0, 27));

        List<PlaceEntry> tooMany = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            tooMany.add(new PlaceEntry(new WireBlockPos(i, 64, 0), WireBlockState.of("minecraft:stone")));
        }
        assertThrows(IllegalArgumentException.class, () -> new VerifiedMultiPlaceC2S(1, (byte) 0, "minecraft:stone", tooMany));

        WireItemStack nestedShulker = new WireItemStack(
                false,
                "minecraft:shulker_box",
                1,
                0,
                null,
                false,
                Collections.nCopies(27, WireItemStack.EMPTY)
        );
        List<WireItemStack> outer = new ArrayList<>(Collections.nCopies(27, WireItemStack.EMPTY));
        outer.set(0, nestedShulker);
        assertThrows(IllegalArgumentException.class,
                () -> new WireItemStack(false, "minecraft:shulker_box", 1, 0, null, false, outer));
        assertThrows(IllegalArgumentException.class,
                () -> new ProtocolHelloS2C(-1, "26.1.2", 4790, 64, 128, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new VerifiedSignUpdateC2S(1, new WireBlockPos(0, 64, 0), true, List.of("a", "b", "c")));
        assertThrows(IllegalArgumentException.class,
                () -> new VerifiedSignUpdateC2S(1, new WireBlockPos(0, 64, 0), true,
                        List.of("x".repeat(PrinterConstants.SIGN_MAX_LINE_LENGTH + 1), "", "", "")));
        assertThrows(IllegalArgumentException.class,
                () -> new GivePlayerHeadC2S(1, PlayerHeadMode.PLAYER_NAME, ""));
        assertThrows(IllegalArgumentException.class,
                () -> new GivePlayerHeadC2S(1, PlayerHeadMode.PLAYER_NAME, "x".repeat(PrinterConstants.PLAYER_HEAD_MAX_NAME_LENGTH + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> new GivePlayerHeadC2S(1, PlayerHeadMode.TEXTURE, "x".repeat(PrinterConstants.PLAYER_HEAD_MAX_TEXTURE_LENGTH + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> new CreativePickItemC2S(1, (byte) -1, "minecraft:stone", 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CreativePickItemC2S(1, (byte) 9, "minecraft:stone", 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CreativePickItemC2S(1, (byte) 0, "", 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CreativePickItemC2S(1, (byte) 0, "minecraft:stone", 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CreativePickItemC2S(1, (byte) 0, "minecraft:stone", PrinterConstants.CREATIVE_PICK_MAX_COUNT + 1, null));
    }

    @Test
    void catalogIncludesKnown2612EntriesAndAllowsCustomNamespaces() {
        assertTrue(Vanilla2612Catalog.blockCount() > 1000, "Expected >1000 vanilla 26.1.2 blocks");
        assertTrue(Vanilla2612Catalog.itemCount() > 1200, "Expected >1200 vanilla 26.1.2 items");

        assertTrue(Vanilla2612Catalog.isVanilla2612Block("minecraft:stone"));
        assertTrue(Vanilla2612Catalog.isVanilla2612Block("minecraft:leaf_litter"));
        assertTrue(Vanilla2612Catalog.isVanilla2612Item("minecraft:shulker_box"));

        assertFalse(Vanilla2612Catalog.isVanilla2612Block("minecraft:nonexistent_future_block"));
        assertFalse(Vanilla2612Catalog.isVanilla2612Item("minecraft:nonexistent_future_item"));

        assertTrue(Vanilla2612Catalog.isVanilla2612Block("somemod:custom_block"));
        assertTrue(Vanilla2612Catalog.isVanilla2612Item("somemod:custom_item"));
    }
}
