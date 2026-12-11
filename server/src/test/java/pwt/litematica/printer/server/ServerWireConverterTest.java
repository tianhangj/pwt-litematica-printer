package pwt.litematica.printer.server;

import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.SeededContainerLoot;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.storage.loot.LootTable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.compat.Vanilla2612Catalog;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ActionRateLimiter;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerWireConverterTest {
    @BeforeAll
    static void bootstrapRegistry() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                .build(VanillaRegistries.createLookup())
                .forEach(DataComponentInitializers.PendingComponents::apply);
    }

    @Test
    void roundTripsWireBlockStateAndRejectsUnknownOrInvalidStates() {
        BlockState oakStairs = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.EAST)
                .setValue(StairBlock.HALF, Half.TOP);
        WireBlockState wireStairs = ServerWireConverter.toWireBlockState(oakStairs);
        assertEquals("minecraft:oak_stairs", wireStairs.blockId());
        assertEquals("east", wireStairs.nonDefaultProperties().get("facing"));
        assertEquals("top", wireStairs.nonDefaultProperties().get("half"));

        var resolved = ServerWireConverter.resolveBlockState(wireStairs);
        var ok = assertInstanceOf(ServerWireConverter.BlockStateResolution.Resolved.class, resolved);
        assertEquals(oakStairs, ok.state());

        WireBlockState defaultStone = ServerWireConverter.toWireBlockState(Blocks.STONE.defaultBlockState());
        assertTrue(defaultStone.nonDefaultProperties().isEmpty());

        var unknown = ServerWireConverter.resolveBlockState(WireBlockState.of("minecraft:nonexistent_26_3_block"));
        assertInstanceOf(ServerWireConverter.BlockStateResolution.UnknownBlock.class, unknown);
        assertTrue(ServerWireConverter.resolveBlock("minecraft:nonexistent_26_3_block").isEmpty());

        var invalidProp = ServerWireConverter.resolveBlockState(
                new WireBlockState("minecraft:oak_stairs", Map.of("no_such_prop", "true"))
        );
        assertInstanceOf(ServerWireConverter.BlockStateResolution.InvalidState.class, invalidProp);

        var invalidValue = ServerWireConverter.resolveBlockState(
                new WireBlockState("minecraft:oak_stairs", Map.of("facing", "invalid_dir"))
        );
        assertInstanceOf(ServerWireConverter.BlockStateResolution.InvalidState.class, invalidValue);
    }

    @Test
    void convertsItemStacksAndDetectsLootAndContainers() {
        assertEquals(WireItemStack.EMPTY, ServerWireConverter.toWireItemStack(ItemStack.EMPTY, true));

        ItemStack damagedPick = new ItemStack(Items.DIAMOND_PICKAXE);
        damagedPick.setDamageValue(12);
        WireItemStack wirePick = ServerWireConverter.toWireItemStack(damagedPick, false);
        assertEquals("minecraft:diamond_pickaxe", wirePick.itemId());
        assertEquals(12, wirePick.damage());

        ItemStack waterBottle = PotionContents.createItemStack(Items.POTION, Potions.WATER);
        WireItemStack wirePotion = ServerWireConverter.toWireItemStack(waterBottle, false);
        assertEquals("minecraft:potion", wirePotion.itemId());
        assertEquals("minecraft:water", wirePotion.potionId());

        ItemStack emptyBox = new ItemStack(Items.SHULKER_BOX);
        WireItemStack wireEmptyBox = ServerWireConverter.toWireItemStack(emptyBox, true);
        assertTrue(wireEmptyBox.isContainerEmpty());

        ItemStack loadedBox = new ItemStack(Items.SHULKER_BOX);
        loadedBox.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.STONE, 16))));
        WireItemStack wireLoadedBox = ServerWireConverter.toWireItemStack(loadedBox, true);
        assertFalse(wireLoadedBox.isContainerEmpty());
        assertEquals("minecraft:stone", wireLoadedBox.containerItems().getFirst().itemId());
        assertEquals(16, wireLoadedBox.containerItems().getFirst().count());

        ItemStack lootBox = new ItemStack(Items.SHULKER_BOX);
        ResourceKey<LootTable> dummyLoot = ResourceKey.create(
                net.minecraft.core.registries.Registries.LOOT_TABLE,
                Identifier.fromNamespaceAndPath("minecraft", "chests/simple_dungeon")
        );
        lootBox.set(DataComponents.CONTAINER_LOOT, new SeededContainerLoot(dummyLoot, 0L));
        WireItemStack wireLootBox = ServerWireConverter.toWireItemStack(lootBox, true);
        assertTrue(wireLootBox.hasLootOrBeData());
        assertFalse(wireLootBox.isContainerEmpty());
    }

    @Test
    void rateLimiterEnforcesAndResetsPerTickBudget() {
        ActionRateLimiter limiter = new ActionRateLimiter();
        UUID player = UUID.randomUUID();
        assertTrue(limiter.tryConsume(player, 64, 128));
        assertTrue(limiter.tryConsume(player, 64, 128));
        assertFalse(limiter.tryConsume(player, 1, 128));
        limiter.resetTick();
        assertTrue(limiter.tryConsume(player, 64, 128));
    }

    @Test
    void vanilla2612CatalogMatchesAllNative2612BlocksAndItems() {
        for (Identifier key : BuiltInRegistries.BLOCK.keySet()) {
            assertTrue(Vanilla2612Catalog.isVanilla2612Block(key.toString()), "Missing block in catalog: " + key);
        }
        for (Identifier key : BuiltInRegistries.ITEM.keySet()) {
            assertTrue(Vanilla2612Catalog.isVanilla2612Item(key.toString()), "Missing item in catalog: " + key);
        }
        assertEquals(
                BuiltInRegistries.BLOCK.keySet().stream().filter(k -> "minecraft".equals(k.getNamespace())).count(),
                Vanilla2612Catalog.blockCount()
        );
        assertEquals(
                BuiltInRegistries.ITEM.keySet().stream().filter(k -> "minecraft".equals(k.getNamespace())).count(),
                Vanilla2612Catalog.itemCount()
        );
    }
}
