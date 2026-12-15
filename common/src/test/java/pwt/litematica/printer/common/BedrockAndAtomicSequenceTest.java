package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.logic.BedrockBreakBlockRules;
import pwt.litematica.printer.common.logic.BedrockRedstoneGuard;
import pwt.litematica.printer.common.logic.BedrockResourceReservation;
import pwt.litematica.printer.common.protocol.AtomicActionOp;
import pwt.litematica.printer.common.protocol.AtomicActionResult;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceC2S;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.wire.ByteArrayWireBuf;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BedrockAndAtomicSequenceTest {
    @Test
    void atomicSequenceCodecRoundTripAndBounds() {
        WireBlockPos torchPos = new WireBlockPos(1, 128, 0);
        WireBlockPos pistonPos = new WireBlockPos(0, 128, 0);
        AtomicActionOp op1 = new AtomicActionOp.InstantBreak(new VerifiedInstantBreakC2S(
                0, (byte) 0, torchPos, WireDirection.UP, WireBlockState.of("minecraft:redstone_torch"), (byte) 0
        ));
        AtomicActionOp op2 = new AtomicActionOp.InstantBreak(new VerifiedInstantBreakC2S(
                0, (byte) 0, pistonPos, WireDirection.UP, WireBlockState.of("minecraft:piston"),
                PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
        ));
        AtomicActionOp op3 = new AtomicActionOp.Place(new VerifiedPlaceC2S(
                0, (byte) 0, pistonPos, "minecraft:piston", "minecraft:piston",
                WireBlockState.of("minecraft:piston"), PrinterConstants.PLACE_FLAG_USE_OFFHAND
        ));

        AtomicActionSequenceC2S c2s = new AtomicActionSequenceC2S(42, true, List.of(op1, op2, op3));
        ByteArrayWireBuf buf = new ByteArrayWireBuf();
        c2s.encode(buf);
        AtomicActionSequenceC2S decoded = AtomicActionSequenceC2S.decode(new ByteArrayWireBuf(buf.toByteArray()));
        assertEquals(c2s, decoded);
        assertEquals(3, decoded.totalActionCost());

        assertThrows(IllegalArgumentException.class, () -> new AtomicActionSequenceC2S(1, true, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AtomicActionSequenceC2S(
                1, true, List.of(op1, op2, op3, op1, op2)
        ));

        AtomicActionSequenceS2C s2c = new AtomicActionSequenceS2C(42, List.of(
                new AtomicActionResult.InstantBreak(new VerifiedInstantBreakS2C(
                        0, BreakStatus.SUCCESS, WireBlockState.of("minecraft:air"), WireItemStack.EMPTY
                )),
                new AtomicActionResult.Place(new VerifiedPlaceS2C(0, PlaceStatus.SUCCESS, WireItemStack.EMPTY))
        ));
        ByteArrayWireBuf s2cBuf = new ByteArrayWireBuf();
        s2c.encode(s2cBuf);
        AtomicActionSequenceS2C decodedS2c = AtomicActionSequenceS2C.decode(new ByteArrayWireBuf(s2cBuf.toByteArray()));
        assertEquals(s2c, decodedS2c);
        assertTrue(decodedS2c.allSucceeded());
    }

    @Test
    void redstoneGuardDetectsQcCrossTalk() {
        WireBlockPos pistonA = new WireBlockPos(0, 128, 0);
        WireBlockPos torchA = new WireBlockPos(1, 128, 0);
        WireBlockPos pistonB = new WireBlockPos(2, 128, 0); // Adjacent to torchA -> cross-talk!
        WireBlockPos pistonFar = new WireBlockPos(5, 128, 5);

        Set<WireBlockPos> activePower = BedrockRedstoneGuard.computeTorchPowerZone(torchA);
        Set<WireBlockPos> activeSens = BedrockRedstoneGuard.computePistonSensitiveZone(pistonA);

        assertTrue(BedrockRedstoneGuard.conflictsWithActive(
                Set.of(pistonB),
                Set.of(),
                BedrockRedstoneGuard.computePistonSensitiveZone(pistonB),
                Set.of(pistonA, torchA),
                activePower,
                activeSens
        ));
        assertFalse(BedrockRedstoneGuard.conflictsWithActive(
                Set.of(pistonFar),
                BedrockRedstoneGuard.computeTorchPowerZone(new WireBlockPos(6, 128, 5)),
                BedrockRedstoneGuard.computePistonSensitiveZone(pistonFar),
                Set.of(pistonA, torchA),
                activePower,
                activeSens
        ));
    }

    @Test
    void resourceReservationPreventsOversubscription() {
        BedrockResourceReservation res = new BedrockResourceReservation(2, 1, 1);
        assertTrue(res.tryReserveNewTask(true));
        assertFalse(res.canReserveNewTask(false));
        assertEquals(0, res.pistonsRemaining());
        assertEquals(0, res.torchesRemaining());
        assertEquals(0, res.supportsRemaining());
    }

    @Test
    void breakBlockRulesEnforceExclusionsAndNormalization() {
        List<String> supportBlocks = List.of("slime_block", "minecraft:netherrack");

        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("minecraft:piston", supportBlocks));
        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("piston", supportBlocks));
        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("minecraft:piston_head", supportBlocks));
        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("minecraft:moving_piston", supportBlocks));
        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("minecraft:redstone_torch", supportBlocks));
        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("minecraft:redstone_wall_torch", supportBlocks));
        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("minecraft:slime_block", supportBlocks));
        assertTrue(BedrockBreakBlockRules.isForbiddenBreakBlock("netherrack", supportBlocks));
        assertFalse(BedrockBreakBlockRules.isForbiddenBreakBlock("minecraft:deepslate", supportBlocks));

        List<String> sanitized = BedrockBreakBlockRules.sanitizeBreakBlockIds(
                List.of(" ", "minecraft:piston", "piston", "minecraft:redstone_torch",
                        "minecraft:slime_block", "netherrack", "deepslate", "minecraft:deepslate", "minecraft:stone"),
                supportBlocks
        );
        assertEquals(List.of("minecraft:deepslate", "minecraft:stone"), sanitized);

        Set<String> whitelist = Set.of("minecraft:deepslate", "minecraft:netherrack");
        assertTrue(BedrockBreakBlockRules.shouldBreakInBedrockMode("minecraft:deepslate", whitelist, supportBlocks));
        assertFalse(BedrockBreakBlockRules.shouldBreakInBedrockMode("minecraft:netherrack", whitelist, supportBlocks));
        assertFalse(BedrockBreakBlockRules.shouldBreakInBedrockMode("minecraft:stone", whitelist, supportBlocks));
    }
}
