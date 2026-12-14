package pwt.litematica.printer.common;

import org.junit.jupiter.api.Test;
import pwt.litematica.printer.common.logic.CandleCakeCatalog;
import pwt.litematica.printer.common.logic.FloatingCandleColumnPolicy;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.logic.StrippableBlocksCatalog;
import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase4And5LogicTest {
    @Test
    void scanBoxNormalizesCornersAndIntersects() {
        ScanBox a = ScanBox.fromCorners(10, 20, 30, 0, 5, 10);
        assertEquals(0, a.minX());
        assertEquals(10, a.maxX());
        assertEquals(5, a.minY());
        assertEquals(20, a.maxY());
        assertTrue(a.contains(5, 10, 20));
        assertFalse(a.contains(11, 10, 20));

        ScanBox b = new ScanBox(5, 10, 25, 15, 25, 35);
        ScanBox inter = a.intersect(b);
        assertNotNull(inter);
        assertEquals(new ScanBox(5, 10, 25, 10, 20, 30), inter);

        ScanBox disjoint = new ScanBox(100, 100, 100, 110, 110, 110);
        assertNull(a.intersect(disjoint));
    }

    @Test
    void scanBoxReachBoxAndTryCreateHandleOutOfBoundsYGracefully() {
        assertNull(ScanBox.tryCreate(-1064, 256, -254, -1051, 255, -241));
        assertEquals(
                new ScanBox(-10, 0, -10, 10, 255, 10),
                ScanBox.tryCreate(-10, 0, -10, 10, 255, 10)
        );

        // Nether roof crash case: eyeY above Nether maxY=255 so minY=256 > maxY=255
        assertNull(ScanBox.reachBox(-1057.97, 263.28, -247.59, 6.0, 0, 255));

        // Void below minY
        assertNull(ScanBox.reachBox(0.0, -80.0, 0.0, 4.5, -64, 319));

        // Edge-touching at maxY=255
        assertEquals(
                new ScanBox(-5, 255, -5, 5, 255, 5),
                ScanBox.reachBox(0.0, 260.0, 0.0, 5.0, 0, 255)
        );

        // Normal in-world case
        assertEquals(
                new ScanBox(-5, 59, -5, 6, 70, 6),
                ScanBox.reachBox(0.5, 64.6, 0.5, 4.5, -64, 319)
        );

        // Non-finite inputs
        assertNull(ScanBox.reachBox(Double.NaN, 64.0, 0.0, 4.5, -64, 319));
        assertNull(ScanBox.reachBox(0.0, Double.POSITIVE_INFINITY, 0.0, 4.5, -64, 319));
        assertNull(ScanBox.reachBox(0.0, 64.0, 0.0, Double.NaN, -64, 319));
    }

    @Test
    void floatingCandleColumnPolicyEnforcesTopDownAndSupportExceptions() {
        FloatingCandleColumnPolicy policy = new FloatingCandleColumnPolicy(List.of(
                new WireBlockPos(4, 70, 8),
                new WireBlockPos(4, 74, 8)
        ));

        // Top-down ordering: only y=74 is eligible in column (4, 8) until placed.
        assertTrue(policy.isHighestIncompleteCandleInColumn(4, 74, 8));
        assertFalse(policy.isHighestIncompleteCandleInColumn(4, 70, 8));

        // Blocks below y=74 are blocked if they cannot support y=74 directly (or are lower than 73).
        assertTrue(policy.isPlacementBlockedByFloatingCandle(4, 73, 8, false));
        assertTrue(policy.isPlacementBlockedByFloatingCandle(4, 72, 8, true));
        assertTrue(policy.isPlacementBlockedByFloatingCandle(4, 69, 8, true));

        // Direct supporting block immediately underneath highest incomplete candle is allowed.
        assertFalse(policy.isPlacementBlockedByFloatingCandle(4, 73, 8, true));

        // Blocks above highest incomplete candle or in other columns are unaffected.
        assertFalse(policy.isPlacementBlockedByFloatingCandle(4, 75, 8, false));
        assertFalse(policy.isPlacementBlockedByFloatingCandle(5, 73, 8, false));
    }

    @Test
    void strippableAndFlattenableCatalogCoversVanillaBlocksWithoutItemClasses() {
        assertEquals("minecraft:stripped_oak_log", StrippableBlocksCatalog.getStrippedBlockId("minecraft:oak_log").orElseThrow());
        assertEquals("minecraft:stripped_bamboo_block", StrippableBlocksCatalog.getStrippedBlockId("minecraft:bamboo_block").orElseThrow());
        assertTrue(StrippableBlocksCatalog.isStrippablePair("minecraft:crimson_stem", "minecraft:stripped_crimson_stem"));
        assertTrue(StrippableBlocksCatalog.isStrippablePair("custom:pine_log", "custom:stripped_pine_log"));
        assertFalse(StrippableBlocksCatalog.isStrippablePair("minecraft:oak_log", "minecraft:birch_log"));

        assertTrue(StrippableBlocksCatalog.isFlattenableToPath("minecraft:grass_block"));
        assertTrue(StrippableBlocksCatalog.isFlattenableToPath("minecraft:rooted_dirt"));
        assertFalse(StrippableBlocksCatalog.isFlattenableToPath("minecraft:stone"));

        assertTrue(StrippableBlocksCatalog.isTillableToFarmland("minecraft:grass_block"));
        assertTrue(StrippableBlocksCatalog.isTillableToFarmland("minecraft:dirt"));
        assertTrue(StrippableBlocksCatalog.isTillableToFarmland("minecraft:dirt_path"));
        assertTrue(StrippableBlocksCatalog.isTillableToFarmland("minecraft:coarse_dirt"));
        assertTrue(StrippableBlocksCatalog.isTillableToFarmland("minecraft:rooted_dirt"));
        assertFalse(StrippableBlocksCatalog.isTillableToFarmland("minecraft:podzol"));
        assertFalse(StrippableBlocksCatalog.isTillableToFarmland("minecraft:mycelium"));
        assertFalse(StrippableBlocksCatalog.isTillableToFarmland("minecraft:farmland"));
        assertFalse(StrippableBlocksCatalog.isTillableToFarmland("minecraft:stone"));
    }

    @Test
    void candleCakeCatalogMapsAllVanillaVariantsToCandleItems() {
        assertEquals(17, CandleCakeCatalog.allCandleCakes().size());
        assertEquals("minecraft:candle", CandleCakeCatalog.getCandleItemId("minecraft:candle_cake").orElseThrow());
        assertEquals("minecraft:white_candle", CandleCakeCatalog.getCandleItemId("minecraft:white_candle_cake").orElseThrow());
        assertEquals("minecraft:light_blue_candle", CandleCakeCatalog.getCandleItemId("minecraft:light_blue_candle_cake").orElseThrow());
        assertEquals("minecraft:black_candle", CandleCakeCatalog.getCandleItemId("minecraft:black_candle_cake").orElseThrow());
        assertEquals("custom:gold_candle", CandleCakeCatalog.getCandleItemId("custom:gold_candle_cake").orElseThrow());
        assertTrue(CandleCakeCatalog.isCandleCakeBlockId("minecraft:red_candle_cake"));
        assertFalse(CandleCakeCatalog.isCandleCakeBlockId("minecraft:cake"));
        assertFalse(CandleCakeCatalog.isCandleCakeBlockId("minecraft:candle"));
        assertFalse(CandleCakeCatalog.isCandleCakeBlockId("minecraft:stone"));
    }
}
