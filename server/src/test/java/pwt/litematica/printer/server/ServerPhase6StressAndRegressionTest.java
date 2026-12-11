package pwt.litematica.printer.server;

import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.server.executor.BlockStateSanitizer;
import pwt.litematica.printer.server.executor.MultiItemStackingHelper;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ActionRateLimiter;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerPhase6StressAndRegressionTest {
    @BeforeAll
    static void bootstrapRegistry() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                .build(VanillaRegistries.createLookup())
                .forEach(DataComponentInitializers.PendingComponents::apply);
    }

    @Test
    void rateLimiterHandlesBurstLoadAndTickResetAcrossPlayers() {
        ActionRateLimiter limiter = new ActionRateLimiter();
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();

        // Exhaust player A budget of 64 actions in a single tick
        for (int i = 0; i < 64; i++) {
            assertTrue(limiter.tryConsume(playerA, 1, 64));
        }
        assertFalse(limiter.tryConsume(playerA, 1, 64));
        assertEquals(64, limiter.getUsed(playerA));

        // Player B remains unaffected
        assertTrue(limiter.tryConsume(playerB, 64, 64));
        assertFalse(limiter.tryConsume(playerB, 1, 64));

        // Invalid inputs fail closed
        assertFalse(limiter.tryConsume(playerA, 0, 64));
        assertFalse(limiter.tryConsume(playerA, 1, 0));

        // clearPlayer resets single player, resetTick resets all
        limiter.clearPlayer(playerA);
        assertEquals(0, limiter.getUsed(playerA));
        assertEquals(64, limiter.getUsed(playerB));
        limiter.resetTick();
        assertEquals(0, limiter.getUsed(playerB));
        assertTrue(limiter.tryConsume(playerB, 32, 64));
    }

    @Test
    void higherVersionUnknownBlocksAndItemsFailGracefullyWithoutExceptions() {
        WireBlockState futureBlock = new WireBlockState("minecraft:future_26_3_block", Map.of("facing", "north"));
        var res = ServerWireConverter.resolveBlockState(futureBlock);
        assertTrue(res instanceof ServerWireConverter.BlockStateResolution.UnknownBlock);
        assertTrue(ServerWireConverter.resolveItem("minecraft:future_26_3_item").isEmpty());
        assertTrue(ServerWireConverter.resolveBlock("invalid::id").isEmpty());
    }

    @Test
    void batch64SanitizerAndShulkerSlotBoundaryRegression() {
        BlockState targetStairs = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.WEST)
                .setValue(StairBlock.HALF, Half.TOP);
        for (int i = 0; i < PrinterConstants.MAX_BATCH_SIZE; i++) {
            var sanitized = BlockStateSanitizer.sanitizeForPlacement(null, null, targetStairs);
            assertTrue(sanitized.valid());
            assertEquals(Direction.WEST, sanitized.sanitizedState().getValue(StairBlock.FACING));
            assertEquals(Half.TOP, sanitized.sanitizedState().getValue(StairBlock.HALF));
        }

        // Candle stacking delta regression (1 -> 4 = delta 3; 4 -> 2 = invalid)
        var up = MultiItemStackingHelper.compute(
                Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, 1),
                Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, 4)
        );
        assertTrue(up.valid());
        assertEquals(3, up.delta());

        var down = MultiItemStackingHelper.compute(
                Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, 4),
                Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, 2)
        );
        assertFalse(down.valid());

        // SlotRef boundary checks
        assertTrue(SlotRef.isValidOuterSlot(0));
        assertTrue(SlotRef.isValidOuterSlot(35));
        assertTrue(SlotRef.isValidOuterSlot(PrinterConstants.OFFHAND_SLOT));
        assertFalse(SlotRef.isValidOuterSlot(36));
        assertFalse(SlotRef.isValidOuterSlot(39));
        assertFalse(SlotRef.isValidOuterSlot(41));
    }
}
