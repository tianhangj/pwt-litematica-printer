package pwt.litematica.printer.server;

import com.mojang.serialization.Lifecycle;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeAccess;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.GlowLichenBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MangrovePropaguleBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.RedStoneWireBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SnowyBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.FuelValues;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.WritableLevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;
import net.minecraft.world.ticks.ScheduledTick;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.server.executor.BlockStateSanitizer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerVanillaPlacementParityTest {
    private static HolderLookup.Provider vanillaLookup;
    private static RegistryAccess.Frozen registryAccess;
    private static Holder<DimensionType> overworldType;

    @BeforeAll
    static void bootstrapWithVanillaTags() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        vanillaLookup = VanillaRegistries.createLookup();
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                .build(vanillaLookup)
                .forEach(DataComponentInitializers.PendingComponents::apply);

        try (var vanillaPack = ServerPacksSource.createVanillaPackSource();
             var resourceManager = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(vanillaPack))) {
            RegistryAccess.Frozen staticRegistries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            TagLoader.loadTagsForExistingRegistries(resourceManager, staticRegistries)
                    .forEach(Registry.PendingTags::apply);
        }

        Registry<Biome> biomeRegistry = copyRegistry(vanillaLookup, Registries.BIOME);
        Registry<?> damageTypeRegistry = copyRegistry(vanillaLookup, Registries.DAMAGE_TYPE);
        Registry<DimensionType> dimensionTypeRegistry = copyRegistry(vanillaLookup, Registries.DIMENSION_TYPE);

        registryAccess = new RegistryAccess.ImmutableRegistryAccess(List.of(
                biomeRegistry,
                damageTypeRegistry,
                dimensionTypeRegistry
        )).freeze();
        overworldType = dimensionTypeRegistry.getOrThrow(BuiltinDimensionTypes.OVERWORLD);
    }

    private static <T> Registry<T> copyRegistry(
            HolderLookup.Provider provider,
            ResourceKey<? extends Registry<T>> key
    ) {
        MappedRegistry<T> reg = new MappedRegistry<>(key, Lifecycle.stable());
        HolderLookup.RegistryLookup<T> lookup = provider.lookupOrThrow(key);
        lookup.listElements().forEach(ref -> reg.register(ref.key(), ref.value(), RegistrationInfo.BUILT_IN));
        reg.freeze();
        return reg;
    }

    private static BlockStateSanitizer.SanitizeResult resolve(TestLevel level, BlockPos pos, BlockState requested) {
        return BlockStateSanitizer.resolveForPlacement(
                level,
                null,
                InteractionHand.MAIN_HAND,
                ItemStack.EMPTY,
                pos,
                level.getBlockState(pos),
                requested
        );
    }

    @Test
    void fenceWallAndIronBarsComputeNeighborConnectionsAndWaterlogging() {
        TestLevel level = new TestLevel();
        BlockPos center = new BlockPos(0, 64, 0);
        level.setBlock(center.north(), Blocks.STONE.defaultBlockState(), 0);
        level.setBlock(center.east(), Blocks.OAK_FENCE.defaultBlockState(), 0);
        level.setBlock(center, Blocks.WATER.defaultBlockState(), 0);

        // Client sends disconnected fence; server must connect N+E and compute WATERLOGGED=true
        BlockState fenceReq = Blocks.OAK_FENCE.defaultBlockState();
        var fenceRes = resolve(level, center, fenceReq);
        assertTrue(fenceRes.valid());
        BlockState fencePlaced = fenceRes.sanitizedState();
        assertNotNull(fencePlaced);
        assertTrue(fencePlaced.getValue(FenceBlock.NORTH));
        assertTrue(fencePlaced.getValue(FenceBlock.EAST));
        assertFalse(fencePlaced.getValue(FenceBlock.SOUTH));
        assertFalse(fencePlaced.getValue(FenceBlock.WEST));
        assertTrue(fencePlaced.getValue(FenceBlock.WATERLOGGED));

        // Wall connects to sturdy stone north and neighbor wall west
        TestLevel wallLevel = new TestLevel();
        wallLevel.setBlock(center.north(), Blocks.STONE.defaultBlockState(), 0);
        wallLevel.setBlock(center.west(), Blocks.COBBLESTONE_WALL.defaultBlockState(), 0);
        var wallRes = resolve(wallLevel, center, Blocks.COBBLESTONE_WALL.defaultBlockState());
        assertTrue(wallRes.valid());
        assertEquals(WallSide.LOW, wallRes.sanitizedState().getValue(WallBlock.NORTH));
        assertEquals(WallSide.LOW, wallRes.sanitizedState().getValue(WallBlock.WEST));
        assertEquals(WallSide.NONE, wallRes.sanitizedState().getValue(WallBlock.SOUTH));
        assertTrue(wallRes.sanitizedState().getValue(WallBlock.UP));

        // Iron bars connect to solid block south
        TestLevel barsLevel = new TestLevel();
        barsLevel.setBlock(center.south(), Blocks.STONE.defaultBlockState(), 0);
        var barsRes = resolve(barsLevel, center, Blocks.IRON_BARS.defaultBlockState());
        assertTrue(barsRes.valid());
        assertTrue(barsRes.sanitizedState().getValue(IronBarsBlock.SOUTH));
        assertFalse(barsRes.sanitizedState().getValue(IronBarsBlock.NORTH));
    }

    @Test
    void stairsIgnoreForgedCornerShapeAndComputeFromNeighbors() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);

        // In open air, forged INNER_LEFT must sanitize to STRAIGHT
        BlockState forgedCorner = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.NORTH)
                .setValue(StairBlock.HALF, Half.TOP)
                .setValue(StairBlock.SHAPE, StairsShape.INNER_LEFT);
        var openRes = resolve(level, pos, forgedCorner);
        assertTrue(openRes.valid());
        assertEquals(Direction.NORTH, openRes.sanitizedState().getValue(StairBlock.FACING));
        assertEquals(Half.TOP, openRes.sanitizedState().getValue(StairBlock.HALF));
        assertEquals(StairsShape.STRAIGHT, openRes.sanitizedState().getValue(StairBlock.SHAPE));

        // With perpendicular stair at pos.north() (facing WEST), vanilla computes OUTER_LEFT
        level.setBlock(pos.north(), Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.WEST)
                .setValue(StairBlock.HALF, Half.TOP), 0);
        var outerRes = resolve(level, pos, Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.NORTH)
                .setValue(StairBlock.HALF, Half.TOP));
        assertTrue(outerRes.valid());
        assertEquals(StairsShape.OUTER_LEFT, outerRes.sanitizedState().getValue(StairBlock.SHAPE));

        // With perpendicular stair at pos.south() (facing WEST), vanilla computes INNER_LEFT
        level.setBlock(pos.north(), Blocks.AIR.defaultBlockState(), 0);
        level.setBlock(pos.south(), Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.WEST)
                .setValue(StairBlock.HALF, Half.TOP), 0);
        var innerRes = resolve(level, pos, Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.NORTH)
                .setValue(StairBlock.HALF, Half.TOP));
        assertTrue(innerRes.valid());
        assertEquals(StairsShape.INNER_LEFT, innerRes.sanitizedState().getValue(StairBlock.SHAPE));
    }

    @Test
    void railsNormalizeCurvedAndAscendingShapesToAxis() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);
        level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 0);

        var curvedRes = resolve(level, pos, Blocks.RAIL.defaultBlockState().setValue(BaseRailBlock.WATERLOGGED, false)
                .setValue(net.minecraft.world.level.block.RailBlock.SHAPE, RailShape.SOUTH_EAST));
        assertTrue(curvedRes.valid());
        assertEquals(RailShape.NORTH_SOUTH, curvedRes.sanitizedState().getValue(net.minecraft.world.level.block.RailBlock.SHAPE));

        var ascendingEastRes = resolve(level, pos, Blocks.POWERED_RAIL.defaultBlockState()
                .setValue(net.minecraft.world.level.block.PoweredRailBlock.SHAPE, RailShape.ASCENDING_EAST));
        assertTrue(ascendingEastRes.valid());
        assertEquals(RailShape.EAST_WEST, ascendingEastRes.sanitizedState().getValue(net.minecraft.world.level.block.PoweredRailBlock.SHAPE));
    }

    @Test
    void campfireComputesWaterloggedLitFalseAndSignalFire() {
        TestLevel waterLevel = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);
        waterLevel.setBlock(pos, Blocks.WATER.defaultBlockState(), 0);
        var waterRes = resolve(waterLevel, pos, Blocks.CAMPFIRE.defaultBlockState()
                .setValue(CampfireBlock.LIT, true)
                .setValue(CampfireBlock.FACING, Direction.EAST));
        assertTrue(waterRes.valid());
        assertTrue(waterRes.sanitizedState().getValue(CampfireBlock.WATERLOGGED));
        assertFalse(waterRes.sanitizedState().getValue(CampfireBlock.LIT));
        assertEquals(Direction.EAST, waterRes.sanitizedState().getValue(CampfireBlock.FACING));

        TestLevel hayLevel = new TestLevel();
        hayLevel.setBlock(pos.below(), Blocks.HAY_BLOCK.defaultBlockState(), 0);
        var hayRes = resolve(hayLevel, pos, Blocks.CAMPFIRE.defaultBlockState());
        assertTrue(hayRes.valid());
        assertTrue(hayRes.sanitizedState().getValue(CampfireBlock.LIT));
        assertTrue(hayRes.sanitizedState().getValue(CampfireBlock.SIGNAL_FIRE));
    }

    @Test
    void mangrovePropaguleStripsHangingAndForcesAge4() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);
        level.setBlock(pos.below(), Blocks.DIRT.defaultBlockState(), 0);

        BlockState hangingReq = Blocks.MANGROVE_PROPAGULE.defaultBlockState()
                .setValue(MangrovePropaguleBlock.HANGING, true)
                .setValue(MangrovePropaguleBlock.AGE, 0);
        var res = resolve(level, pos, hangingReq);
        assertTrue(res.valid());
        assertFalse(res.sanitizedState().getValue(MangrovePropaguleBlock.HANGING));
        assertEquals(4, res.sanitizedState().getValue(MangrovePropaguleBlock.AGE));
    }

    @Test
    void vineAndMultifaceVerifyEveryRequestedFace() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);
        level.setBlock(pos.north(), Blocks.STONE.defaultBlockState(), 0);

        // North has wall, South does not -> must reject
        BlockState invalidVine = Blocks.VINE.defaultBlockState()
                .setValue(VineBlock.NORTH, true)
                .setValue(VineBlock.SOUTH, true);
        var badVineRes = resolve(level, pos, invalidVine);
        assertFalse(badVineRes.valid());
        assertEquals(PlaceStatus.CANNOT_SURVIVE, badVineRes.failStatus());

        // North wall only -> valid
        var okVineRes = resolve(level, pos, Blocks.VINE.defaultBlockState().setValue(VineBlock.NORTH, true));
        assertTrue(okVineRes.valid());
        assertTrue(okVineRes.sanitizedState().getValue(VineBlock.NORTH));

        // Vine hanging from vine above on same horizontal face -> valid
        level.setBlock(pos.north(), Blocks.AIR.defaultBlockState(), 0);
        level.setBlock(pos.above(), Blocks.VINE.defaultBlockState().setValue(VineBlock.EAST, true), 0);
        var hangingVineRes = resolve(level, pos, Blocks.VINE.defaultBlockState().setValue(VineBlock.EAST, true));
        assertTrue(hangingVineRes.valid());

        // Glow lichen with unsupported face -> must reject
        TestLevel lichenLevel = new TestLevel();
        lichenLevel.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 0);
        BlockState badLichen = Blocks.GLOW_LICHEN.defaultBlockState()
                .setValue(GlowLichenBlock.getFaceProperty(Direction.DOWN), true)
                .setValue(GlowLichenBlock.getFaceProperty(Direction.NORTH), true);
        var badLichenRes = resolve(lichenLevel, pos, badLichen);
        assertFalse(badLichenRes.valid());
        assertEquals(PlaceStatus.CANNOT_SURVIVE, badLichenRes.failStatus());

        var okLichenRes = resolve(lichenLevel, pos, Blocks.GLOW_LICHEN.defaultBlockState()
                .setValue(GlowLichenBlock.getFaceProperty(Direction.DOWN), true));
        assertTrue(okLichenRes.valid());
    }

    @Test
    void seagrassAndKelpRequireFullWaterAndBambooTransformsOnDirt() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);
        level.setBlock(pos.below(), Blocks.SAND.defaultBlockState(), 0);

        // Out of water -> must reject (prevents creating water source on land)
        var airSeagrass = resolve(level, pos, Blocks.SEAGRASS.defaultBlockState());
        assertFalse(airSeagrass.valid());
        assertEquals(PlaceStatus.CANNOT_SURVIVE, airSeagrass.failStatus());

        var airKelp = resolve(level, pos, Blocks.KELP.defaultBlockState());
        assertFalse(airKelp.valid());
        assertEquals(PlaceStatus.CANNOT_SURVIVE, airKelp.failStatus());

        // In full water -> succeeds
        level.setBlock(pos, Blocks.WATER.defaultBlockState(), 0);
        assertTrue(resolve(level, pos, Blocks.SEAGRASS.defaultBlockState()).valid());
        assertTrue(resolve(level, pos, Blocks.KELP.defaultBlockState()).valid());

        // Bamboo in water -> fails
        assertFalse(resolve(level, pos, Blocks.BAMBOO.defaultBlockState()).valid());

        // Bamboo on dirt in air -> transforms to BAMBOO_SAPLING
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 0);
        level.setBlock(pos.below(), Blocks.DIRT.defaultBlockState(), 0);
        var bambooRes = resolve(level, pos, Blocks.BAMBOO.defaultBlockState().setValue(BambooStalkBlock.AGE, 1));
        assertTrue(bambooRes.valid());
        assertEquals(Blocks.BAMBOO_SAPLING, bambooRes.sanitizedState().getBlock());
    }

    @Test
    void concretePowderSolidifiesNearWaterAndCoralSchedulesDieTickOutOfWater() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);
        level.setBlock(pos.north(), Blocks.WATER.defaultBlockState(), 0);

        var concreteRes = resolve(level, pos, Blocks.WHITE_CONCRETE_POWDER.defaultBlockState());
        assertTrue(concreteRes.valid());
        assertEquals(Blocks.WHITE_CONCRETE, concreteRes.sanitizedState().getBlock());

        TestLevel dryLevel = new TestLevel();
        var coralRes = resolve(dryLevel, pos, Blocks.TUBE_CORAL_BLOCK.defaultBlockState());
        assertTrue(coralRes.valid());
        assertEquals(Blocks.TUBE_CORAL_BLOCK, coralRes.sanitizedState().getBlock());
        assertEquals(1, dryLevel.scheduledBlockTicks.size());
    }

    @Test
    void ceilingHangingSignAndBellEnforceSupportConstraints() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);

        // Full stone ceiling -> attached=false snaps to cardinal rotation 4
        level.setBlock(pos.above(), Blocks.STONE.defaultBlockState(), 0);
        var signFullRes = resolve(level, pos, Blocks.OAK_HANGING_SIGN.defaultBlockState()
                .setValue(CeilingHangingSignBlock.ATTACHED, false)
                .setValue(CeilingHangingSignBlock.ROTATION, 4));
        assertTrue(signFullRes.valid());
        assertFalse(signFullRes.sanitizedState().getValue(CeilingHangingSignBlock.ATTACHED));
        assertEquals(4, signFullRes.sanitizedState().getValue(CeilingHangingSignBlock.ROTATION));

        // Chain ceiling -> attached=true even if client requested attached=false
        level.setBlock(pos.above(), Blocks.IRON_CHAIN.defaultBlockState(), 0);
        var signChainRes = resolve(level, pos, Blocks.OAK_HANGING_SIGN.defaultBlockState()
                .setValue(CeilingHangingSignBlock.ATTACHED, false)
                .setValue(CeilingHangingSignBlock.ROTATION, 3));
        assertTrue(signChainRes.valid());
        assertTrue(signChainRes.sanitizedState().getValue(CeilingHangingSignBlock.ATTACHED));
        assertEquals(3, signChainRes.sanitizedState().getValue(CeilingHangingSignBlock.ROTATION));

        // Bell between two sturdy walls -> DOUBLE_WALL; with floor only -> wall request fails
        TestLevel bellLevel = new TestLevel();
        bellLevel.setBlock(pos.east(), Blocks.STONE.defaultBlockState(), 0);
        bellLevel.setBlock(pos.west(), Blocks.STONE.defaultBlockState(), 0);
        var doubleWallBell = resolve(bellLevel, pos, Blocks.BELL.defaultBlockState()
                .setValue(BellBlock.FACING, Direction.EAST)
                .setValue(BellBlock.ATTACHMENT, BellAttachType.DOUBLE_WALL));
        assertTrue(doubleWallBell.valid());
        assertEquals(BellAttachType.DOUBLE_WALL, doubleWallBell.sanitizedState().getValue(BellBlock.ATTACHMENT));

        TestLevel floorOnlyLevel = new TestLevel();
        floorOnlyLevel.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 0);
        var forgedWallBell = resolve(floorOnlyLevel, pos, Blocks.BELL.defaultBlockState()
                .setValue(BellBlock.FACING, Direction.EAST)
                .setValue(BellBlock.ATTACHMENT, BellAttachType.SINGLE_WALL));
        assertFalse(forgedWallBell.valid());
        assertEquals(PlaceStatus.CANNOT_SURVIVE, forgedWallBell.failStatus());
    }

    @Test
    void scaffoldingLeavesSnowyFenceGateRedstoneWireAndMushroomComputeWorldState() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);

        // Scaffolding on solid floor -> distance=0, bottom=false
        level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 0);
        var scaffRes = resolve(level, pos, Blocks.SCAFFOLDING.defaultBlockState()
                .setValue(ScaffoldingBlock.DISTANCE, 7)
                .setValue(ScaffoldingBlock.BOTTOM, true));
        assertTrue(scaffRes.valid());
        assertEquals(0, scaffRes.sanitizedState().getValue(ScaffoldingBlock.DISTANCE));
        assertFalse(scaffRes.sanitizedState().getValue(ScaffoldingBlock.BOTTOM));

        // Leaves adjacent to oak log -> persistent=true, distance=1
        level.setBlock(pos.north(), Blocks.OAK_LOG.defaultBlockState(), 0);
        var leavesRes = resolve(level, pos, Blocks.OAK_LEAVES.defaultBlockState());
        assertTrue(leavesRes.valid());
        assertTrue(leavesRes.sanitizedState().getValue(LeavesBlock.PERSISTENT));
        assertEquals(1, leavesRes.sanitizedState().getValue(LeavesBlock.DISTANCE));

        // Grass block under snow layer -> snowy=true
        TestLevel snowLevel = new TestLevel();
        snowLevel.setBlock(pos.above(), Blocks.SNOW.defaultBlockState(), 0);
        var grassRes = resolve(snowLevel, pos, Blocks.GRASS_BLOCK.defaultBlockState());
        assertTrue(grassRes.valid());
        assertTrue(grassRes.sanitizedState().getValue(SnowyBlock.SNOWY));

        // FenceGate facing NORTH beside wall on WEST -> in_wall=true
        TestLevel gateLevel = new TestLevel();
        gateLevel.setBlock(pos.west(), Blocks.COBBLESTONE_WALL.defaultBlockState(), 0);
        var gateRes = resolve(gateLevel, pos, Blocks.OAK_FENCE_GATE.defaultBlockState()
                .setValue(FenceGateBlock.FACING, Direction.NORTH));
        assertTrue(gateRes.valid());
        assertTrue(gateRes.sanitizedState().getValue(FenceGateBlock.IN_WALL));

        // Redstone wire next to east wire connects east/west
        TestLevel wireLevel = new TestLevel();
        wireLevel.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 0);
        wireLevel.setBlock(pos.east(), Blocks.REDSTONE_WIRE.defaultBlockState(), 0);
        var wireRes = resolve(wireLevel, pos, Blocks.REDSTONE_WIRE.defaultBlockState());
        assertTrue(wireRes.valid());
        assertEquals(RedstoneSide.SIDE, wireRes.sanitizedState().getValue(RedStoneWireBlock.EAST));
        assertEquals(RedstoneSide.SIDE, wireRes.sanitizedState().getValue(RedStoneWireBlock.WEST));

        // Huge mushroom block adjacent to another mushroom block sets touching face false
        TestLevel mushLevel = new TestLevel();
        mushLevel.setBlock(pos.north(), Blocks.RED_MUSHROOM_BLOCK.defaultBlockState(), 0);
        var mushRes = resolve(mushLevel, pos, Blocks.RED_MUSHROOM_BLOCK.defaultBlockState());
        assertTrue(mushRes.valid());
        assertFalse(mushRes.sanitizedState().getValue(HugeMushroomBlock.NORTH));
        assertTrue(mushRes.sanitizedState().getValue(HugeMushroomBlock.SOUTH));
    }

    @Test
    void honorsUserApprovedExceptionsForRepeaterComparatorNoteBlockDoorAndChest() {
        TestLevel level = new TestLevel();
        BlockPos pos = new BlockPos(0, 64, 0);
        level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 0);

        // Repeater preserves requested DELAY while computing LOCKED from side repeater
        level.setBlock(pos.east(), Blocks.REPEATER.defaultBlockState()
                .setValue(RepeaterBlock.FACING, Direction.EAST)
                .setValue(RepeaterBlock.POWERED, true), 0);
        var repeaterRes = resolve(level, pos, Blocks.REPEATER.defaultBlockState()
                .setValue(RepeaterBlock.FACING, Direction.NORTH)
                .setValue(RepeaterBlock.DELAY, 4));
        assertTrue(repeaterRes.valid());
        assertEquals(4, repeaterRes.sanitizedState().getValue(RepeaterBlock.DELAY));
        assertEquals(Direction.NORTH, repeaterRes.sanitizedState().getValue(RepeaterBlock.FACING));
        assertTrue(repeaterRes.sanitizedState().getValue(RepeaterBlock.LOCKED));

        // Comparator preserves requested MODE
        var comparatorRes = resolve(level, pos, Blocks.COMPARATOR.defaultBlockState()
                .setValue(ComparatorBlock.FACING, Direction.SOUTH)
                .setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT));
        assertTrue(comparatorRes.valid());
        assertEquals(ComparatorMode.SUBTRACT, comparatorRes.sanitizedState().getValue(ComparatorBlock.MODE));
        assertEquals(Direction.SOUTH, comparatorRes.sanitizedState().getValue(ComparatorBlock.FACING));

        // NoteBlock preserves requested NOTE while computing INSTRUMENT from block below
        var noteRes = resolve(level, pos, Blocks.NOTE_BLOCK.defaultBlockState()
                .setValue(NoteBlock.NOTE, 15));
        assertTrue(noteRes.valid());
        assertEquals(15, noteRes.sanitizedState().getValue(NoteBlock.NOTE));
        assertEquals(NoteBlockInstrument.BASEDRUM, noteRes.sanitizedState().getValue(NoteBlock.INSTRUMENT));

        // Door honors requested FACING and HINGE directly (ignoring left/right solid balance) while computing POWERED/OPEN
        TestLevel doorLevel = new TestLevel();
        doorLevel.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), 0);
        doorLevel.setBlock(pos.west(), Blocks.STONE.defaultBlockState(), 0);
        doorLevel.setBlock(pos.west().above(), Blocks.STONE.defaultBlockState(), 0);
        var doorRes = resolve(doorLevel, pos, Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, Direction.NORTH)
                .setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT)
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        assertTrue(doorRes.valid());
        assertEquals(Direction.NORTH, doorRes.sanitizedState().getValue(DoorBlock.FACING));
        assertEquals(DoorHingeSide.RIGHT, doorRes.sanitizedState().getValue(DoorBlock.HINGE));
        assertFalse(doorRes.sanitizedState().getValue(DoorBlock.POWERED));

        // Chest & CopperChest honor requested FACING and TYPE directly while computing WATERLOGGED
        TestLevel chestLevel = new TestLevel();
        chestLevel.setBlock(pos, Blocks.WATER.defaultBlockState(), 0);
        var chestRes = resolve(chestLevel, pos, Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.EAST)
                .setValue(ChestBlock.TYPE, ChestType.LEFT));
        assertTrue(chestRes.valid());
        assertEquals(Direction.EAST, chestRes.sanitizedState().getValue(ChestBlock.FACING));
        assertEquals(ChestType.LEFT, chestRes.sanitizedState().getValue(ChestBlock.TYPE));
        assertTrue(chestRes.sanitizedState().getValue(ChestBlock.WATERLOGGED));

        var copperChestRes = resolve(chestLevel, pos, Blocks.COPPER_CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.WEST)
                .setValue(ChestBlock.TYPE, ChestType.RIGHT));
        assertTrue(copperChestRes.valid());
        assertEquals(Direction.WEST, copperChestRes.sanitizedState().getValue(ChestBlock.FACING));
        assertEquals(ChestType.RIGHT, copperChestRes.sanitizedState().getValue(ChestBlock.TYPE));
        assertTrue(copperChestRes.sanitizedState().getValue(ChestBlock.WATERLOGGED));

        // Bed rejects invalid non-replaceable head position
        TestLevel bedLevel = new TestLevel();
        bedLevel.setBlock(pos.north(), Blocks.STONE.defaultBlockState(), 0);
        var blockedBedRes = resolve(bedLevel, pos, Blocks.RED_BED.defaultBlockState()
                .setValue(BedBlock.FACING, Direction.NORTH)
                .setValue(BedBlock.PART, BedPart.FOOT));
        assertFalse(blockedBedRes.valid());
        assertEquals(PlaceStatus.CANNOT_SURVIVE, blockedBedRes.failStatus());
    }

    private static final class TestWritableLevelData implements WritableLevelData {
        private RespawnData respawnData = RespawnData.DEFAULT;

        @Override
        public void setSpawn(RespawnData respawnData) {
            this.respawnData = respawnData;
        }

        @Override
        public RespawnData getRespawnData() {
            return this.respawnData;
        }

        @Override
        public long getGameTime() {
            return 0L;
        }

        @Override
        public boolean isHardcore() {
            return false;
        }

        @Override
        public Difficulty getDifficulty() {
            return Difficulty.NORMAL;
        }

        @Override
        public boolean isDifficultyLocked() {
            return false;
        }
    }

    private static final class TestLevel extends Level {
        private final Map<BlockPos, BlockState> blocks = new HashMap<>();
        private final WorldBorder worldBorder = new WorldBorder();
        private final TickRateManager tickRateManager = new TickRateManager();
        private final Scoreboard scoreboard = new Scoreboard();
        private final EnvironmentAttributeSystem envAttributes = EnvironmentAttributeSystem.builder().build();
        private final PotionBrewing potionBrewing = PotionBrewing.EMPTY;
        private final FuelValues fuelValues = new FuelValues.Builder(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY),
                FeatureFlags.VANILLA_SET
        ).build();
        private final ClockManager clockManager = definition -> 0L;
        private final List<ScheduledTick<Block>> scheduledBlockTicks = new ArrayList<>();
        private final LevelTickAccess<Block> blockTickAccess = new LevelTickAccess<>() {
            @Override
            public void schedule(ScheduledTick<Block> tick) {
                scheduledBlockTicks.add(tick);
            }

            @Override
            public boolean hasScheduledTick(BlockPos pos, Block type) {
                return false;
            }

            @Override
            public boolean willTickThisTick(BlockPos pos, Block type) {
                return false;
            }

            @Override
            public int count() {
                return scheduledBlockTicks.size();
            }
        };
        private final ChunkSource chunkSource = new ChunkSource() {
            @Override
            public @Nullable ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus status, boolean load) {
                return null;
            }

            @Override
            public void tick(BooleanSupplier hasTimeLeft, boolean tickChunks) {
            }

            @Override
            public String gatherStats() {
                return "test";
            }

            @Override
            public int getLoadedChunksCount() {
                return 0;
            }

            @Override
            public LevelLightEngine getLightEngine() {
                return null;
            }

            @Override
            public net.minecraft.world.level.BlockGetter getLevel() {
                return TestLevel.this;
            }
        };
        private final LevelEntityGetter<Entity> entityGetter = new LevelEntityGetter<>() {
            @Override
            public @Nullable Entity get(int id) {
                return null;
            }

            @Override
            public @Nullable Entity get(UUID uuid) {
                return null;
            }

            @Override
            public Iterable<Entity> getAll() {
                return List.of();
            }

            @Override
            public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> consumer) {
            }

            @Override
            public void get(AABB box, Consumer<Entity> consumer) {
            }

            @Override
            public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> consumer) {
            }
        };

        TestLevel() {
            super(
                    new TestWritableLevelData(),
                    Level.OVERWORLD,
                    registryAccess,
                    overworldType,
                    false,
                    false,
                    0L,
                    1000000
            );
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return this.blocks.getOrDefault(pos.immutable(), Blocks.AIR.defaultBlockState());
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return this.getBlockState(pos).getFluidState();
        }

        @Override
        public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
            this.blocks.put(pos.immutable(), state);
            return true;
        }

        @Override
        public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public WorldBorder getWorldBorder() {
            return this.worldBorder;
        }

        @Override
        public LevelTickAccess<Block> getBlockTicks() {
            return this.blockTickAccess;
        }

        @Override
        public LevelTickAccess<Fluid> getFluidTicks() {
            return BlackholeTickAccess.emptyLevelList();
        }

        @Override
        public FeatureFlagSet enabledFeatures() {
            return FeatureFlags.VANILLA_SET;
        }

        @Override
        public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {
        }

        @Override
        public void playSeededSound(@Nullable Entity except, double x, double y, double z, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed) {
        }

        @Override
        public void playSeededSound(@Nullable Entity except, Entity sourceEntity, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed) {
        }

        @Override
        public void explode(@Nullable Entity source, @Nullable DamageSource damageSource, @Nullable ExplosionDamageCalculator damageCalculator, double x, double y, double z, float radius, boolean fire, ExplosionInteraction interaction, net.minecraft.core.particles.ParticleOptions smallExplosionParticles, net.minecraft.core.particles.ParticleOptions largeExplosionParticles, net.minecraft.util.random.WeightedList<net.minecraft.core.particles.ExplosionParticleInfo> blockParticles, Holder<SoundEvent> explosionSound) {
        }

        @Override
        public String gatherChunkSourceStats() {
            return "test";
        }

        @Override
        public void setRespawnData(LevelData.RespawnData respawnData) {
            this.levelData.setSpawn(respawnData);
        }

        @Override
        public LevelData.RespawnData getRespawnData() {
            return this.levelData.getRespawnData();
        }

        @Override
        public @Nullable Entity getEntity(int id) {
            return null;
        }

        @Override
        public Collection<EnderDragonPart> dragonParts() {
            return List.of();
        }

        @Override
        public TickRateManager tickRateManager() {
            return this.tickRateManager;
        }

        @Override
        public @Nullable MapItemSavedData getMapData(MapId id) {
            return null;
        }

        @Override
        public void destroyBlockProgress(int id, BlockPos pos, int progress) {
        }

        @Override
        public Scoreboard getScoreboard() {
            return this.scoreboard;
        }

        @Override
        public RecipeAccess recipeAccess() {
            return new RecipeAccess() {
                @Override
                public net.minecraft.world.item.crafting.RecipePropertySet propertySet(ResourceKey<net.minecraft.world.item.crafting.RecipePropertySet> id) {
                    return net.minecraft.world.item.crafting.RecipePropertySet.EMPTY;
                }

                @Override
                public net.minecraft.world.item.crafting.SelectableRecipe.SingleInputSet<net.minecraft.world.item.crafting.StonecutterRecipe> stonecutterRecipes() {
                    return net.minecraft.world.item.crafting.SelectableRecipe.SingleInputSet.empty();
                }
            };
        }

        @Override
        protected LevelEntityGetter<Entity> getEntities() {
            return this.entityGetter;
        }

        @Override
        public ClockManager clockManager() {
            return this.clockManager;
        }

        @Override
        public EnvironmentAttributeSystem environmentAttributes() {
            return this.envAttributes;
        }

        @Override
        public PotionBrewing potionBrewing() {
            return this.potionBrewing;
        }

        @Override
        public FuelValues fuelValues() {
            return this.fuelValues;
        }

        @Override
        public ChunkSource getChunkSource() {
            return this.chunkSource;
        }

        @Override
        public Holder<Biome> getUncachedNoiseBiome(int quartX, int quartY, int quartZ) {
            return registryAccess.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        }

        @Override
        public int getSeaLevel() {
            return 63;
        }

        @Override
        public void levelEvent(@Nullable Entity source, int type, BlockPos pos, int data) {
        }

        @Override
        public void gameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {
        }

        @Override
        public List<? extends Player> players() {
            return List.of();
        }
    }
}
