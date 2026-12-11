package pwt.litematica.printer.common.compat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Offline registry catalog of vanilla Minecraft 26.1.2 block and item paths.
 * Used by higher-version clients (26.2 / 26.3) to pre-annotate blocks and items
 * that do not exist on a 26.1.2 companion server.
 */
public final class Vanilla2612Catalog {
    private static final String MINECRAFT_PREFIX = "minecraft:";
    private static final String BLOCKS_RESOURCE = "/pwt_litematica_printer/vanilla_26_1_2_blocks.txt";
    private static final String ITEMS_RESOURCE = "/pwt_litematica_printer/vanilla_26_1_2_items.txt";

    private static final Set<String> VANILLA_BLOCK_PATHS = loadPathSet(BLOCKS_RESOURCE);
    private static final Set<String> VANILLA_ITEM_PATHS = loadPathSet(ITEMS_RESOURCE);

    private Vanilla2612Catalog() {
    }

    public static int blockCount() {
        return VANILLA_BLOCK_PATHS.size();
    }

    public static int itemCount() {
        return VANILLA_ITEM_PATHS.size();
    }

    public static boolean isVanilla2612Block(String blockId) {
        if (blockId == null || blockId.isEmpty()) {
            return false;
        }
        if (!blockId.startsWith(MINECRAFT_PREFIX)) {
            return true;
        }
        return VANILLA_BLOCK_PATHS.contains(blockId.substring(MINECRAFT_PREFIX.length()));
    }

    public static boolean isVanilla2612Item(String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return false;
        }
        if (!itemId.startsWith(MINECRAFT_PREFIX)) {
            return true;
        }
        return VANILLA_ITEM_PATHS.contains(itemId.substring(MINECRAFT_PREFIX.length()));
    }

    private static Set<String> loadPathSet(String resourcePath) {
        InputStream stream = Vanilla2612Catalog.class.getResourceAsStream(resourcePath);
        if (stream == null) {
            throw new IllegalStateException("Missing Vanilla2612Catalog resource: " + resourcePath);
        }
        Set<String> paths = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    paths.add(trimmed);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read Vanilla2612Catalog resource: " + resourcePath, e);
        }
        return Collections.unmodifiableSet(paths);
    }
}
