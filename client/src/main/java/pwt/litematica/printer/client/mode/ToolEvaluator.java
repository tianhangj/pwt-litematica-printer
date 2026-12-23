package pwt.litematica.printer.client.mode;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffectUtil;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.SlotExtractionOrder;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Evaluates tool durability, enchantments, and mining progress across player inventory
 * and shulker boxes without mutating game state.
 */
public final class ToolEvaluator {
    public record ToolCandidate(
            String itemId,
            SlotRef slotRef,
            ItemStack nativeStack,
            float destroyProgress,
            Predicate<WireItemStack> durabilityPredicate
    ) {
    }

    private ToolEvaluator() {
    }

    public static boolean isInstantBreakProgress(float destroyProgress) {
        return destroyProgress >= PrinterConstants.INSTANT_BREAK_DESTROY_PROGRESS_THRESHOLD;
    }

    public static Predicate<WireItemStack> durabilityFilter(ItemStack nativeSample, int minRemaining) {
        if (!nativeSample.isDamageableItem() || minRemaining <= 0) {
            return ItemPredicates.ANY_NON_EMPTY;
        }
        return ItemPredicates.minRemainingDurability(nativeSample.getMaxDamage(), minRemaining);
    }

    public static boolean hasEnoughDurability(ItemStack stack, WireItemStack wire, int minRemaining) {
        if (stack.isEmpty() || wire.empty()) {
            return false;
        }
        if (!stack.isDamageableItem() || minRemaining <= 0) {
            return true;
        }
        return (stack.getMaxDamage() - wire.damage()) > minRemaining;
    }

    public static int getSilkTouchLevel(ClientLevel level, ItemStack stack) {
        if (stack.isEmpty() || level == null) {
            return 0;
        }
        Optional<Holder.Reference<Enchantment>> holder = level.registryAccess()
                .lookup(Registries.ENCHANTMENT)
                .flatMap(reg -> reg.get(Enchantments.SILK_TOUCH));
        return holder.map(h -> EnchantmentHelper.getItemEnchantmentLevel(h, stack)).orElse(0);
    }

    public static int getEfficiencyLevel(ClientLevel level, ItemStack stack) {
        if (stack.isEmpty() || level == null) {
            return 0;
        }
        Holder<Enchantment> holder = lookupEfficiencyHolder(level);
        return holder != null ? EnchantmentHelper.getItemEnchantmentLevel(holder, stack) : 0;
    }

    private static @Nullable Holder<Enchantment> lookupEfficiencyHolder(@Nullable ClientLevel level) {
        if (level == null) {
            return null;
        }
        return level.registryAccess()
                .lookup(Registries.ENCHANTMENT)
                .flatMap(reg -> reg.get(Enchantments.EFFICIENCY))
                .orElse(null);
    }

    public static float estimateDestroyProgress(
            LocalPlayer player,
            ClientLevel level,
            BlockState state,
            ItemStack candidateStack
    ) {
        return estimateDestroyProgress(player, level, state, candidateStack, lookupEfficiencyHolder(level));
    }

    private static float estimateDestroyProgress(
            LocalPlayer player,
            ClientLevel level,
            BlockState state,
            ItemStack candidateStack,
            @Nullable Holder<Enchantment> efficiencyHolder
    ) {
        float hardness = state.getBlock().defaultDestroyTime();
        if (hardness < 0.0F) {
            return 0.0F;
        }
        if (player.hasInfiniteMaterials() || hardness == 0.0F) {
            return 1.0F;
        }

        float speed = candidateStack.getDestroySpeed(state);
        if (speed > 1.0F) {
            if (candidateStack == player.getMainHandItem()) {
                speed += (float) player.getAttributeValue(Attributes.MINING_EFFICIENCY);
            } else if (efficiencyHolder != null) {
                int eff = EnchantmentHelper.getItemEnchantmentLevel(efficiencyHolder, candidateStack);
                if (eff > 0) {
                    speed += (float) (eff * eff + 1);
                }
            }
        }

        if (MobEffectUtil.hasDigSpeed(player)) {
            speed *= 1.0F + (MobEffectUtil.getDigSpeedAmplification(player) + 1) * 0.2F;
        }

        MobEffectInstance fatigue = player.getEffect(MobEffects.MINING_FATIGUE);
        if (fatigue != null) {
            float scale = switch (fatigue.getAmplifier()) {
                case 0 -> 0.3F;
                case 1 -> 0.09F;
                case 2 -> 0.0027F;
                default -> 8.1E-4F;
            };
            speed *= scale;
        }

        speed *= (float) player.getAttributeValue(Attributes.BLOCK_BREAK_SPEED);
        if (player.isEyeInFluid(FluidTags.WATER)) {
            var submerged = player.getAttribute(Attributes.SUBMERGED_MINING_SPEED);
            if (submerged != null) {
                speed *= (float) submerged.getValue();
            }
        }
        if (!player.onGround()) {
            speed /= 5.0F;
        }

        int divisor = (!state.requiresCorrectToolForDrops() || candidateStack.isCorrectToolForDrops(state)) ? 30 : 100;
        return speed / hardness / (float) divisor;
    }

    public static @Nullable ToolCandidate findBestTool(
            LocalPlayer player,
            ClientLevel level,
            InventorySnapshot optimisticSnapshot,
            BlockState targetState,
            int preferredHotbarSlot,
            Predicate<ItemStack> extraStackFilter
    ) {
        int minDurability = player.hasInfiniteMaterials() ? 0 : PrinterSettings.get().toolMinRemainingDurability();
        Inventory inv = player.getInventory();
        Holder<Enchantment> efficiencyHolder = lookupEfficiencyHolder(level);
        Map<Integer, NonNullList<ItemStack>> shulkerCache = null;
        ToolCandidate best = null;
        for (InventorySnapshot.SlotEntry entry : optimisticSnapshot.allEntries()) {
            WireItemStack wire = entry.stack();
            if (wire.empty()) {
                continue;
            }
            if (entry.ref().kind() == SlotRef.Kind.SHULKER_IN_PLAYER && shulkerCache == null) {
                shulkerCache = new HashMap<>();
            }
            // Require authoritative native stacks (no unenchanted synthesis) so enchantment
            // filters like non-Silk-Touch and Efficiency levels are never misjudged.
            ItemStack nativeStack = resolveNativeStack(inv, entry.ref(), wire, shulkerCache, false);
            if (nativeStack.isEmpty() || !extraStackFilter.test(nativeStack)) {
                continue;
            }
            if (!hasEnoughDurability(nativeStack, wire, minDurability)) {
                continue;
            }
            float progress = estimateDestroyProgress(player, level, targetState, nativeStack, efficiencyHolder);
            if (progress <= 0.0F) {
                continue;
            }
            boolean isPreferredHotbar = entry.ref().kind() == SlotRef.Kind.PLAYER_INV
                    && entry.ref().outerSlot() == preferredHotbarSlot;
            boolean bestIsPreferredHotbar = best != null
                    && best.slotRef().kind() == SlotRef.Kind.PLAYER_INV
                    && best.slotRef().outerSlot() == preferredHotbarSlot;
            if (best == null
                    || progress > best.destroyProgress() + 1e-4F
                    || (Math.abs(progress - best.destroyProgress()) <= 1e-4F
                    && !bestIsPreferredHotbar
                    && (isPreferredHotbar || SlotExtractionOrder.isHigherPriority(entry.ref(), best.slotRef())))) {
                Predicate<WireItemStack> pred = durabilityFilter(nativeStack, minDurability);
                best = new ToolCandidate(wire.itemId(), entry.ref(), nativeStack, progress, pred);
            }
        }
        return best;
    }

    public static @Nullable ToolCandidate findMatchingTool(
            LocalPlayer player,
            InventorySnapshot optimisticSnapshot,
            int preferredHotbarSlot,
            Predicate<ItemStack> stackFilter
    ) {
        int minDurability = player.hasInfiniteMaterials() ? 0 : PrinterSettings.get().toolMinRemainingDurability();
        Inventory inv = player.getInventory();
        Map<Integer, NonNullList<ItemStack>> shulkerCache = null;
        ToolCandidate fallback = null;
        for (InventorySnapshot.SlotEntry entry : optimisticSnapshot.allEntries()) {
            WireItemStack wire = entry.stack();
            if (wire.empty()) {
                continue;
            }
            if (entry.ref().kind() == SlotRef.Kind.SHULKER_IN_PLAYER && shulkerCache == null) {
                shulkerCache = new HashMap<>();
            }
            ItemStack nativeStack = resolveNativeStack(inv, entry.ref(), wire, shulkerCache, true);
            if (nativeStack.isEmpty() || !stackFilter.test(nativeStack)) {
                continue;
            }
            if (!hasEnoughDurability(nativeStack, wire, minDurability)) {
                continue;
            }
            Predicate<WireItemStack> pred = durabilityFilter(nativeStack, minDurability);
            ToolCandidate candidate = new ToolCandidate(wire.itemId(), entry.ref(), nativeStack, 1.0F, pred);
            if (entry.ref().kind() == SlotRef.Kind.PLAYER_INV && entry.ref().outerSlot() == preferredHotbarSlot) {
                return candidate;
            }
            if (fallback == null || SlotExtractionOrder.isHigherPriority(entry.ref(), fallback.slotRef())) {
                fallback = candidate;
            }
        }
        return fallback;
    }

    public static @Nullable ToolCandidate evaluateSlotCandidate(
            LocalPlayer player,
            ClientLevel level,
            BlockState state,
            InventorySnapshot optimisticSnapshot,
            int slot
    ) {
        ItemStack held = player.getInventory().getItem(slot);
        int minDurability = player.hasInfiniteMaterials() ? 0 : PrinterSettings.get().toolMinRemainingDurability();
        WireItemStack wire = optimisticSnapshot.getPlayerStack(slot);
        if (!held.isEmpty() && !hasEnoughDurability(held, wire, minDurability)) {
            return null;
        }
        float progress = estimateDestroyProgress(player, level, state, held);
        if (progress <= 0.0F) {
            return null;
        }
        String itemId = held.isEmpty() ? "" : ClientWireConverter.getItemId(held.getItem());
        return new ToolCandidate(
                itemId,
                SlotRef.playerSlot(slot),
                held,
                progress,
                durabilityFilter(held, minDurability)
        );
    }

    public static ItemStack resolveNativeStack(Inventory inv, SlotRef ref, WireItemStack wire) {
        return resolveNativeStack(inv, ref, wire, null, true);
    }

    private static ItemStack resolveNativeStack(
            Inventory inv,
            SlotRef ref,
            WireItemStack wire,
            @Nullable Map<Integer, NonNullList<ItemStack>> shulkerCache,
            boolean allowSynthesize
    ) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            ItemStack direct = inv.getItem(ref.outerSlot());
            if (!direct.isEmpty() && ClientWireConverter.getItemId(direct.getItem()).equals(wire.itemId())) {
                return direct;
            }
        } else {
            NonNullList<ItemStack> items = getShulkerContents(inv, ref.outerSlot(), shulkerCache);
            if (items != null) {
                ItemStack inner = items.get(ref.innerSlot());
                if (!inner.isEmpty() && ClientWireConverter.getItemId(inner.getItem()).equals(wire.itemId())) {
                    return inner;
                }
            }
        }
        if (!allowSynthesize) {
            return ItemStack.EMPTY;
        }
        Optional<Item> itemOpt = ClientWireConverter.resolveItem(wire.itemId());
        if (itemOpt.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack synthesized = new ItemStack(itemOpt.get(), Math.max(1, wire.count()));
        if (synthesized.isDamageableItem()) {
            synthesized.setDamageValue(wire.damage());
        }
        return synthesized;
    }

    private static @Nullable NonNullList<ItemStack> getShulkerContents(
            Inventory inv,
            int outerSlot,
            @Nullable Map<Integer, NonNullList<ItemStack>> shulkerCache
    ) {
        if (shulkerCache != null && shulkerCache.containsKey(outerSlot)) {
            return shulkerCache.get(outerSlot);
        }
        NonNullList<ItemStack> items = null;
        ItemStack outer = inv.getItem(outerSlot);
        if (ClientWireConverter.isShulkerBoxItem(outer)) {
            ItemContainerContents contents = outer.get(DataComponents.CONTAINER);
            if (contents != null) {
                items = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
                contents.copyInto(items);
            }
        }
        if (shulkerCache != null) {
            shulkerCache.put(outerSlot, items);
        }
        return items;
    }
}
