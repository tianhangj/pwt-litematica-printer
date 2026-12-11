package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.search.PinyinSearchMatcher;
import pwt.litematica.printer.common.wire.ByteArrayWireBuf;
import pwt.litematica.printer.common.wire.PlaceEntry;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase6SearchAndStressTest {
    @Test
    void pinyinSearchMatchesEnglishChineseFullAndInitialPinyin() {
        assertTrue(PinyinSearchMatcher.matches("", "minecraft:stone", "石头"));
        assertTrue(PinyinSearchMatcher.matches("   ", "minecraft:stone", "石头"));

        // Registry ID & localized substring
        assertTrue(PinyinSearchMatcher.matches("slime", "minecraft:slime_block", "黏液块"));
        assertTrue(PinyinSearchMatcher.matches("oak_planks", "minecraft:oak_planks", "橡木木板"));
        assertTrue(PinyinSearchMatcher.matches("橡木", "minecraft:oak_planks", "橡木木板"));

        // Full pinyin
        assertTrue(PinyinSearchMatcher.matches("qianyinghe", "minecraft:shulker_box", "潜影盒"));
        assertTrue(PinyinSearchMatcher.matches("heiyaoshi", "minecraft:obsidian", "黑曜石"));
        assertTrue(PinyinSearchMatcher.matches("nianyekuai", "minecraft:slime_block", "黏液块"));
        assertTrue(PinyinSearchMatcher.matches("faguangdiyi", "minecraft:glow_lichen", "发光地衣"));
        assertTrue(PinyinSearchMatcher.matches("qupixiangmuyuanmu", "minecraft:stripped_oak_log", "去皮橡木原木"));

        // Initial shorthand
        assertTrue(PinyinSearchMatcher.matches("qyh", "minecraft:shulker_box", "潜影盒"));
        assertTrue(PinyinSearchMatcher.matches("hys", "minecraft:obsidian", "黑曜石"));
        assertTrue(PinyinSearchMatcher.matches("nyk", "minecraft:slime_block", "黏液块"));
        assertTrue(PinyinSearchMatcher.matches("fgdy", "minecraft:glow_lichen", "发光地衣"));

        // Mixed Chinese + pinyin, extended hanzi, and case-insensitive query via PinIn
        assertTrue(PinyinSearchMatcher.matches("qian影", "minecraft:shulker_box", "潜影盒"));
        assertTrue(PinyinSearchMatcher.matches("黑ys", "minecraft:obsidian", "黑曜石"));
        assertTrue(PinyinSearchMatcher.matches("taixian", "minecraft:moss_block", "苔藓块"));
        assertTrue(PinyinSearchMatcher.matches("txk", "minecraft:moss_block", "苔藓块"));
        assertTrue(PinyinSearchMatcher.matches("lyg", "minecraft:cauldron", "炼药锅"));
        assertTrue(PinyinSearchMatcher.matches("QianYingHe", "minecraft:shulker_box", "潜影盒"));

        // Multi-token AND search
        assertTrue(PinyinSearchMatcher.matches("oak plank", "minecraft:oak_planks", "橡木木板"));
        assertTrue(PinyinSearchMatcher.matches("红石 灯", "minecraft:redstone_lamp", "红石灯"));

        // Fuzzy subsequence
        assertTrue(PinyinSearchMatcher.matches("slmblk", "minecraft:slime_block", "黏液块"));

        // Negative cases
        assertFalse(PinyinSearchMatcher.matches("diamond", "minecraft:obsidian", "黑曜石"));
        assertFalse(PinyinSearchMatcher.matches("红石 门", "minecraft:redstone_lamp", "红石灯"));
        assertFalse(PinyinSearchMatcher.matches("zzq", "minecraft:slime_block", "黏液块"));
    }

    @Test
    void highLoad64EntryMultiPlaceAndShulkerCodecStress() {
        List<WireItemStack> boxSlots = new ArrayList<>(Collections.nCopies(27, WireItemStack.EMPTY));
        for (int s = 0; s < 27; s++) {
            boxSlots.set(s, WireItemStack.of("minecraft:oak_stairs", 64));
        }
        WireItemStack fullShulker = new WireItemStack(false, "minecraft:shulker_box", 1, 0, null, true, boxSlots);

        for (int iter = 0; iter < 500; iter++) {
            List<PlaceEntry> entries = new ArrayList<>(PrinterConstants.MAX_BATCH_SIZE);
            for (int i = 0; i < PrinterConstants.MAX_BATCH_SIZE; i++) {
                entries.add(new PlaceEntry(
                        new WireBlockPos(iter * 64 + i, 64 + (i % 16), -iter - i),
                        new WireBlockState("minecraft:oak_stairs", Map.of("facing", "east", "half", "bottom"))
                ));
            }

            VerifiedMultiPlaceC2S c2s = new VerifiedMultiPlaceC2S(1000 + iter, (byte) (iter % 9), "minecraft:oak_stairs", entries);
            ByteArrayWireBuf c2sWriter = new ByteArrayWireBuf();
            c2s.encode(c2sWriter);
            byte[] c2sBytes = c2sWriter.toByteArray();
            assertTrue(c2sBytes.length < 32768, "64-entry C2S packet must stay well below 32KB");
            ByteArrayWireBuf c2sReader = new ByteArrayWireBuf(c2sBytes);
            assertEquals(c2s, VerifiedMultiPlaceC2S.decode(c2sReader));
            assertEquals(0, c2sReader.readableBytes());

            long mask = (iter % 2 == 0) ? -1L : 0x5555_5555_5555_5555L;
            VerifiedMultiPlaceS2C s2c = new VerifiedMultiPlaceS2C(
                    1000 + iter,
                    mask,
                    new byte[0],
                    WireItemStack.of("minecraft:oak_stairs", 1 + (iter % 64))
            );
            ByteArrayWireBuf s2cWriter = new ByteArrayWireBuf();
            s2c.encode(s2cWriter);
            ByteArrayWireBuf s2cReader = new ByteArrayWireBuf(s2cWriter.toByteArray());
            VerifiedMultiPlaceS2C decodedS2c = VerifiedMultiPlaceS2C.decode(s2cReader);
            assertEquals(s2c.requestId(), decodedS2c.requestId());
            assertEquals(s2c.successMask(), decodedS2c.successMask());
            assertArrayEquals(s2c.perEntryFailReasons(), decodedS2c.perEntryFailReasons());
            assertEquals(s2c.afterHotbarStack(), decodedS2c.afterHotbarStack());
            assertEquals(0, s2cReader.readableBytes());

            SwapAndMultiPlaceC2S swapC2s = new SwapAndMultiPlaceC2S(
                    2000 + iter,
                    SlotRef.shulkerSlot(9 + (iter % 27), iter % 27),
                    (byte) 0,
                    "minecraft:oak_stairs",
                    entries
            );
            ByteArrayWireBuf swapC2sWriter = new ByteArrayWireBuf();
            swapC2s.encode(swapC2sWriter);
            byte[] swapBytes = swapC2sWriter.toByteArray();
            assertTrue(swapBytes.length < 32768, "64-entry SwapAndMultiPlace C2S must stay well below 32KB");
            ByteArrayWireBuf swapC2sReader = new ByteArrayWireBuf(swapBytes);
            assertEquals(swapC2s, SwapAndMultiPlaceC2S.decode(swapC2sReader));
            assertEquals(0, swapC2sReader.readableBytes());

            SwapAndMultiPlaceS2C swapS2c = new SwapAndMultiPlaceS2C(
                    2000 + iter,
                    SwapStatus.SUCCESS,
                    mask,
                    fullShulker,
                    WireItemStack.of("minecraft:oak_stairs", 64)
            );
            ByteArrayWireBuf swapS2cWriter = new ByteArrayWireBuf();
            swapS2c.encode(swapS2cWriter);
            ByteArrayWireBuf swapS2cReader = new ByteArrayWireBuf(swapS2cWriter.toByteArray());
            assertEquals(swapS2c, SwapAndMultiPlaceS2C.decode(swapS2cReader));
            assertEquals(0, swapS2cReader.readableBytes());
        }
    }
}
