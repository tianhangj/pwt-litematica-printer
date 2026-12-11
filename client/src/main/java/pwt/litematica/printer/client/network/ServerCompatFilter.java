package pwt.litematica.printer.client.network;

import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.compat.Vanilla2612Catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pre-annotates blocks and items in higher-version clients (26.2 / 26.3) that do not exist
 * on the 26.1.2 companion server so schematic scans can skip them gracefully.
 */
public final class ServerCompatFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger(PrinterConstants.MOD_ID + "/compat");

    private final Set<Block> unsupportedBlocks = ConcurrentHashMap.newKeySet();
    private final Set<Item> unsupportedItems = ConcurrentHashMap.newKeySet();
    private final Set<String> runtimeUnsupportedBlockIds = ConcurrentHashMap.newKeySet();
    private final Set<String> runtimeUnsupportedItemIds = ConcurrentHashMap.newKeySet();

    public void reset() {
        unsupportedBlocks.clear();
        unsupportedItems.clear();
        runtimeUnsupportedBlockIds.clear();
        runtimeUnsupportedItemIds.clear();
    }

    public void rebuildForServer(String serverMcVersion, int serverDataVersion) {
        reset();
        int clientDataVersion = SharedConstants.getCurrentVersion().dataVersion().version();
        if (serverDataVersion > PrinterConstants.TARGET_SERVER_DATA_VERSION || clientDataVersion <= serverDataVersion) {
            LOGGER.info(
                    "Compatibility pre-filter: clientDataVersion={} <= serverDataVersion={} ({}), no vanilla block/item exclusion needed.",
                    clientDataVersion, serverDataVersion, serverMcVersion
            );
            return;
        }

        List<String> sampleBlocks = new ArrayList<>();
        for (Map.Entry<ResourceKey<Block>, Block> entry : BuiltInRegistries.BLOCK.entrySet()) {
            Identifier id = entry.getKey().identifier();
            if ("minecraft".equals(id.getNamespace()) && !Vanilla2612Catalog.isVanilla2612Block(id.toString())) {
                unsupportedBlocks.add(entry.getValue());
                if (sampleBlocks.size() < 10) {
                    sampleBlocks.add(id.toString());
                }
            }
        }

        List<String> sampleItems = new ArrayList<>();
        for (Map.Entry<ResourceKey<Item>, Item> entry : BuiltInRegistries.ITEM.entrySet()) {
            Identifier id = entry.getKey().identifier();
            if ("minecraft".equals(id.getNamespace()) && !Vanilla2612Catalog.isVanilla2612Item(id.toString())) {
                unsupportedItems.add(entry.getValue());
                if (sampleItems.size() < 10) {
                    sampleItems.add(id.toString());
                }
            }
        }

        LOGGER.info(
                "Compatibility pre-filter active for server {} (dataVersion={} vs client={}): unsupportedBlocks={} {}, unsupportedItems={} {}",
                serverMcVersion,
                serverDataVersion,
                clientDataVersion,
                unsupportedBlocks.size(),
                sampleBlocks,
                unsupportedItems.size(),
                sampleItems
        );
    }

    public boolean isBlockSupported(Block block) {
        if (unsupportedBlocks.contains(block)) {
            return false;
        }
        Identifier key = BuiltInRegistries.BLOCK.getKey(block);
        return key == null || !runtimeUnsupportedBlockIds.contains(key.toString());
    }

    public boolean isItemSupported(Item item) {
        if (unsupportedItems.contains(item)) {
            return false;
        }
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        return key == null || !runtimeUnsupportedItemIds.contains(key.toString());
    }

    public boolean isBlockSupportedById(String blockId) {
        if (blockId == null || blockId.isEmpty() || runtimeUnsupportedBlockIds.contains(blockId)) {
            return false;
        }
        Identifier id = Identifier.tryParse(blockId);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
            return true;
        }
        return !unsupportedBlocks.contains(BuiltInRegistries.BLOCK.getValue(id));
    }

    public boolean isItemSupportedById(String itemId) {
        if (itemId == null || itemId.isEmpty() || runtimeUnsupportedItemIds.contains(itemId)) {
            return false;
        }
        Identifier id = Identifier.tryParse(itemId);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return true;
        }
        return !unsupportedItems.contains(BuiltInRegistries.ITEM.getValue(id));
    }

    public void markRuntimeUnsupportedBlock(String blockId) {
        if (blockId != null && !blockId.isEmpty()) {
            runtimeUnsupportedBlockIds.add(blockId);
        }
    }

    public void markRuntimeUnsupportedItem(String itemId) {
        if (itemId != null && !itemId.isEmpty()) {
            runtimeUnsupportedItemIds.add(itemId);
        }
    }

    public int unsupportedBlockCount() {
        return unsupportedBlocks.size() + runtimeUnsupportedBlockIds.size();
    }

    public int unsupportedItemCount() {
        return unsupportedItems.size() + runtimeUnsupportedItemIds.size();
    }
}
