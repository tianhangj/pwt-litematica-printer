package pwt.litematica.printer.client.network;

import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.client.state.ClientWireConverter;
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
    private volatile boolean hasUnsupportedBlocks;
    private volatile boolean hasUnsupportedItems;

    public void reset() {
        unsupportedBlocks.clear();
        unsupportedItems.clear();
        runtimeUnsupportedBlockIds.clear();
        runtimeUnsupportedItemIds.clear();
        hasUnsupportedBlocks = false;
        hasUnsupportedItems = false;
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

        hasUnsupportedBlocks = !unsupportedBlocks.isEmpty();
        hasUnsupportedItems = !unsupportedItems.isEmpty();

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
        if (!hasUnsupportedBlocks) {
            return true;
        }
        if (unsupportedBlocks.contains(block)) {
            return false;
        }
        if (runtimeUnsupportedBlockIds.isEmpty()) {
            return true;
        }
        return !runtimeUnsupportedBlockIds.contains(ClientWireConverter.getBlockId(block));
    }

    public boolean isItemSupported(Item item) {
        if (!hasUnsupportedItems) {
            return true;
        }
        if (unsupportedItems.contains(item)) {
            return false;
        }
        if (runtimeUnsupportedItemIds.isEmpty()) {
            return true;
        }
        return !runtimeUnsupportedItemIds.contains(ClientWireConverter.getItemId(item));
    }

    public boolean isBlockSupportedById(String blockId) {
        if (blockId == null || blockId.isEmpty()) {
            return false;
        }
        if (!hasUnsupportedBlocks) {
            return true;
        }
        if (!runtimeUnsupportedBlockIds.isEmpty() && runtimeUnsupportedBlockIds.contains(blockId)) {
            return false;
        }
        Block block = ClientWireConverter.resolveBlockOrNull(blockId);
        return block == null || !unsupportedBlocks.contains(block);
    }

    public boolean isItemSupportedById(String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return false;
        }
        if (!hasUnsupportedItems) {
            return true;
        }
        if (!runtimeUnsupportedItemIds.isEmpty() && runtimeUnsupportedItemIds.contains(itemId)) {
            return false;
        }
        Item item = ClientWireConverter.resolveItemOrNull(itemId);
        return item == null || !unsupportedItems.contains(item);
    }

    public void markRuntimeUnsupportedBlock(String blockId) {
        if (blockId != null && !blockId.isEmpty()) {
            runtimeUnsupportedBlockIds.add(blockId);
            Block block = ClientWireConverter.resolveBlockOrNull(blockId);
            if (block != null) {
                unsupportedBlocks.add(block);
            }
            hasUnsupportedBlocks = true;
        }
    }

    public void markRuntimeUnsupportedItem(String itemId) {
        if (itemId != null && !itemId.isEmpty()) {
            runtimeUnsupportedItemIds.add(itemId);
            Item item = ClientWireConverter.resolveItemOrNull(itemId);
            if (item != null) {
                unsupportedItems.add(item);
            }
            hasUnsupportedItems = true;
        }
    }

    public int unsupportedBlockCount() {
        return unsupportedBlocks.size() + countUnresolvedIds(runtimeUnsupportedBlockIds, true);
    }

    public int unsupportedItemCount() {
        return unsupportedItems.size() + countUnresolvedIds(runtimeUnsupportedItemIds, false);
    }

    private int countUnresolvedIds(Set<String> ids, boolean isBlock) {
        if (ids.isEmpty()) {
            return 0;
        }
        int extra = 0;
        for (String id : ids) {
            if (isBlock) {
                if (ClientWireConverter.resolveBlockOrNull(id) == null) {
                    extra++;
                }
            } else if (ClientWireConverter.resolveItemOrNull(id) == null) {
                extra++;
            }
        }
        return extra;
    }
}
