package pwt.litematica.printer.common.wire;

import pwt.litematica.printer.common.PrinterConstants;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Version-agnostic authoritative item stack snapshot.
 * Avoids MC numeric {@code DataComponentType} IDs and {@code ItemStack.OPTIONAL_STREAM_CODEC}.
 */
public record WireItemStack(
        boolean empty,
        String itemId,
        int count,
        int damage,
        String potionId,
        boolean hasLootOrBeData,
        List<WireItemStack> containerItems
) {
    public static final int MAX_ID_LENGTH = 128;
    private static final int FLAG_EMPTY = 1 << 0;
    private static final int FLAG_HAS_DAMAGE = 1 << 1;
    private static final int FLAG_HAS_POTION = 1 << 2;
    private static final int FLAG_HAS_LOOT_OR_BE = 1 << 3;
    private static final int FLAG_HAS_CONTAINER = 1 << 4;

    public static final WireItemStack EMPTY = new WireItemStack(
            true,
            "minecraft:air",
            0,
            0,
            null,
            false,
            null
    );

    public WireItemStack {
        if (empty) {
            itemId = "minecraft:air";
            count = 0;
            damage = 0;
            potionId = null;
            hasLootOrBeData = false;
            containerItems = null;
        } else {
            Objects.requireNonNull(itemId, "itemId");
            if (itemId.isEmpty() || itemId.length() > MAX_ID_LENGTH) {
                throw new IllegalArgumentException("Invalid itemId length: " + itemId.length());
            }
            if (count <= 0) {
                throw new IllegalArgumentException("Non-empty WireItemStack must have positive count: " + count);
            }
            if (damage < 0) {
                throw new IllegalArgumentException("damage cannot be negative: " + damage);
            }
            if (potionId != null && (potionId.isEmpty() || potionId.length() > MAX_ID_LENGTH)) {
                throw new IllegalArgumentException("Invalid potionId length");
            }
            if (containerItems != null) {
                if (containerItems.size() != PrinterConstants.SHULKER_SLOT_COUNT) {
                    throw new IllegalArgumentException("containerItems must have exactly 27 slots, got " + containerItems.size());
                }
                List<WireItemStack> normalized = new ArrayList<>(PrinterConstants.SHULKER_SLOT_COUNT);
                for (WireItemStack inner : containerItems) {
                    WireItemStack nonNullInner = inner == null ? EMPTY : inner;
                    if (!nonNullInner.empty() && nonNullInner.containerItems() != null) {
                        throw new IllegalArgumentException("Nested container items inside shulker slot are forbidden");
                    }
                    normalized.add(nonNullInner);
                }
                containerItems = Collections.unmodifiableList(normalized);
            }
        }
    }

    public static WireItemStack of(String itemId, int count) {
        return new WireItemStack(false, itemId, count, 0, null, false, null);
    }

    public boolean isContainerEmpty() {
        if (empty || hasLootOrBeData) {
            return false;
        }
        if (containerItems == null) {
            return true;
        }
        for (WireItemStack stack : containerItems) {
            if (!stack.empty()) {
                return false;
            }
        }
        return true;
    }

    public void encode(WireWriter out) {
        encodeInternal(out, true);
    }

    private void encodeInternal(WireWriter out, boolean allowContainer) {
        if (empty) {
            out.writeByte(FLAG_EMPTY);
            return;
        }
        int flags = 0;
        if (damage > 0) {
            flags |= FLAG_HAS_DAMAGE;
        }
        if (potionId != null) {
            flags |= FLAG_HAS_POTION;
        }
        if (hasLootOrBeData) {
            flags |= FLAG_HAS_LOOT_OR_BE;
        }
        if (allowContainer && containerItems != null) {
            flags |= FLAG_HAS_CONTAINER;
        }

        out.writeByte(flags);
        out.writeUtf(itemId, MAX_ID_LENGTH);
        out.writeVarInt(count);
        if ((flags & FLAG_HAS_DAMAGE) != 0) {
            out.writeVarInt(damage);
        }
        if ((flags & FLAG_HAS_POTION) != 0) {
            out.writeUtf(potionId, MAX_ID_LENGTH);
        }
        if ((flags & FLAG_HAS_CONTAINER) != 0) {
            int nonEmptyCount = 0;
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                if (!containerItems.get(i).empty()) {
                    nonEmptyCount++;
                }
            }
            out.writeVarInt(nonEmptyCount);
            for (int i = 0; i < PrinterConstants.SHULKER_SLOT_COUNT; i++) {
                WireItemStack inner = containerItems.get(i);
                if (!inner.empty()) {
                    out.writeByte(i);
                    inner.encodeInternal(out, false);
                }
            }
        }
    }

    public static WireItemStack decode(WireReader in) {
        return decodeInternal(in, true);
    }

    private static WireItemStack decodeInternal(WireReader in, boolean allowContainer) {
        int flags = in.readByte() & 0xFF;
        if ((flags & FLAG_EMPTY) != 0) {
            return EMPTY;
        }
        if (!allowContainer && (flags & FLAG_HAS_CONTAINER) != 0) {
            throw new IllegalArgumentException("Nested container items inside shulker slot are forbidden");
        }
        String itemId = in.readUtf(MAX_ID_LENGTH);
        int count = in.readVarInt();
        int damage = (flags & FLAG_HAS_DAMAGE) != 0 ? in.readVarInt() : 0;
        String potionId = (flags & FLAG_HAS_POTION) != 0 ? in.readUtf(MAX_ID_LENGTH) : null;
        boolean hasLootOrBeData = (flags & FLAG_HAS_LOOT_OR_BE) != 0;

        List<WireItemStack> containerItems = null;
        if ((flags & FLAG_HAS_CONTAINER) != 0) {
            int nonEmptyCount = in.readVarInt();
            if (nonEmptyCount < 0 || nonEmptyCount > PrinterConstants.SHULKER_SLOT_COUNT) {
                throw new IllegalArgumentException("Invalid shulker nonEmptyCount: " + nonEmptyCount);
            }
            List<WireItemStack> slots = new ArrayList<>(Collections.nCopies(PrinterConstants.SHULKER_SLOT_COUNT, EMPTY));
            for (int i = 0; i < nonEmptyCount; i++) {
                int slotIdx = in.readByte() & 0xFF;
                if (slotIdx >= PrinterConstants.SHULKER_SLOT_COUNT) {
                    throw new IllegalArgumentException("Invalid shulker slot index: " + slotIdx);
                }
                WireItemStack inner = decodeInternal(in, false);
                slots.set(slotIdx, inner);
            }
            containerItems = slots;
        }
        return new WireItemStack(false, itemId, count, damage, potionId, hasLootOrBeData, containerItems);
    }
}
