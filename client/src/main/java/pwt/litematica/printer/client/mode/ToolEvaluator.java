package pwt.litematica.printer.client.mode;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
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

    private static final int OUTER_SLOT_LEN = PrinterConstants.OFFHAND_SLOT + 1;
    private static @Nullable RegistryAccess cachedRegistryAccess;
    private static @Nullable Holder<Enchantment> cachedEfficiencyHolder;
    private static @Nullable Holder<Enchantment> cachedSilkTouchHolder;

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

    private static void ensureEnchantmentHolders(@Nullable ClientLevel level) {
        if (level == null) {
            return;
        }
        RegistryAccess access = level.registryAccess();
        if (cachedRegistryAccess == access) {
            return;
        }
        var regOpt = access.lookup(Registries.ENCHANTMENT);
        cachedEfficiencyHolder = regOpt.flatMap(reg -> reg.get(Enchantments.EFFICIENCY)).orElse(null);
        cachedSilkTouchHolder = regOpt.flatMap(reg -> reg.get(Enchantments.SILK_TOUCH)).orElse(null);
        cachedRegistryAccess = access;
    }

    public static int getSilkTouchLevel(ClientLevel level, ItemStack stack) {
        if (stack.isEmpty() || level == null) {
            return 0;
        }
        ensureEnchantmentHolders(level);
        Holder<Enchantment> holder = cachedSilkTouchHolder;
        return holder != null ? EnchantmentHelper.getItemEnchantmentLevel(holder, stack) : 0;
    }

    public static int getEfficiencyLevel(ClientLevel level, ItemStack stack) {
        if (stack.isEmpty() || level == null) {
            return 0;
        }
        ensureEnchantmentHolders(level);
        Holder<Enchantment> holder = cachedEfficiencyHolder;
        return holder != null ? EnchantmentHelper.getItemEnchantmentLevel(holder, stack) : 0;
    }

    private static float computePlayerSpeedMultiplier(LocalPlayer player) {
        float multiplier = 1.0F;
        if (MobEffectUtil.hasDigSpeed(player)) {
            multiplier *= 1.0F + (MobEffectUtil.getDigSpeedAmplification(player) + 1) * 0.2F;
        }

        MobEffectInstance fatigue = player.getEffect(MobEffects.MINING_FATIGUE);
        if (fatigue != null) {
            float scale = switch (fatigue.getAmplifier()) {
                case 0 -> 0.3F;
                case 1 -> 0.09F;
                case 2 -> 0.0027F;
                default -> 8.1E-4F;
            };
            multiplier *= scale;
        }

        multiplier *= (float) player.getAttributeValue(Attributes.BLOCK_BREAK_SPEED);
        if (player.isEyeInFluid(FluidTags.WATER)) {
            var submerged = player.getAttribute(Attributes.SUBMERGED_MINING_SPEED);
            if (submerged != null) {
                multiplier *= (float) submerged.getValue();
            }
        }
        if (!player.onGround()) {
            multiplier /= 5.0F;
        }
        return multiplier;
    }

    public static float estimateDestroyProgress(
            LocalPlayer player,
            ClientLevel level,
            BlockState state,
            ItemStack candidateStack
    ) {
        ensureEnchantmentHolders(level);
        float hardness = state.getBlock().defaultDestroyTime();
        if (hardness < 0.0F) {
            return 0.0F;
        }
        if (player.hasInfiniteMaterials() || hardness == 0.0F) {
            return 1.0F;
        }
        float playerMult = computePlayerSpeedMultiplier(player);
        ItemStack mainHand = player.getMainHandItem();
        float mainHandEff = candidateStack == mainHand
                ? (float) player.getAttributeValue(Attributes.MINING_EFFICIENCY)
                : 0.0F;
        return estimateDestroyProgressFast(
                state,
                hardness,
                state.requiresCorrectToolForDrops(),
                candidateStack,
                mainHand,
                mainHandEff,
                playerMult,
                cachedEfficiencyHolder
        );
    }

    private static float estimateDestroyProgressFast(
            BlockState state,
            float hardness,
            boolean requiresCorrectTool,
            ItemStack candidateStack,
            ItemStack mainHand,
            float mainHandMiningEfficiency,
            float playerSpeedMultiplier,
            @Nullable Holder<Enchantment> efficiencyHolder
    ) {
        float speed = candidateStack.getDestroySpeed(state);
        if (speed > 1.0F) {
            if (candidateStack == mainHand) {
                speed += mainHandMiningEfficiency;
            } else if (efficiencyHolder != null) {
                int eff = EnchantmentHelper.getItemEnchantmentLevel(efficiencyHolder, candidateStack);
                if (eff > 0) {
                    speed += (float) (eff * eff + 1);
                }
            }
        }

        speed *= playerSpeedMultiplier;
        int divisor = (!requiresCorrectTool || candidateStack.isCorrectToolForDrops(state)) ? 30 : 100;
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
        float hardness = targetState.getBlock().defaultDestroyTime();
        if (hardness < 0.0F) {
            return null;
        }
        boolean creative = player.hasInfiniteMaterials();
        boolean zeroHardness = creative || hardness == 0.0F;
        int minDurability = creative ? 0 : PrinterSettings.get().toolMinRemainingDurability();
        Inventory inv = player.getInventory();
        ensureEnchantmentHolders(level);
        Holder<Enchantment> efficiencyHolder = cachedEfficiencyHolder;
        float playerMult = zeroHardness ? 1.0F : computePlayerSpeedMultiplier(player);
        ItemStack mainHand = player.getMainHandItem();
        float mainHandEff = zeroHardness ? 0.0F : (float) player.getAttributeValue(Attributes.MINING_EFFICIENCY);
        boolean requiresCorrectTool = !zeroHardness && targetState.requiresCorrectToolForDrops();

        @SuppressWarnings("unchecked")
        final NonNullList<ItemStack>[][] shulkerCacheHolder = new NonNullList[1][];
        final boolean[][] shulkerLoadedHolder = new boolean[1][];
        final ToolCandidate[] bestHolder = {null};

        optimisticSnapshot.forEachNonEmptyEntry((slotId, ref, wire) -> {
            if (ref.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && shulkerCacheHolder[0] == null) {
                @SuppressWarnings("unchecked")
                NonNullList<ItemStack>[] cache = new NonNullList[OUTER_SLOT_LEN];
                shulkerCacheHolder[0] = cache;
                shulkerLoadedHolder[0] = new boolean[OUTER_SLOT_LEN];
            }
            // Require authoritative native stacks (no unenchanted synthesis) so enchantment
            // filters like non-Silk-Touch and Efficiency levels are never misjudged.
            ItemStack nativeStack = resolveNativeStack(
                    inv, ref, wire, shulkerCacheHolder[0], shulkerLoadedHolder[0], false
            );
            if (nativeStack.isEmpty() || !extraStackFilter.test(nativeStack)) {
                return;
            }
            if (!hasEnoughDurability(nativeStack, wire, minDurability)) {
                return;
            }
            float progress = zeroHardness
                    ? 1.0F
                    : estimateDestroyProgressFast(
                            targetState, hardness, requiresCorrectTool, nativeStack,
                            mainHand, mainHandEff, playerMult, efficiencyHolder
                    );
            if (progress <= 0.0F) {
                return;
            }
            ToolCandidate best = bestHolder[0];
            boolean isPreferredHotbar = ref.kind() == SlotRef.Kind.PLAYER_INV
                    && ref.outerSlot() == preferredHotbarSlot;
            boolean bestIsPreferredHotbar = best != null
                    && best.slotRef().kind() == SlotRef.Kind.PLAYER_INV
                    && best.slotRef().outerSlot() == preferredHotbarSlot;
            if (best == null
                    || progress > best.destroyProgress() + 1e-4F
                    || (Math.abs(progress - best.destroyProgress()) <= 1e-4F
                    && !bestIsPreferredHotbar
                    && (isPreferredHotbar || SlotExtractionOrder.isHigherPriority(ref, best.slotRef())))) {
                Predicate<WireItemStack> pred = durabilityFilter(nativeStack, minDurability);
                bestHolder[0] = new ToolCandidate(wire.itemId(), ref, nativeStack, progress, pred);
            }
        });
        return bestHolder[0];
    }

    public static @Nullable ToolCandidate findMatchingTool(
            LocalPlayer player,
            InventorySnapshot optimisticSnapshot,
            int preferredHotbarSlot,
            Predicate<ItemStack> stackFilter
    ) {
        int minDurability = player.hasInfiniteMaterials() ? 0 : PrinterSettings.get().toolMinRemainingDurability();
        Inventory inv = player.getInventory();
        // Fast-check preferred hotbar slot first before scanning rest of inventory/shulkers.
        WireItemStack prefWire = optimisticSnapshot.getPlayerStack(preferredHotbarSlot);
        if (!prefWire.empty()) {
            SlotRef prefRef = SlotRef.playerSlot(preferredHotbarSlot);
            ItemStack prefNative = resolveNativeStack(inv, prefRef, prefWire, null, null, true);
            if (!prefNative.isEmpty() && stackFilter.test(prefNative)
                    && hasEnoughDurability(prefNative, prefWire, minDurability)) {
                return new ToolCandidate(
                        prefWire.itemId(),
                        prefRef,
                        prefNative,
                        1.0F,
                        durabilityFilter(prefNative, minDurability)
                );
            }
        }

        @SuppressWarnings("unchecked")
        final NonNullList<ItemStack>[][] shulkerCacheHolder = new NonNullList[1][];
        final boolean[][] shulkerLoadedHolder = new boolean[1][];
        final ToolCandidate[] fallbackHolder = {null};

        optimisticSnapshot.forEachNonEmptyEntry((slotId, ref, wire) -> {
            if (ref.kind() == SlotRef.Kind.PLAYER_INV && ref.outerSlot() == preferredHotbarSlot) {
                return;
            }
            if (ref.kind() == SlotRef.Kind.SHULKER_IN_PLAYER && shulkerCacheHolder[0] == null) {
                @SuppressWarnings("unchecked")
                NonNullList<ItemStack>[] cache = new NonNullList[OUTER_SLOT_LEN];
                shulkerCacheHolder[0] = cache;
                shulkerLoadedHolder[0] = new boolean[OUTER_SLOT_LEN];
            }
            ItemStack nativeStack = resolveNativeStack(
                    inv, ref, wire, shulkerCacheHolder[0], shulkerLoadedHolder[0], true
            );
            if (nativeStack.isEmpty() || !stackFilter.test(nativeStack)) {
                return;
            }
            if (!hasEnoughDurability(nativeStack, wire, minDurability)) {
                return;
            }
            ToolCandidate fallback = fallbackHolder[0];
            if (fallback == null || SlotExtractionOrder.isHigherPriority(ref, fallback.slotRef())) {
                Predicate<WireItemStack> pred = durabilityFilter(nativeStack, minDurability);
                fallbackHolder[0] = new ToolCandidate(wire.itemId(), ref, nativeStack, 1.0F, pred);
            }
        });
        return fallbackHolder[0];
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
        return resolveNativeStack(inv, ref, wire, null, null, true);
    }

    private static ItemStack resolveNativeStack(
            Inventory inv,
            SlotRef ref,
            WireItemStack wire,
            @Nullable NonNullList<ItemStack>[] shulkerCache,
            @Nullable boolean[] shulkerLoaded,
            boolean allowSynthesize
    ) {
        if (ref.kind() == SlotRef.Kind.PLAYER_INV) {
            ItemStack direct = inv.getItem(ref.outerSlot());
            if (!direct.isEmpty() && ClientWireConverter.getItemId(direct.getItem()).equals(wire.itemId())) {
                return direct;
            }
        } else {
            NonNullList<ItemStack> items = getShulkerContents(inv, ref.outerSlot(), shulkerCache, shulkerLoaded);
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
        Item item = ClientWireConverter.resolveItemOrNull(wire.itemId());
        if (item == null) {
            return ItemStack.EMPTY;
        }
        ItemStack synthesized = new ItemStack(item, Math.max(1, wire.count()));
        if (synthesized.isDamageableItem()) {
            synthesized.setDamageValue(wire.damage());
        }
        return synthesized;
    }

    private static @Nullable NonNullList<ItemStack> getShulkerContents(
            Inventory inv,
            int outerSlot,
            @Nullable NonNullList<ItemStack>[] shulkerCache,
            @Nullable boolean[] shulkerLoaded
    ) {
        if (shulkerCache != null && shulkerLoaded != null && shulkerLoaded[outerSlot]) {
            return shulkerCache[outerSlot];
        }
        NonNullList<ItemStack> items = null;
        ItemStack outer = inv.getItem(outerSlot);
        if (ClientWireConverter.isShulkerBoxItem(outer)) {
            ItemContainerContents contents = outer.get(DataComponents.CONTAINER);
            if (contents != null && !contents.equals(ItemContainerContents.EMPTY)) {
                items = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
                contents.copyInto(items);
            }
        }
        if (shulkerCache != null && shulkerLoaded != null) {
            shulkerLoaded[outerSlot] = true;
            shulkerCache[outerSlot] = items;
        }
        return items;
    }
}
