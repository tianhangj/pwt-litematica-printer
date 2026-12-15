package pwt.litematica.printer.server;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.network.FilteredText;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CakeBlock;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.CarvedPumpkinBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.CandleCakeCatalog;
import pwt.litematica.printer.common.protocol.CreativePickItemStatus;
import pwt.litematica.printer.common.protocol.MergeStatus;
import pwt.litematica.printer.common.protocol.PlayerHeadMode;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.server.executor.BlockStateSanitizer;
import pwt.litematica.printer.server.executor.CreativePickItemExecutor;
import pwt.litematica.printer.server.executor.GivePlayerHeadExecutor;
import pwt.litematica.printer.server.executor.SlotMergeExecutor;
import pwt.litematica.printer.server.executor.VerifiedInstantBreakExecutor;
import pwt.litematica.printer.server.executor.VerifiedInteractExecutor;
import pwt.litematica.printer.server.executor.VerifiedSignUpdateExecutor;
import pwt.litematica.printer.server.protocol.ServerWireConverter;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerPhase4And5RulesTest {
    @BeforeAll
    static void bootstrapRegistry() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                .build(VanillaRegistries.createLookup())
                .forEach(DataComponentInitializers.PendingComponents::apply);
    }

    private static boolean isValidFloatingCandleTempSupport(Block block) {
        BlockState state = block.defaultBlockState();
        return !state.isAir()
                && state.getFluidState().isEmpty()
                && !(block instanceof ScaffoldingBlock)
                && !(block instanceof FallingBlock)
                && block.defaultDestroyTime() == 0.0F
                && state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, Direction.UP, SupportType.CENTER);
    }

    @Test
    void validatesFloatingCandleTempSupportDualCriteria() {
        assertTrue(isValidFloatingCandleTempSupport(Blocks.SLIME_BLOCK));
        assertTrue(isValidFloatingCandleTempSupport(Blocks.TNT));
        assertFalse(isValidFloatingCandleTempSupport(Blocks.HONEY_BLOCK));
        assertFalse(isValidFloatingCandleTempSupport(Blocks.SCAFFOLDING));
        assertFalse(isValidFloatingCandleTempSupport(Blocks.DANDELION));
        assertFalse(isValidFloatingCandleTempSupport(Blocks.TORCH));
        assertFalse(isValidFloatingCandleTempSupport(Blocks.STONE));
        assertFalse(isValidFloatingCandleTempSupport(Blocks.AIR));
    }

    @Test
    void verifiesDistinctProtocolFlagBitsAndWireResolutionForPhase4And5() {
        assertNotEquals(0, PrinterConstants.PLACE_FLAG_USE_OFFHAND);
        assertNotEquals(0, PrinterConstants.INTERACT_FLAG_ALLOW_UNSAFE_EXPLOSIONS);
        assertNotEquals(0, PrinterConstants.INTERACT_FLAG_EMPTY_HAND_BLOCK_USE);
        assertEquals(0, PrinterConstants.INTERACT_FLAG_ALLOW_UNSAFE_EXPLOSIONS & PrinterConstants.INTERACT_FLAG_EMPTY_HAND_BLOCK_USE);

        WireBlockState pistonDown = ServerWireConverter.toWireBlockState(
                Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.DOWN)
        );
        var pistonResolved = ServerWireConverter.resolveBlockState(pistonDown);
        assertTrue(pistonResolved instanceof ServerWireConverter.BlockStateResolution.Resolved);
        assertEquals(
                Direction.DOWN,
                ((ServerWireConverter.BlockStateResolution.Resolved) pistonResolved).state().getValue(PistonBaseBlock.FACING)
        );

        WireBlockState pumpkinNorth = ServerWireConverter.toWireBlockState(
                Blocks.CARVED_PUMPKIN.defaultBlockState().setValue(CarvedPumpkinBlock.FACING, Direction.NORTH)
        );
        var pumpkinResolved = ServerWireConverter.resolveBlockState(pumpkinNorth);
        assertTrue(pumpkinResolved instanceof ServerWireConverter.BlockStateResolution.Resolved);
        assertEquals(
                Direction.NORTH,
                ((ServerWireConverter.BlockStateResolution.Resolved) pumpkinResolved).state().getValue(CarvedPumpkinBlock.FACING)
        );

        WireBlockState cauldron2 = ServerWireConverter.toWireBlockState(
                Blocks.WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 2)
        );
        var cauldronResolved = ServerWireConverter.resolveBlockState(cauldron2);
        assertTrue(cauldronResolved instanceof ServerWireConverter.BlockStateResolution.Resolved);
        assertEquals(
                2,
                ((ServerWireConverter.BlockStateResolution.Resolved) cauldronResolved).state().getValue(LayeredCauldronBlock.LEVEL)
        );

        WireBlockState anchor3 = ServerWireConverter.toWireBlockState(
                Blocks.RESPAWN_ANCHOR.defaultBlockState().setValue(RespawnAnchorBlock.CHARGE, 3)
        );
        var anchorResolved = ServerWireConverter.resolveBlockState(anchor3);
        assertTrue(anchorResolved instanceof ServerWireConverter.BlockStateResolution.Resolved);
        assertEquals(
                3,
                ((ServerWireConverter.BlockStateResolution.Resolved) anchorResolved).state().getValue(RespawnAnchorBlock.CHARGE)
        );
    }

    @Test
    void verifiesSignTextSanitizationPlainTextCheckAndStylePreservation() {
        assertEquals("", VerifiedSignUpdateExecutor.sanitizeLine(null));
        assertEquals("Hello World", VerifiedSignUpdateExecutor.sanitizeLine("§aHello §lWorld"));
        assertEquals(
                PrinterConstants.SIGN_MAX_LINE_LENGTH,
                VerifiedSignUpdateExecutor.sanitizeLine("a".repeat(PrinterConstants.SIGN_MAX_LINE_LENGTH + 20)).length()
        );

        Style redStyle = Style.EMPTY.withColor(0xFF5555);
        SignText styledPlain = new SignText(
                new Component[]{
                        Component.literal("old0").setStyle(redStyle),
                        CommonComponents.EMPTY,
                        Component.literal("old2"),
                        CommonComponents.EMPTY
                },
                new Component[]{
                        Component.literal("old0").setStyle(redStyle),
                        CommonComponents.EMPTY,
                        Component.literal("old2"),
                        CommonComponents.EMPTY
                },
                DyeColor.BLACK,
                false
        );
        assertTrue(VerifiedSignUpdateExecutor.hasEditablePlainText(styledPlain, false));
        assertTrue(VerifiedSignUpdateExecutor.alreadyMatches(styledPlain, List.of("old0", "", "old2", ""), false));
        assertFalse(VerifiedSignUpdateExecutor.alreadyMatches(styledPlain, List.of("new0", "", "old2", ""), false));

        SignText nonPlain = styledPlain.setMessage(1, Component.translatable("block.minecraft.stone"));
        assertFalse(VerifiedSignUpdateExecutor.hasEditablePlainText(nonPlain, false));

        SignText updated = VerifiedSignUpdateExecutor.applyLines(
                styledPlain,
                List.of(
                        FilteredText.passThrough("第一行"),
                        FilteredText.passThrough("Line 2"),
                        FilteredText.passThrough(""),
                        FilteredText.passThrough("Line 4")
                ),
                false
        );
        assertEquals("第一行", updated.getMessage(0, false).getString());
        assertEquals(redStyle, updated.getMessage(0, false).getStyle());
        assertEquals("Line 2", updated.getMessage(1, false).getString());
        assertEquals("", updated.getMessage(2, false).getString());
        assertEquals("Line 4", updated.getMessage(3, false).getString());
    }

    @Test
    void verifiesCandleCakeCatalogAndCakePlacementSanitization() {
        int candleCakeCount = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block instanceof CandleCakeBlock) {
                candleCakeCount++;
                String blockId = BuiltInRegistries.BLOCK.getKey(block).toString();
                String candleItemId = CandleCakeCatalog.getCandleItemId(blockId).orElseThrow();
                Item candleItem = ServerWireConverter.resolveItem(candleItemId).orElseThrow();
                assertTrue(Block.byItem(candleItem) instanceof CandleBlock);
            }
        }
        assertEquals(17, candleCakeCount);

        assertTrue(BlockStateSanitizer.isValidItemForBlock(Items.CAKE, Blocks.CAKE));
        var cakeSanitize = BlockStateSanitizer.sanitizeForPlacement(null, null, Blocks.CAKE.defaultBlockState());
        assertTrue(cakeSanitize.valid());
        assertEquals(0, cakeSanitize.sanitizedState().getValue(CakeBlock.BITES));
    }

    @Test
    void verifiesAllPottedFlowerPotBlocksAndFlowerPotSanitization() {
        int pottedCount = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block instanceof FlowerPotBlock pot && pot.getPotted() != Blocks.AIR) {
                pottedCount++;
                assertEquals(Items.AIR, pot.asItem());
                Item pottedItem = pot.getPotted().asItem();
                assertTrue(pottedItem instanceof BlockItem);
                BlockItem blockItem = (BlockItem) pottedItem;
                assertEquals(pot.getPotted(), blockItem.getBlock());
                String itemId = BuiltInRegistries.ITEM.getKey(blockItem).toString();
                assertTrue(ServerWireConverter.resolveItem(itemId).isPresent());
                assertFalse(BlockStateSanitizer.isValidItemForBlock(blockItem, pot));
            }
        }
        assertTrue(pottedCount >= 38);

        assertTrue(BlockStateSanitizer.isValidItemForBlock(Items.FLOWER_POT, Blocks.FLOWER_POT));
        assertTrue(BlockStateSanitizer.sanitizeForPlacement(null, null, Blocks.FLOWER_POT.defaultBlockState()).valid());

        List<Block> nonFlowerPots = List.of(
                Blocks.POTTED_OAK_SAPLING,
                Blocks.POTTED_MANGROVE_PROPAGULE,
                Blocks.POTTED_FERN,
                Blocks.POTTED_RED_MUSHROOM,
                Blocks.POTTED_BROWN_MUSHROOM,
                Blocks.POTTED_DEAD_BUSH,
                Blocks.POTTED_CACTUS,
                Blocks.POTTED_BAMBOO,
                Blocks.POTTED_CRIMSON_FUNGUS,
                Blocks.POTTED_WARPED_FUNGUS,
                Blocks.POTTED_CRIMSON_ROOTS,
                Blocks.POTTED_WARPED_ROOTS,
                Blocks.POTTED_AZALEA,
                Blocks.POTTED_FLOWERING_AZALEA,
                Blocks.POTTED_OPEN_EYEBLOSSOM,
                Blocks.POTTED_CLOSED_EYEBLOSSOM
        );
        for (Block potBlock : nonFlowerPots) {
            assertTrue(potBlock instanceof FlowerPotBlock);
            FlowerPotBlock pot = (FlowerPotBlock) potBlock;
            assertTrue(pot.getPotted().asItem() instanceof BlockItem blockItem && blockItem.getBlock() == pot.getPotted());
        }
    }

    @Test
    void verifiesGivePlayerHeadCreationForNameAndTexture() {
        ItemStack namedHead = GivePlayerHeadExecutor.createPlayerHeadStack(PlayerHeadMode.PLAYER_NAME, "NCHacker")
                .orElseThrow();
        assertTrue(namedHead.is(Items.PLAYER_HEAD));
        ResolvableProfile namedProfile = namedHead.get(DataComponents.PROFILE);
        assertTrue(namedProfile != null);
        assertEquals(Optional.of("NCHacker"), namedProfile.name());
        Tag encodedNamed = ResolvableProfile.CODEC.encodeStart(NbtOps.INSTANCE, namedProfile).getOrThrow();
        assertTrue(encodedNamed instanceof CompoundTag namedTag && "NCHacker".equals(namedTag.getStringOr("name", "")));

        String sampleTexture = "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZDQyODhlOGIzZTgxNmRmZmYxZjMxYThmNDRjNzgwNTNiNmJlNGI5MmVmODY4OGI0NTNkM2U1NTk3ZmFmNjdmMiJ9fX0=";
        ItemStack texturedHead = GivePlayerHeadExecutor.createPlayerHeadStack(PlayerHeadMode.TEXTURE, sampleTexture)
                .orElseThrow();
        assertTrue(texturedHead.is(Items.PLAYER_HEAD));
        ResolvableProfile textureProfile = texturedHead.get(DataComponents.PROFILE);
        assertTrue(textureProfile != null);
        assertEquals(Optional.empty(), textureProfile.name());
        var props = textureProfile.partialProfile().properties().get("textures");
        assertEquals(1, props.size());
        assertEquals(sampleTexture, props.iterator().next().value());
        Tag encodedTexture = ResolvableProfile.CODEC.encodeStart(NbtOps.INSTANCE, textureProfile).getOrThrow();
        assertTrue(encodedTexture instanceof CompoundTag texTag);
        CompoundTag texCompound = (CompoundTag) encodedTexture;
        assertFalse(texCompound.contains("name"));
        assertFalse(texCompound.contains("id"));
        assertTrue(texCompound.getList("properties").isPresent());
        assertEquals(sampleTexture, texCompound.getListOrEmpty("properties").getCompoundOrEmpty(0).getStringOr("value", ""));

        assertTrue(GivePlayerHeadExecutor.createPlayerHeadStack(PlayerHeadMode.PLAYER_NAME, "Invalid Name").isEmpty());
        assertTrue(GivePlayerHeadExecutor.createPlayerHeadStack(PlayerHeadMode.TEXTURE, "not-valid-base64!").isEmpty());
    }

    @Test
    void verifiesCreativePickItemStackCreationAndValidation() {
        var stoneRes = CreativePickItemExecutor.createCreativeStack("minecraft:stone", 1, null, false, null);
        assertEquals(CreativePickItemStatus.SUCCESS, stoneRes.status());
        assertTrue(stoneRes.stack() != null && stoneRes.stack().is(Items.STONE) && stoneRes.stack().getCount() == 1);

        var bucketClamped = CreativePickItemExecutor.createCreativeStack("minecraft:water_bucket", 64, null, false, null);
        assertEquals(CreativePickItemStatus.SUCCESS, bucketClamped.status());
        assertTrue(bucketClamped.stack() != null && bucketClamped.stack().is(Items.WATER_BUCKET) && bucketClamped.stack().getCount() == 1);

        var pearlClamped = CreativePickItemExecutor.createCreativeStack("minecraft:ender_pearl", 64, null, false, null);
        assertEquals(CreativePickItemStatus.SUCCESS, pearlClamped.status());
        assertTrue(pearlClamped.stack() != null && pearlClamped.stack().is(Items.ENDER_PEARL) && pearlClamped.stack().getCount() == 16);

        var shulkerRes = CreativePickItemExecutor.createCreativeStack("minecraft:shulker_box", 1, null, false, null);
        assertEquals(CreativePickItemStatus.SUCCESS, shulkerRes.status());
        assertTrue(shulkerRes.stack() != null && shulkerRes.stack().is(Items.SHULKER_BOX));
        WireItemStack shulkerWire = ServerWireConverter.toWireItemStack(shulkerRes.stack(), true);
        assertTrue(shulkerWire.isContainerEmpty());

        var waterBottleRes = CreativePickItemExecutor.createCreativeStack("minecraft:potion", 1, "minecraft:water", false, null);
        assertEquals(CreativePickItemStatus.SUCCESS, waterBottleRes.status());
        assertTrue(waterBottleRes.stack() != null && waterBottleRes.stack().is(Items.POTION));
        WireItemStack bottleWire = ServerWireConverter.toWireItemStack(waterBottleRes.stack(), true);
        assertEquals("minecraft:water", bottleWire.potionId());

        assertEquals(CreativePickItemStatus.NO_PERMISSION,
                CreativePickItemExecutor.createCreativeStack("minecraft:command_block", 1, null, false, null).status());
        assertEquals(CreativePickItemStatus.SUCCESS,
                CreativePickItemExecutor.createCreativeStack("minecraft:command_block", 1, null, true, null).status());

        assertEquals(CreativePickItemStatus.UNKNOWN_ITEM,
                CreativePickItemExecutor.createCreativeStack("minecraft:air", 1, null, true, null).status());
        assertEquals(CreativePickItemStatus.UNKNOWN_ITEM,
                CreativePickItemExecutor.createCreativeStack("minecraft:nonexistent_item", 1, null, true, null).status());
        assertEquals(CreativePickItemStatus.UNSUPPORTED_OPERATION,
                CreativePickItemExecutor.createCreativeStack("minecraft:potion", 1, "minecraft:nonexistent_potion", true, null).status());
    }

    @Test
    void verifiesCauldronPlacementSanitizationAndInteractSafety() {
        assertTrue(BlockStateSanitizer.isValidItemForBlock(Items.CAULDRON, Blocks.CAULDRON));
        assertTrue(BlockStateSanitizer.sanitizeForPlacement(null, null, Blocks.CAULDRON.defaultBlockState()).valid());

        assertFalse(BlockStateSanitizer.isValidItemForBlock(Items.CAULDRON, Blocks.WATER_CAULDRON));
        assertFalse(BlockStateSanitizer.isValidItemForBlock(Items.CAULDRON, Blocks.LAVA_CAULDRON));
        assertFalse(BlockStateSanitizer.isValidItemForBlock(Items.CAULDRON, Blocks.POWDER_SNOW_CAULDRON));

        ItemStack waterBucket = new ItemStack(Items.WATER_BUCKET);
        ItemStack lavaBucket = new ItemStack(Items.LAVA_BUCKET);
        for (Block cauldronBlock : List.of(
                Blocks.CAULDRON,
                Blocks.WATER_CAULDRON,
                Blocks.LAVA_CAULDRON,
                Blocks.POWDER_SNOW_CAULDRON
        )) {
            BlockState cauldronState = cauldronBlock.defaultBlockState();
            assertFalse(VerifiedInteractExecutor.shouldAllowBucketEmptyFallback(cauldronState, waterBucket));
            assertFalse(VerifiedInteractExecutor.shouldAllowBucketEmptyFallback(cauldronState, lavaBucket));
        }

        assertTrue(VerifiedInteractExecutor.shouldAllowBucketEmptyFallback(Blocks.AIR.defaultBlockState(), waterBucket));
        assertTrue(VerifiedInteractExecutor.shouldAllowBucketEmptyFallback(Blocks.AIR.defaultBlockState(), lavaBucket));

        BlockState waterLevel1 = Blocks.WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 1);
        BlockState waterLevel2 = Blocks.WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 2);
        assertTrue(VerifiedInteractExecutor.matchesExpectedBlockState(waterLevel1, waterLevel1));
        assertFalse(VerifiedInteractExecutor.matchesExpectedBlockState(waterLevel2, waterLevel1));
    }

    @Test
    void verifiesInstantBreakThresholdMatchesVanillaPacketRule() {
        assertEquals(0.7F, PrinterConstants.INSTANT_BREAK_DESTROY_PROGRESS_THRESHOLD);

        assertTrue(VerifiedInstantBreakExecutor.isInstantBreakable(true, -1.0F, 0.0F));
        assertFalse(VerifiedInstantBreakExecutor.isInstantBreakable(false, -1.0F, 1.0F));
        assertFalse(VerifiedInstantBreakExecutor.isInstantBreakable(false, 1.5F, 0.0F));
        assertFalse(VerifiedInstantBreakExecutor.isInstantBreakable(false, 1.5F, 0.6999F));
        assertFalse(VerifiedInstantBreakExecutor.isInstantBreakable(false, 1.5F, Float.NaN));

        assertTrue(VerifiedInstantBreakExecutor.isInstantBreakable(false, 1.5F, 0.7F));
        assertTrue(VerifiedInstantBreakExecutor.isInstantBreakable(false, 1.5F, 32.0F / 1.5F / 30.0F));
        assertTrue(VerifiedInstantBreakExecutor.isInstantBreakable(false, 1.5F, 34.0F / 1.5F / 30.0F));
        assertTrue(VerifiedInstantBreakExecutor.isInstantBreakable(false, 1.5F, 35.0F / 1.5F / 30.0F));
        assertTrue(VerifiedInstantBreakExecutor.isInstantBreakable(false, 0.5F, 1.0F));
        assertTrue(VerifiedInstantBreakExecutor.isInstantBreakable(false, 0.0F, Float.POSITIVE_INFINITY));

        assertEquals(1.5F, Blocks.PISTON.defaultDestroyTime());
        assertEquals(1.5F, Blocks.STONE.defaultDestroyTime());
        assertEquals(0.5F, Blocks.ICE.defaultDestroyTime());
        assertEquals(-1.0F, Blocks.BEDROCK.defaultDestroyTime());

        assertNotEquals(0, PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT);
        WireBlockPos pos = new WireBlockPos(0, 64, 0);
        WireBlockState stone = WireBlockState.of("minecraft:stone");
        assertFalse(new VerifiedInstantBreakC2S(1, (byte) 0, pos, WireDirection.UP, stone, (byte) 0).switchSelectedSlot());
        assertTrue(new VerifiedInstantBreakC2S(
                2, (byte) 0, pos, WireDirection.UP, stone, PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
        ).switchSelectedSlot());
    }

    @Test
    void verifiesSlotMergeSemanticsAndRestrictions() {
        // Full merge A(10) -> B(20)
        var fullMerge = SlotMergeExecutor.computeMerge(new ItemStack(Items.STONE, 10), new ItemStack(Items.STONE, 20), false);
        assertEquals(MergeStatus.SUCCESS, fullMerge.status());
        assertTrue(fullMerge.afterA().isEmpty());
        assertEquals(30, fullMerge.afterB().getCount());

        // Partial overflow merge A(30) -> B(50)
        var partialMerge = SlotMergeExecutor.computeMerge(new ItemStack(Items.STONE, 30), new ItemStack(Items.STONE, 50), false);
        assertEquals(MergeStatus.SUCCESS, partialMerge.status());
        assertEquals(16, partialMerge.afterA().getCount());
        assertEquals(64, partialMerge.afterB().getCount());

        // 16-stackable merge
        var pearlMerge = SlotMergeExecutor.computeMerge(new ItemStack(Items.ENDER_PEARL, 10), new ItemStack(Items.ENDER_PEARL, 12), true);
        assertEquals(MergeStatus.SUCCESS, pearlMerge.status());
        assertEquals(6, pearlMerge.afterA().getCount());
        assertEquals(16, pearlMerge.afterB().getCount());

        // Move into empty B
        var moveToEmpty = SlotMergeExecutor.computeMerge(new ItemStack(Items.OAK_PLANKS, 15), ItemStack.EMPTY, true);
        assertEquals(MergeStatus.SUCCESS, moveToEmpty.status());
        assertTrue(moveToEmpty.afterA().isEmpty());
        assertEquals(15, moveToEmpty.afterB().getCount());
        assertTrue(moveToEmpty.afterB().is(Items.OAK_PLANKS));

        // Empty A -> non-empty B or empty B => NO_OP
        assertEquals(MergeStatus.NO_OP, SlotMergeExecutor.computeMerge(ItemStack.EMPTY, new ItemStack(Items.STONE, 5), false).status());
        assertEquals(MergeStatus.NO_OP, SlotMergeExecutor.computeMerge(ItemStack.EMPTY, ItemStack.EMPTY, false).status());

        // Different items => INCOMPATIBLE_ITEMS
        assertEquals(
                MergeStatus.INCOMPATIBLE_ITEMS,
                SlotMergeExecutor.computeMerge(new ItemStack(Items.STONE, 5), new ItemStack(Items.GRANITE, 5), false).status()
        );

        // Different components (CUSTOM_NAME) => INCOMPATIBLE_ITEMS
        ItemStack namedA = new ItemStack(Items.STONE, 5);
        namedA.set(DataComponents.CUSTOM_NAME, Component.literal("Alpha"));
        ItemStack namedB = new ItemStack(Items.STONE, 5);
        namedB.set(DataComponents.CUSTOM_NAME, Component.literal("Beta"));
        assertEquals(MergeStatus.INCOMPATIBLE_ITEMS, SlotMergeExecutor.computeMerge(namedA, namedB, false).status());

        // Full target & unstackable tool => TARGET_FULL
        assertEquals(
                MergeStatus.TARGET_FULL,
                SlotMergeExecutor.computeMerge(new ItemStack(Items.STONE, 5), new ItemStack(Items.STONE, 64), false).status()
        );
        assertEquals(
                MergeStatus.TARGET_FULL,
                SlotMergeExecutor.computeMerge(new ItemStack(Items.DIAMOND_PICKAXE, 1), new ItemStack(Items.DIAMOND_PICKAXE, 1), false).status()
        );

        // Shulker box into shulker slot => NESTED_SHULKER_FORBIDDEN
        assertEquals(
                MergeStatus.NESTED_SHULKER_FORBIDDEN,
                SlotMergeExecutor.computeMerge(new ItemStack(Items.SHULKER_BOX, 1), ItemStack.EMPTY, true).status()
        );
    }
}
