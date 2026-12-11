package pwt.litematica.printer.server.protocol;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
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
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.server.compat.PrinterShulkerInventoryBridge;
import pwt.litematica.printer.server.compat.QuickShulkerServerCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Converts between version-agnostic wire models and Minecraft 26.1.2 native objects.
 * Never uses numeric registry IDs or {@code DefaultedRegistry} fallbacks without checking {@code containsKey}.
 */
public final class ServerWireConverter {
    private ServerWireConverter() {
    }

    public sealed interface BlockStateResolution permits BlockStateResolution.Resolved,
            BlockStateResolution.UnknownBlock,
            BlockStateResolution.InvalidState {
        record Resolved(BlockState state) implements BlockStateResolution {
        }

        record UnknownBlock(String blockId) implements BlockStateResolution {
        }

        record InvalidState(String reason) implements BlockStateResolution {
        }
    }

    public static Optional<Block> resolveBlock(String blockId) {
        Identifier id = Identifier.tryParse(blockId);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
            return Optional.empty();
        }
        return BuiltInRegistries.BLOCK.getOptional(id);
    }

    public static Optional<Item> resolveItem(String itemId) {
        Identifier id = Identifier.tryParse(itemId);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return Optional.empty();
        }
        return BuiltInRegistries.ITEM.getOptional(id);
    }

    public static BlockStateResolution resolveBlockState(WireBlockState wire) {
        Optional<Block> blockOpt = resolveBlock(wire.blockId());
        if (blockOpt.isEmpty()) {
            return new BlockStateResolution.UnknownBlock(wire.blockId());
        }
        Block block = blockOpt.get();
        BlockState state = block.defaultBlockState();
        StateDefinition<Block, BlockState> definition = block.getStateDefinition();
        for (Map.Entry<String, String> entry : wire.nonDefaultProperties().entrySet()) {
            Property<?> property = definition.getProperty(entry.getKey());
            if (property == null) {
                return new BlockStateResolution.InvalidState(
                        "Unknown property '" + entry.getKey() + "' on " + wire.blockId()
                );
            }
            BlockState updated = applyProperty(state, property, entry.getValue());
            if (updated == null) {
                return new BlockStateResolution.InvalidState(
                        "Invalid value '" + entry.getValue() + "' for property '" + entry.getKey() + "' on " + wire.blockId()
                );
            }
            state = updated;
        }
        return new BlockStateResolution.Resolved(state);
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
        Block block = state.getBlock();
        Identifier key = BuiltInRegistries.BLOCK.getKey(block);
        String blockId = key != null ? key.toString() : "minecraft:air";
        BlockState defaultState = block.defaultBlockState();
        Map<String, String> diff = new TreeMap<>();
        for (Property<?> prop : state.getProperties()) {
            encodePropertyDiff(state, defaultState, prop, diff);
        }
        return new WireBlockState(blockId, diff);
    }

    private static <T extends Comparable<T>> void encodePropertyDiff(
            BlockState state,
            BlockState defaultState,
            Property<T> property,
            Map<String, String> out
    ) {
        T current = state.getValue(property);
        T def = defaultState.getValue(property);
        if (!current.equals(def)) {
            out.put(property.getName(), property.getName(current));
        }
    }

    public static WireItemStack toWireItemStack(ItemStack stack, boolean includeContainer) {
        if (stack.isEmpty()) {
            return WireItemStack.EMPTY;
        }
        Identifier itemKey = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String itemId = itemKey != null ? itemKey.toString() : "minecraft:air";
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

    public static boolean isShulkerBoxItem(ItemStack stack) {
        return !stack.isEmpty()
                && stack.getItem() instanceof BlockItem blockItem
                && blockItem.getBlock() instanceof ShulkerBoxBlock;
    }

    public static WireItemStack readPlayerHotbarSnapshot(ServerPlayer player, byte hotbarSlot) {
        if (!isValidHotbarSlot(hotbarSlot)) {
            return WireItemStack.EMPTY;
        }
        ItemStack stack = player.getInventory().getItem(hotbarSlot);
        return toWireItemStack(stack, true);
    }

    public static WireItemStack readPlayerHandSnapshot(ServerPlayer player, WireHand hand, byte hotbarSlot) {
        Inventory inv = player.getInventory();
        ItemStack stack = hand == WireHand.OFF_HAND
                ? inv.getItem(PrinterConstants.OFFHAND_SLOT)
                : (isValidHotbarSlot(hotbarSlot) ? inv.getItem(hotbarSlot) : ItemStack.EMPTY);
        return toWireItemStack(stack, true);
    }

    public static WireItemStack readSlotSnapshot(ServerPlayer player, SlotRef ref) {
        Inventory inv = player.getInventory();
        ItemStack outer = inv.getItem(ref.outerSlot());
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            return toWireItemStack(outer, true);
        }
        if (!isShulkerBoxItem(outer)) {
            return WireItemStack.EMPTY;
        }
        if (QuickShulkerServerCompat.getOpenQuickShulkerOuterSlot(player) == ref.outerSlot()) {
            PrinterShulkerInventoryBridge bridge = QuickShulkerServerCompat.getOpenShulkerBridge(player);
            if (bridge != null) {
                return toWireItemStack(bridge.printer$getSlotDirect(ref.innerSlot()), false);
            }
        }
        ItemContainerContents contents = outer.get(DataComponents.CONTAINER);
        if (contents == null) {
            return WireItemStack.EMPTY;
        }
        NonNullList<ItemStack> items = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
        contents.copyInto(items);
        return toWireItemStack(items.get(ref.innerSlot()), false);
    }

    public static boolean isValidHotbarSlot(byte hotbarSlot) {
        return hotbarSlot >= 0 && hotbarSlot < PrinterConstants.HOTBAR_SLOT_COUNT;
    }

    public static BlockPos toBlockPos(WireBlockPos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }

    public static Direction toDirection(WireDirection dir) {
        return switch (dir) {
            case DOWN -> Direction.DOWN;
            case UP -> Direction.UP;
            case NORTH -> Direction.NORTH;
            case SOUTH -> Direction.SOUTH;
            case WEST -> Direction.WEST;
            case EAST -> Direction.EAST;
        };
    }

    public static InteractionHand toInteractionHand(WireHand hand) {
        return hand == WireHand.OFF_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
    }
}
