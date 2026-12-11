package pwt.litematica.printer.server;

import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.GlowLichenBlock;
import net.minecraft.world.level.block.LeafLitterBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.server.executor.BlockStateSanitizer;
import pwt.litematica.printer.server.executor.MultiItemStackingHelper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerPhase2RulesTest {
    @BeforeAll
    static void bootstrapRegistry() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                .build(VanillaRegistries.createLookup())
                .forEach(DataComponentInitializers.PendingComponents::apply);
    }

    @Test
    void validatesItemBlockMatchingAndSanitizesAntiCheatProperties() {
        assertTrue(BlockStateSanitizer.isValidItemForBlock(Items.OAK_SIGN, Blocks.OAK_SIGN));
        assertTrue(BlockStateSanitizer.isValidItemForBlock(Items.OAK_SIGN, Blocks.OAK_WALL_SIGN));
        assertFalse(BlockStateSanitizer.isValidItemForBlock(Items.CAULDRON, Blocks.WATER_CAULDRON));
        assertFalse(BlockStateSanitizer.isValidItemForBlock(Items.BIG_DRIPLEAF, Blocks.BIG_DRIPLEAF_STEM));

        BlockState wallSign = Blocks.OAK_WALL_SIGN.defaultBlockState()
                .setValue(WallSignBlock.FACING, Direction.SOUTH)
                .setValue(WallSignBlock.WATERLOGGED, true);
        var signRes = BlockStateSanitizer.sanitizeForPlacement(null, null, wallSign);
        assertTrue(signRes.valid());
        assertNotNull(signRes.sanitizedState());
        assertEquals(Direction.SOUTH, signRes.sanitizedState().getValue(WallSignBlock.FACING));
        assertFalse(signRes.sanitizedState().getValue(WallSignBlock.WATERLOGGED));

        BlockState litCandle = Blocks.CANDLE.defaultBlockState()
                .setValue(CandleBlock.CANDLES, 3)
                .setValue(CandleBlock.LIT, true);
        var candleRes = BlockStateSanitizer.sanitizeForPlacement(null, null, litCandle);
        assertTrue(candleRes.valid());
        assertEquals(3, candleRes.sanitizedState().getValue(CandleBlock.CANDLES));
        assertFalse(candleRes.sanitizedState().getValue(CandleBlock.LIT));

        BlockState upperDoor = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
        var doorRes = BlockStateSanitizer.sanitizeForPlacement(null, null, upperDoor);
        assertFalse(doorRes.valid());
        assertEquals(PlaceStatus.INVALID_STATE, doorRes.failStatus());
    }

    @Test
    void computesExactDeltasForAllEightMultiItemBlockFamilies() {
        BlockState air = Blocks.AIR.defaultBlockState();

        var candlePlan = MultiItemStackingHelper.compute(
                Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, 1),
                Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.CANDLES, 4)
        );
        assertTrue(candlePlan.valid());
        assertEquals(3, candlePlan.delta());

        var picklePlan = MultiItemStackingHelper.compute(
                air,
                Blocks.SEA_PICKLE.defaultBlockState().setValue(SeaPickleBlock.PICKLES, 3)
        );
        assertTrue(picklePlan.valid());
        assertEquals(3, picklePlan.delta());

        var eggPlan = MultiItemStackingHelper.compute(
                Blocks.TURTLE_EGG.defaultBlockState().setValue(TurtleEggBlock.EGGS, 2),
                Blocks.TURTLE_EGG.defaultBlockState().setValue(TurtleEggBlock.EGGS, 4)
        );
        assertTrue(eggPlan.valid());
        assertEquals(2, eggPlan.delta());

        var slabFreshDouble = MultiItemStackingHelper.compute(
                air,
                Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE)
        );
        assertTrue(slabFreshDouble.valid());
        assertEquals(2, slabFreshDouble.delta());

        var slabUpgradeDouble = MultiItemStackingHelper.compute(
                Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM),
                Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE)
        );
        assertTrue(slabUpgradeDouble.valid());
        assertEquals(1, slabUpgradeDouble.delta());

        var flowerPlan = MultiItemStackingHelper.compute(
                Blocks.PINK_PETALS.defaultBlockState().setValue(FlowerBedBlock.AMOUNT, 1),
                Blocks.PINK_PETALS.defaultBlockState().setValue(FlowerBedBlock.AMOUNT, 3)
        );
        assertTrue(flowerPlan.valid());
        assertEquals(2, flowerPlan.delta());

        var litterProp = ((LeafLitterBlock) Blocks.LEAF_LITTER).getSegmentAmountProperty();
        var litterPlan = MultiItemStackingHelper.compute(
                air,
                Blocks.LEAF_LITTER.defaultBlockState().setValue(litterProp, 4)
        );
        assertTrue(litterPlan.valid());
        assertEquals(4, litterPlan.delta());

        var snowPlan = MultiItemStackingHelper.compute(
                Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2),
                Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 6)
        );
        assertTrue(snowPlan.valid());
        assertEquals(4, snowPlan.delta());

        var lichenPlan = MultiItemStackingHelper.compute(
                Blocks.GLOW_LICHEN.defaultBlockState().setValue(GlowLichenBlock.getFaceProperty(Direction.DOWN), true),
                Blocks.GLOW_LICHEN.defaultBlockState()
                        .setValue(GlowLichenBlock.getFaceProperty(Direction.DOWN), true)
                        .setValue(GlowLichenBlock.getFaceProperty(Direction.NORTH), true)
        );
        assertTrue(lichenPlan.valid());
        assertEquals(1, lichenPlan.delta());

        var nonMonotonicVine = MultiItemStackingHelper.compute(
                Blocks.VINE.defaultBlockState().setValue(VineBlock.NORTH, true),
                Blocks.VINE.defaultBlockState().setValue(VineBlock.SOUTH, true)
        );
        assertFalse(nonMonotonicVine.valid());
        assertEquals(PlaceStatus.INVALID_STATE, nonMonotonicVine.failStatus());
    }
}
