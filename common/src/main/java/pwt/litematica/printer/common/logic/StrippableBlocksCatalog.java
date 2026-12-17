package pwt.litematica.printer.common.logic;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Data-driven-safe vanilla 26.1.2 catalog for axe-strippable logs/woods/stems/hyphae/bamboo,
 * shovel-flattenable dirt-path blocks, and hoe-tillable farmland blocks.
 * Avoids importing {@code AxeItem}, {@code ShovelItem}, or {@code HoeItem}, which were removed in Minecraft 26.3.
 */
public final class StrippableBlocksCatalog {
    private static final Map<String, String> STRIPPABLES = Map.ofEntries(
            Map.entry("minecraft:oak_wood", "minecraft:stripped_oak_wood"),
            Map.entry("minecraft:oak_log", "minecraft:stripped_oak_log"),
            Map.entry("minecraft:dark_oak_wood", "minecraft:stripped_dark_oak_wood"),
            Map.entry("minecraft:dark_oak_log", "minecraft:stripped_dark_oak_log"),
            Map.entry("minecraft:pale_oak_wood", "minecraft:stripped_pale_oak_wood"),
            Map.entry("minecraft:pale_oak_log", "minecraft:stripped_pale_oak_log"),
            Map.entry("minecraft:acacia_wood", "minecraft:stripped_acacia_wood"),
            Map.entry("minecraft:acacia_log", "minecraft:stripped_acacia_log"),
            Map.entry("minecraft:cherry_wood", "minecraft:stripped_cherry_wood"),
            Map.entry("minecraft:cherry_log", "minecraft:stripped_cherry_log"),
            Map.entry("minecraft:birch_wood", "minecraft:stripped_birch_wood"),
            Map.entry("minecraft:birch_log", "minecraft:stripped_birch_log"),
            Map.entry("minecraft:jungle_wood", "minecraft:stripped_jungle_wood"),
            Map.entry("minecraft:jungle_log", "minecraft:stripped_jungle_log"),
            Map.entry("minecraft:spruce_wood", "minecraft:stripped_spruce_wood"),
            Map.entry("minecraft:spruce_log", "minecraft:stripped_spruce_log"),
            Map.entry("minecraft:warped_stem", "minecraft:stripped_warped_stem"),
            Map.entry("minecraft:warped_hyphae", "minecraft:stripped_warped_hyphae"),
            Map.entry("minecraft:crimson_stem", "minecraft:stripped_crimson_stem"),
            Map.entry("minecraft:crimson_hyphae", "minecraft:stripped_crimson_hyphae"),
            Map.entry("minecraft:mangrove_wood", "minecraft:stripped_mangrove_wood"),
            Map.entry("minecraft:mangrove_log", "minecraft:stripped_mangrove_log"),
            Map.entry("minecraft:bamboo_block", "minecraft:stripped_bamboo_block")
    );

    private static final Map<String, String> UNSTRIPPABLES;

    static {
        Map<String, String> reverse = new HashMap<>(STRIPPABLES.size() * 2);
        for (Map.Entry<String, String> entry : STRIPPABLES.entrySet()) {
            reverse.put(entry.getValue(), entry.getKey());
        }
        UNSTRIPPABLES = Collections.unmodifiableMap(reverse);
    }

    private static final Set<String> FLATTENABLE_TO_DIRT_PATH = Set.of(
            "minecraft:grass_block",
            "minecraft:dirt",
            "minecraft:podzol",
            "minecraft:coarse_dirt",
            "minecraft:mycelium",
            "minecraft:rooted_dirt"
    );

    private static final Set<String> TILLABLE_TO_FARMLAND = Set.of(
            "minecraft:grass_block",
            "minecraft:dirt",
            "minecraft:dirt_path",
            "minecraft:coarse_dirt",
            "minecraft:rooted_dirt"
    );

    private StrippableBlocksCatalog() {
    }

    public static Optional<String> getStrippedBlockId(String unstrippedBlockId) {
        if (unstrippedBlockId == null || unstrippedBlockId.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(STRIPPABLES.get(unstrippedBlockId));
    }

    public static Optional<String> getUnstrippedBlockId(String strippedBlockId) {
        if (strippedBlockId == null || strippedBlockId.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(UNSTRIPPABLES.get(strippedBlockId));
    }

    public static boolean isStrippablePair(String currentBlockId, String targetBlockId) {
        if (currentBlockId == null || targetBlockId == null) {
            return false;
        }
        String known = STRIPPABLES.get(currentBlockId);
        if (known != null) {
            return known.equals(targetBlockId);
        }
        // Fallback for modded/future data-driven variants with standard stripped_ prefix naming.
        int colon = currentBlockId.indexOf(':');
        if (colon > 0 && colon + 1 < currentBlockId.length()) {
            String ns = currentBlockId.substring(0, colon);
            String path = currentBlockId.substring(colon + 1);
            return targetBlockId.equals(ns + ":stripped_" + path);
        }
        return false;
    }

    public static boolean isFlattenableToPath(String blockId) {
        return blockId != null && FLATTENABLE_TO_DIRT_PATH.contains(blockId);
    }

    public static boolean isTillableToFarmland(String blockId) {
        return blockId != null && TILLABLE_TO_FARMLAND.contains(blockId);
    }

    public static Map<String, String> allStrippables() {
        return STRIPPABLES;
    }
}
