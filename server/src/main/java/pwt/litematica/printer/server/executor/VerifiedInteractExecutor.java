package pwt.litematica.printer.server.executor;

import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractCauldronBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.InteractStatus;
import pwt.litematica.printer.common.protocol.VerifiedInteractC2S;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.Optional;

/**
 * Server-verified interaction executor for cauldrons, stripping, pathing, igniting,
 * pumpkin carving, bonemeal, respawn anchors, redstone toggles, and doors/trapdoors.
 */
public final class VerifiedInteractExecutor {
    public static final int FLAG_ALLOW_UNSAFE_EXPLOSIONS = PrinterConstants.INTERACT_FLAG_ALLOW_UNSAFE_EXPLOSIONS;

    public record InteractResult(InteractStatus status, @Nullable BlockState actualAfter) {
    }

    private VerifiedInteractExecutor() {
    }

    public static InteractStatus execute(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedInteractC2S req
    ) {
        return executeWithResult(server, player, securityGuard, req).status();
    }

    public static InteractResult executeWithResult(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedInteractC2S req
    ) {
        ServerSecurityGuard.PreCheckResult playerCheck = securityGuard.checkPlayerAndBudget(player, 1, false);
        if (playerCheck != ServerSecurityGuard.PreCheckResult.OK) {
            return new InteractResult(toInteractStatus(playerCheck), null);
        }

        ServerLevel level = player.level();
        BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
        ServerSecurityGuard.PreCheckResult posCheck = securityGuard.checkWorldPos(server, player, level, pos);
        if (posCheck != ServerSecurityGuard.PreCheckResult.OK) {
            return new InteractResult(toInteractStatus(posCheck), null);
        }

        if (req.hand() == WireHand.MAIN_HAND && !ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
            return new InteractResult(InteractStatus.ITEM_MISMATCH, null);
        }

        ServerWireConverter.BlockStateResolution beforeRes = ServerWireConverter.resolveBlockState(req.expectedBefore());
        if (beforeRes instanceof ServerWireConverter.BlockStateResolution.UnknownBlock) {
            return new InteractResult(InteractStatus.UNKNOWN_BLOCK, null);
        }
        if (beforeRes instanceof ServerWireConverter.BlockStateResolution.InvalidState) {
            return new InteractResult(InteractStatus.INVALID_STATE, null);
        }
        BlockState expectedBefore = ((ServerWireConverter.BlockStateResolution.Resolved) beforeRes).state();

        BlockState actualBefore = level.getBlockState(pos);
        if (!matchesExpectedBlockState(actualBefore, expectedBefore)) {
            return new InteractResult(InteractStatus.STATE_MISMATCH, actualBefore);
        }

        Inventory inv = player.getInventory();
        InteractionHand hand = ServerWireConverter.toInteractionHand(req.hand());
        int targetSlot = req.hand() == WireHand.OFF_HAND ? PrinterConstants.OFFHAND_SLOT : req.hotbarSlot();
        ItemStack stack = inv.getItem(targetSlot);

        boolean allowEmptyHandBlockUse = req.expectedItemId().isEmpty()
                && (req.interactFlags() & PrinterConstants.INTERACT_FLAG_EMPTY_HAND_BLOCK_USE) != 0;
        if (!req.expectedItemId().isEmpty()) {
            Optional<Item> expectedItemOpt = ServerWireConverter.resolveItem(req.expectedItemId());
            if (expectedItemOpt.isEmpty()) {
                return new InteractResult(InteractStatus.UNKNOWN_ITEM, actualBefore);
            }
            if (stack.isEmpty() || !stack.is(expectedItemOpt.get())) {
                return new InteractResult(InteractStatus.ITEM_MISMATCH, actualBefore);
            }
        } else if (!allowEmptyHandBlockUse && !stack.isEmpty()) {
            return new InteractResult(InteractStatus.ITEM_MISMATCH, actualBefore);
        }

        ItemStack safetyStack = allowEmptyHandBlockUse ? ItemStack.EMPTY : stack;
        if ((req.interactFlags() & FLAG_ALLOW_UNSAFE_EXPLOSIONS) == 0
                && isDangerousExplosionInteract(level, pos, actualBefore, safetyStack)) {
            return new InteractResult(InteractStatus.UNSAFE_EXPLOSION_BLOCKED, actualBefore);
        }

        Direction face = ServerWireConverter.toDirection(req.face());
        Vec3 hitVec = Vec3.atCenterOf(pos).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        BlockHitResult hitResult = new BlockHitResult(hitVec, face, pos, false);

        int previousSelected = inv.getSelectedSlot();
        try {
            if (req.hand() == WireHand.MAIN_HAND) {
                inv.setSelectedSlot(req.hotbarSlot());
            }
            InteractionResult result;
            if (allowEmptyHandBlockUse) {
                result = actualBefore.useItemOn(ItemStack.EMPTY, level, player, hand, hitResult);
                if (result instanceof InteractionResult.TryEmptyHandInteraction) {
                    result = actualBefore.useWithoutItem(level, player, hitResult);
                }
                if (result.consumesAction()) {
                    CriteriaTriggers.DEFAULT_BLOCK_USE.trigger(player, pos);
                }
            } else {
                ItemStack currentHandStack = player.getItemInHand(hand);
                result = player.gameMode.useItemOn(player, level, currentHandStack, hand, hitResult);
                if (!result.consumesAction() && shouldAllowBucketEmptyFallback(actualBefore, currentHandStack)) {
                    BucketItem bucket = (BucketItem) currentHandStack.getItem();
                    BlockPos placePos = ((actualBefore.getBlock() instanceof LiquidBlockContainer && bucket.getContent() == Fluids.WATER)
                            || actualBefore.canBeReplaced(bucket.getContent()))
                            ? pos
                            : pos.relative(face);
                    ServerSecurityGuard.PreCheckResult bucketPosCheck = securityGuard.checkWorldPos(server, player, level, placePos);
                    if (bucketPosCheck != ServerSecurityGuard.PreCheckResult.OK) {
                        return new InteractResult(toInteractStatus(bucketPosCheck), actualBefore);
                    }
                    if (bucket.emptyContents(player, level, placePos, hitResult)) {
                        bucket.checkExtraContent(player, level, currentHandStack, placePos);
                        CriteriaTriggers.PLACED_BLOCK.trigger(player, placePos, currentHandStack);
                        player.awardStat(Stats.ITEM_USED.get(bucket));
                        ItemStack emptyResult = ItemUtils.createFilledResult(
                                currentHandStack,
                                player,
                                BucketItem.getEmptySuccessItem(currentHandStack, player)
                        );
                        inv.setItem(targetSlot, emptyResult);
                        result = InteractionResult.SUCCESS;
                    }
                }
            }
            inv.setChanged();
            player.inventoryMenu.broadcastChanges();
            return new InteractResult(
                    result.consumesAction() ? InteractStatus.SUCCESS : InteractStatus.NO_EFFECT,
                    level.getBlockState(pos)
            );
        } finally {
            if (req.hand() == WireHand.MAIN_HAND && inv.getSelectedSlot() != previousSelected) {
                inv.setSelectedSlot(previousSelected);
            }
        }
    }

    public static boolean shouldAllowBucketEmptyFallback(BlockState actualBefore, ItemStack heldStack) {
        return !(actualBefore.getBlock() instanceof AbstractCauldronBlock)
                && heldStack.getItem() instanceof BucketItem bucket
                && bucket.getContent() != Fluids.EMPTY;
    }

    public static boolean matchesExpectedBlockState(BlockState actual, BlockState expected) {
        return actual.equals(expected);
    }

    private static boolean isDangerousExplosionInteract(
            ServerLevel level,
            BlockPos pos,
            BlockState state,
            ItemStack heldStack
    ) {
        Block block = state.getBlock();
        if (block instanceof BedBlock) {
            return level.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos).explodes();
        }
        if (block instanceof RespawnAnchorBlock) {
            if (RespawnAnchorBlock.canSetSpawn(level, pos)) {
                return false;
            }
            boolean safeCharge = heldStack.is(Items.GLOWSTONE)
                    && state.getValue(RespawnAnchorBlock.CHARGE) < RespawnAnchorBlock.MAX_CHARGES;
            return !safeCharge;
        }
        return false;
    }

    public static InteractStatus toInteractStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> InteractStatus.SUCCESS;
            case NO_PERMISSION -> InteractStatus.NO_PERMISSION;
            case PLAYER_INVALID -> InteractStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> InteractStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> InteractStatus.RATE_LIMITED;
            case OUT_OF_RANGE -> InteractStatus.OUT_OF_RANGE;
            case OUT_OF_BOUNDS -> InteractStatus.OUT_OF_BOUNDS;
            case PROTECTED -> InteractStatus.PROTECTED;
        };
    }
}
