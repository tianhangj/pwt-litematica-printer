package pwt.litematica.printer.server.executor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffectUtil;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.Optional;

/**
 * Server-verified instant block breaking executor.
 * Enforces {@code player.isCreative() || state.getDestroyProgress >= 0.7F}
 * ({@link PrinterConstants#INSTANT_BREAK_DESTROY_PROGRESS_THRESHOLD}, matching vanilla
 * {@code ServerPlayerGameMode#handleBlockBreakAction}) using the requested {@code hotbarSlot} tool.
 * When {@link PrinterConstants#BREAK_FLAG_SWITCH_SELECTED_SLOT} is set, persists switching the
 * player's selected hotbar slot to {@code req.hotbarSlot()} (and syncs via
 * {@link ClientboundSetHeldSlotPacket}); otherwise temporarily switches and restores the previous slot.
 */
public final class VerifiedInstantBreakExecutor {
    private static final Identifier EFFICIENCY_MAINHAND_MODIFIER_ID =
            Identifier.withDefaultNamespace("enchantment.efficiency/mainhand");

    private VerifiedInstantBreakExecutor() {
    }

    public static boolean isInstantBreakable(boolean creative, float destroyTime, float destroyProgress) {
        return creative
                || (destroyTime >= 0.0F
                && destroyProgress >= PrinterConstants.INSTANT_BREAK_DESTROY_PROGRESS_THRESHOLD);
    }

    public static BreakStatus execute(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedInstantBreakC2S req
    ) {
        ServerSecurityGuard.PreCheckResult playerCheck = securityGuard.checkPlayerAndBudget(player, 1, false);
        if (playerCheck != ServerSecurityGuard.PreCheckResult.OK) {
            return toBreakStatus(playerCheck);
        }

        if (!ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
            return BreakStatus.INVALID_STATE;
        }

        Inventory inv = player.getInventory();
        int previousSelected = inv.getSelectedSlot();
        boolean switchSelectedSlot = req.switchSelectedSlot();
        if (switchSelectedSlot && previousSelected != req.hotbarSlot()) {
            if (player.getUsedItemHand() == InteractionHand.MAIN_HAND) {
                player.stopUsingItem();
            }
            inv.setSelectedSlot(req.hotbarSlot());
            player.resetLastActionTime();
            if (player.connection != null) {
                player.connection.send(new ClientboundSetHeldSlotPacket(req.hotbarSlot()));
            }
        }

        ServerLevel level = player.level();
        BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
        ServerSecurityGuard.PreCheckResult posCheck = securityGuard.checkWorldPos(server, player, level, pos);
        if (posCheck != ServerSecurityGuard.PreCheckResult.OK) {
            return toBreakStatus(posCheck);
        }

        ServerWireConverter.BlockStateResolution expectedRes = ServerWireConverter.resolveBlockState(req.expectedState());
        if (expectedRes instanceof ServerWireConverter.BlockStateResolution.UnknownBlock) {
            return BreakStatus.UNKNOWN_BLOCK;
        }
        if (expectedRes instanceof ServerWireConverter.BlockStateResolution.InvalidState) {
            return BreakStatus.INVALID_STATE;
        }
        BlockState expectedState = ((ServerWireConverter.BlockStateResolution.Resolved) expectedRes).state();

        BlockState currentState = level.getBlockState(pos);
        if (currentState.isAir() || !currentState.is(expectedState.getBlock())) {
            return BreakStatus.STATE_MISMATCH;
        }

        try {
            if (!switchSelectedSlot) {
                inv.setSelectedSlot(req.hotbarSlot());
            }

            float destroyTime = currentState.getDestroySpeed(level, pos);
            float destroyProgress = player.isCreative()
                    ? 1.0F
                    : computeDestroyProgress(player, level, pos, currentState, inv.getSelectedItem());
            boolean instantBreakable = isInstantBreakable(player.isCreative(), destroyTime, destroyProgress);
            if (!instantBreakable) {
                return BreakStatus.NOT_INSTANT_BREAKABLE;
            }

            boolean broken = player.gameMode.destroyBlock(pos);
            inv.setChanged();
            player.inventoryMenu.broadcastChanges();
            return broken ? BreakStatus.SUCCESS : BreakStatus.NOT_INSTANT_BREAKABLE;
        } finally {
            if (!switchSelectedSlot && inv.getSelectedSlot() != previousSelected) {
                inv.setSelectedSlot(previousSelected);
            }
        }
    }

    /**
     * Computes vanilla {@code BlockState#getDestroyProgress} for {@code toolStack} without mutating
     * the player's live attribute map. Switching {@code inv.setSelectedSlot(hotbarSlot)} (or running
     * on the same tick as {@code SwapItem}) happens before {@code LivingEntity#detectEquipmentUpdates}
     * refreshes {@link Attributes#MINING_EFFICIENCY}, so we explicitly evaluate the Efficiency modifier
     * from {@code toolStack}.
     */
    private static float computeDestroyProgress(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            ItemStack toolStack
    ) {
        float destroySpeed = state.getDestroySpeed(level, pos);
        if (destroySpeed < 0.0F) {
            return 0.0F;
        }

        Optional<Holder.Reference<Enchantment>> effHolder = level.registryAccess()
                .lookup(Registries.ENCHANTMENT)
                .flatMap(reg -> reg.get(Enchantments.EFFICIENCY));
        int toolEffLevel = effHolder.map(h -> EnchantmentHelper.getItemEnchantmentLevel(h, toolStack)).orElse(0);
        double expectedEffAmount = toolEffLevel > 0 ? (double) (toolEffLevel * toolEffLevel + 1) : 0.0;

        AttributeInstance miningEffAttr = player.getAttribute(Attributes.MINING_EFFICIENCY);
        AttributeModifier currentEffMod = miningEffAttr != null
                ? miningEffAttr.getModifier(EFFICIENCY_MAINHAND_MODIFIER_ID)
                : null;
        boolean efficiencyMatchesLiveAttr = (toolEffLevel == 0 && currentEffMod == null)
                || (toolEffLevel > 0
                && currentEffMod != null
                && currentEffMod.operation() == AttributeModifier.Operation.ADD_VALUE
                && Math.abs(currentEffMod.amount() - expectedEffAmount) < 1e-6);
        if (efficiencyMatchesLiveAttr) {
            return state.getDestroyProgress(player, level, pos);
        }

        float speed = toolStack.getDestroySpeed(state);
        if (speed > 1.0F) {
            speed += (float) computeEffectiveMiningEfficiency(miningEffAttr, toolEffLevel, expectedEffAmount);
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
            AttributeInstance submerged = player.getAttribute(Attributes.SUBMERGED_MINING_SPEED);
            if (submerged != null) {
                speed *= (float) submerged.getValue();
            }
        }
        if (!player.onGround()) {
            speed /= 5.0F;
        }

        int modifier = player.hasCorrectToolForDrops(state) ? 30 : 100;
        return speed / destroySpeed / (float) modifier;
    }

    private static double computeEffectiveMiningEfficiency(
            AttributeInstance miningEffAttr,
            int toolEffLevel,
            double expectedEffAmount
    ) {
        if (miningEffAttr == null) {
            return expectedEffAmount;
        }
        double base = miningEffAttr.getBaseValue();
        for (AttributeModifier mod : miningEffAttr.getModifiers()) {
            if (!mod.id().equals(EFFICIENCY_MAINHAND_MODIFIER_ID)
                    && mod.operation() == AttributeModifier.Operation.ADD_VALUE) {
                base += mod.amount();
            }
        }
        if (toolEffLevel > 0) {
            base += expectedEffAmount;
        }

        double result = base;
        for (AttributeModifier mod : miningEffAttr.getModifiers()) {
            if (!mod.id().equals(EFFICIENCY_MAINHAND_MODIFIER_ID)
                    && mod.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_BASE) {
                result += base * mod.amount();
            }
        }
        for (AttributeModifier mod : miningEffAttr.getModifiers()) {
            if (!mod.id().equals(EFFICIENCY_MAINHAND_MODIFIER_ID)
                    && mod.operation() == AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL) {
                result *= 1.0 + mod.amount();
            }
        }
        return miningEffAttr.getAttribute().value().sanitizeValue(result);
    }

    public static BreakStatus toBreakStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> BreakStatus.SUCCESS;
            case NO_PERMISSION -> BreakStatus.NO_PERMISSION;
            case PLAYER_INVALID -> BreakStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> BreakStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> BreakStatus.RATE_LIMITED;
            case OUT_OF_RANGE -> BreakStatus.OUT_OF_RANGE;
            case OUT_OF_BOUNDS -> BreakStatus.OUT_OF_BOUNDS;
            case PROTECTED -> BreakStatus.PROTECTED;
        };
    }
}
