package pwt.litematica.printer.client.scheduler;

import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.function.Predicate;

/**
 * Component-aware item stack predicates built on version-agnostic {@link WireItemStack} fields.
 */
public final class ItemPredicates {
    public static final Predicate<WireItemStack> ANY_NON_EMPTY = stack -> stack != null && !stack.empty();
    public static final Predicate<WireItemStack> EMPTY_SHULKER = stack -> stack != null && stack.isContainerEmpty();
    public static final Predicate<WireItemStack> WATER_POTION =
            stack -> stack != null && !stack.empty() && "minecraft:water".equals(stack.potionId());

    private ItemPredicates() {
    }

    public static Predicate<WireItemStack> minRemainingDurability(int maxDamage, int minRemainingExclusive) {
        return stack -> stack != null && !stack.empty() && (maxDamage - stack.damage()) > minRemainingExclusive;
    }
}
