package pwt.litematica.printer.client.state;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Property;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Converts client Minecraft objects into version-agnostic wire models and
 * reconciles authoritative {@link WireItemStack} responses back onto client display stacks.
 */
public final class ClientWireConverter {
    private static final int MAX_CACHED_WIRE_STATES = 8192;

    private static final ConcurrentHashMap<Item, String> ITEM_ID_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<Block, String> BLOCK_ID_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<String, Item> ITEM_BY_ID_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<String, Block> BLOCK_BY_ID_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<BlockState, WireBlockState> WIRE_STATE_CACHE = new ConcurrentHashMap<>(512);

    private ClientWireConverter() {
    }

    public static WireBlockPos toWireBlockPos(BlockPos pos) {
        return new WireBlockPos(pos.getX(), pos.getY(), pos.getZ());
    }

    public static WireDirection toWireDirection(Direction dir) {
        return switch (dir) {
            case DOWN -> WireDirection.DOWN;
            case UP -> WireDirection.UP;
            case NORTH -> WireDirection.NORTH;
            case SOUTH -> WireDirection.SOUTH;
            case WEST -> WireDirection.WEST;
            case EAST -> WireDirection.EAST;
        };
    }

    public static WireHand toWireHand(InteractionHand hand) {
        return hand == InteractionHand.OFF_HAND ? WireHand.OFF_HAND : WireHand.MAIN_HAND;
    }

    public static String getItemId(Item item) {
        if (item == null) {
            return "minecraft:air";
        }
        String cached = ITEM_ID_CACHE.get(item);
        if (cached != null) {
            return cached;
        }
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        String id = key != null ? key.toString() : "minecraft:air";
        if (key != null) {
            ITEM_ID_CACHE.putIfAbsent(item, id);
            ITEM_BY_ID_CACHE.putIfAbsent(id, item);
        }
        return id;
    }

    public static String getBlockId(Block block) {
        if (block == null) {
            return "minecraft:air";
        }
        String cached = BLOCK_ID_CACHE.get(block);
        if (cached != null) {
            return cached;
        }
        Identifier key = BuiltInRegistries.BLOCK.getKey(block);
        String id = key != null ? key.toString() : "minecraft:air";
        if (key != null) {
            BLOCK_ID_CACHE.putIfAbsent(block, id);
            BLOCK_BY_ID_CACHE.putIfAbsent(id, block);
        }
        return id;
    }

    public static @Nullable Item resolveItemOrNull(@Nullable String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        Item cached = ITEM_BY_ID_CACHE.get(itemId);
        if (cached != null) {
            return cached;
        }
        Identifier id = Identifier.tryParse(itemId);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return null;
        }
        Item resolved = BuiltInRegistries.ITEM.getValue(id);
        if (resolved != null) {
            ITEM_BY_ID_CACHE.putIfAbsent(itemId, resolved);
            ITEM_ID_CACHE.putIfAbsent(resolved, id.toString());
        }
        return resolved;
    }

    public static @Nullable Block resolveBlockOrNull(@Nullable String blockId) {
        if (blockId == null || blockId.isEmpty()) {
            return null;
        }
        Block cached = BLOCK_BY_ID_CACHE.get(blockId);
        if (cached != null) {
            return cached;
        }
        Identifier id = Identifier.tryParse(blockId);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
            return null;
        }
        Block resolved = BuiltInRegistries.BLOCK.getValue(id);
        if (resolved != null) {
            BLOCK_BY_ID_CACHE.putIfAbsent(blockId, resolved);
            BLOCK_ID_CACHE.putIfAbsent(resolved, id.toString());
        }
        return resolved;
    }

    public static Optional<Item> resolveItem(String itemId) {
        return Optional.ofNullable(resolveItemOrNull(itemId));
    }

    public static Optional<Block> resolveBlock(String blockId) {
        return Optional.ofNullable(resolveBlockOrNull(blockId));
    }

    public static Optional<BlockState> resolveBlockState(WireBlockState wire) {
        if (wire == null) {
            return Optional.empty();
        }
        Block block = resolveBlockOrNull(wire.blockId());
        if (block == null) {
            return Optional.empty();
        }
        BlockState state = block.defaultBlockState();
        if (wire.nonDefaultProperties().isEmpty()) {
            return Optional.of(state);
        }
        StateDefinition<Block, BlockState> definition = block.getStateDefinition();
        for (Map.Entry<String, String> entry : wire.nonDefaultProperties().entrySet()) {
            Property<?> property = definition.getProperty(entry.getKey());
            if (property == null) {
                return Optional.empty();
            }
            BlockState updated = applyProperty(state, property, entry.getValue());
            if (updated == null) {
                return Optional.empty();
            }
            state = updated;
        }
        return Optional.of(state);
    }

    private static <T extends Comparable<T>> @Nullable BlockState applyProperty(
            BlockState state,
            Property<T> property,
            String rawValue
    ) {
        Optional<T> parsed = property.getValue(rawValue);
        return parsed.map(v -> state.setValue(property, v)).orElse(null);
    }

    public static WireBlockState toWireBlockState(BlockState state) {
        WireBlockState cached = WIRE_STATE_CACHE.get(state);
        if (cached != null) {
            return cached;
        }
        Block block = state.getBlock();
        String blockId = getBlockId(block);
        BlockState defaultState = block.defaultBlockState();
        WireBlockState result;
        if (state == defaultState) {
            result = WireBlockState.of(blockId);
        } else {
            Map<String, String> diff = null;
            for (Property<?> prop : state.getProperties()) {
                diff = encodePropertyDiff(state, defaultState, prop, diff);
            }
            result = diff == null ? WireBlockState.of(blockId) : new WireBlockState(blockId, diff);
        }
        if (WIRE_STATE_CACHE.size() < MAX_CACHED_WIRE_STATES) {
            WIRE_STATE_CACHE.putIfAbsent(state, result);
        }
        return result;
    }

    private static <T extends Comparable<T>> @Nullable Map<String, String> encodePropertyDiff(
            BlockState state,
            BlockState defaultState,
            Property<T> property,
            @Nullable Map<String, String> out
    ) {
        T current = state.getValue(property);
        T def = defaultState.getValue(property);
        if (!current.equals(def)) {
            Map<String, String> map = out != null ? out : new TreeMap<>();
            map.put(property.getName(), property.getName(current));
            return map;
        }
        return out;
    }

    public static boolean isShulkerBoxItem(ItemStack stack) {
        return !stack.isEmpty()
                && stack.getItem() instanceof BlockItem blockItem
                && blockItem.getBlock() instanceof ShulkerBoxBlock;
    }

    public static boolean isShulkerBoxItemId(String itemId) {
        Item item = resolveItemOrNull(itemId);
        return item instanceof BlockItem blockItem && blockItem.getBlock() instanceof ShulkerBoxBlock;
    }

    public static boolean canFitInsideShulker(WireItemStack stack) {
        if (stack == null || stack.empty()) {
            return true;
        }
        if (stack.containerItems() != null) {
            return false;
        }
        Item item = resolveItemOrNull(stack.itemId());
        if (item == null) {
            return true;
        }
        if (item instanceof BlockItem blockItem && blockItem.getBlock() instanceof ShulkerBoxBlock) {
            return false;
        }
        return item.canFitInsideContainerItems();
    }

    public static WireItemStack toWireItemStack(ItemStack stack, boolean includeContainer) {
        if (stack.isEmpty()) {
            return WireItemStack.EMPTY;
        }
        String itemId = getItemId(stack.getItem());
        int damage = stack.isDamageableItem() ? stack.getDamageValue() : 0;

        String potionId = null;
        PotionContents potionContents = stack.get(DataComponents.POTION_CONTENTS);
        if (potionContents != null) {
            potionId = potionContents.potion()
                    .flatMap(Holder::unwrapKey)
                    .map(key -> key.identifier().toString())
                    .orElse(null);
        }

        boolean hasLootOrBeData = stack.has(DataComponents.CONTAINER_LOOT);
        if (!hasLootOrBeData) {
            TypedEntityData<BlockEntityType<?>> beData = stack.get(DataComponents.BLOCK_ENTITY_DATA);
            if (beData != null) {
                CompoundTag tag = beData.copyTagWithoutId();
                hasLootOrBeData = tag.contains("LootTable") || !tag.getListOrEmpty("Items").isEmpty();
            }
        }

        List<WireItemStack> containerItems = null;
        if (includeContainer && isShulkerBoxItem(stack)) {
            ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
            NonNullList<ItemStack> raw = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
            if (contents != null) {
                contents.copyInto(raw);
            }
            containerItems = new ArrayList<>(PrinterConstants.SHULKER_SLOT_COUNT);
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                containerItems.add(toWireItemStack(raw.get(i), false));
            }
        }

        return new WireItemStack(false, itemId, stack.getCount(), damage, potionId, hasLootOrBeData, containerItems);
    }

    public static boolean matchesDisplayStack(ItemStack existing, WireItemStack wire) {
        if (wire.empty()) {
            return existing.isEmpty();
        }
        if (existing.isEmpty() || existing.getCount() != wire.count()) {
            return false;
        }
        Item expectedItem = resolveItemOrNull(wire.itemId());
        if (expectedItem == null || !existing.is(expectedItem)) {
            return false;
        }
        int existingDamage = existing.isDamageableItem() ? existing.getDamageValue() : 0;
        if (existingDamage != wire.damage()) {
            return false;
        }
        if (wire.potionId() != null) {
            PotionContents potionContents = existing.get(DataComponents.POTION_CONTENTS);
            String existingPotion = potionContents != null
                    ? potionContents.potion().flatMap(Holder::unwrapKey).map(k -> k.identifier().toString()).orElse(null)
                    : null;
            if (!Objects.equals(existingPotion, wire.potionId())) {
                return false;
            }
        }
        if (wire.containerItems() != null && isShulkerBoxItem(existing)) {
            ItemContainerContents existingContents = existing.get(DataComponents.CONTAINER);
            List<WireItemStack> expectedInner = wire.containerItems();
            if (existingContents == null || existingContents.equals(ItemContainerContents.EMPTY)) {
                for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                    if (!expectedInner.get(i).empty()) {
                        return false;
                    }
                }
                return true;
            }
            NonNullList<ItemStack> inner = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
            existingContents.copyInto(inner);
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                if (!matchesDisplayStack(inner.get(i), expectedInner.get(i))) {
                    return false;
                }
            }
        }
        return true;
    }

    public static ItemStack toClientDisplayStack(ItemStack existingDisplay, WireItemStack wire) {
        if (wire.empty()) {
            return ItemStack.EMPTY;
        }
        Item item = resolveItemOrNull(wire.itemId());
        if (item == null) {
            return ItemStack.EMPTY;
        }
        ItemStack out;
        if (!existingDisplay.isEmpty() && existingDisplay.is(item)) {
            out = existingDisplay.copy();
            out.setCount(wire.count());
        } else if (wire.potionId() != null) {
            Identifier potKey = Identifier.tryParse(wire.potionId());
            Optional<Holder.Reference<Potion>> potionOpt = potKey != null
                    ? BuiltInRegistries.POTION.get(potKey)
                    : Optional.empty();
            if (potionOpt.isPresent()) {
                out = PotionContents.createItemStack(item, potionOpt.get());
                out.setCount(wire.count());
            } else {
                out = new ItemStack(item, wire.count());
            }
        } else {
            out = new ItemStack(item, wire.count());
        }
        if (out.isDamageableItem()) {
            out.setDamageValue(wire.damage());
        }
        if (wire.containerItems() != null && isShulkerBoxItem(out)) {
            NonNullList<ItemStack> existingInner = null;
            if (!existingDisplay.isEmpty() && existingDisplay.is(item)) {
                ItemContainerContents existingContents = existingDisplay.get(DataComponents.CONTAINER);
                if (existingContents != null) {
                    existingInner = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
                    existingContents.copyInto(existingInner);
                }
            }
            NonNullList<ItemStack> inner = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                WireItemStack wireInner = wire.containerItems().get(i);
                ItemStack prevInner = existingInner != null ? existingInner.get(i) : ItemStack.EMPTY;
                inner.set(i, toClientDisplayStack(prevInner, wireInner));
            }
            out.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(inner));
        }
        return out;
    }

    public static int menuSlotToInventoryOuterSlot(int menuSlot) {
        if (menuSlot >= InventoryMenu.INV_SLOT_START && menuSlot < InventoryMenu.INV_SLOT_END) {
            return menuSlot;
        }
        if (menuSlot >= InventoryMenu.USE_ROW_SLOT_START && menuSlot < InventoryMenu.USE_ROW_SLOT_END) {
            return menuSlot - InventoryMenu.USE_ROW_SLOT_START;
        }
        if (menuSlot == InventoryMenu.SHIELD_SLOT) {
            return Inventory.SLOT_OFFHAND;
        }
        return -1;
    }
}
