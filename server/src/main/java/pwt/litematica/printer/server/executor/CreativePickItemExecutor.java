package pwt.litematica.printer.server.executor;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.block.GameMasterBlock;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.protocol.CreativePickItemC2S;
import pwt.litematica.printer.common.protocol.CreativePickItemStatus;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.Optional;

/**
 * Stateless server-side executor for {@link CreativePickItemC2S}.
 * Validates Creative mode, permissions, feature flags, and hotbar slot bounds before
 * setting the requested item into the player's hotbar slot and broadcasting inventory changes.
 */
public final class CreativePickItemExecutor {
    public record CreateResult(CreativePickItemStatus status, @Nullable ItemStack stack) {
    }

    private CreativePickItemExecutor() {
    }

    public static CreateResult createCreativeStack(
            String itemId,
            int requestedCount,
            @Nullable String potionId,
            boolean canUseGameMasterBlocks,
            @Nullable FeatureFlagSet enabledFeatures
    ) {
        Optional<Item> itemOpt = ServerWireConverter.resolveItem(itemId);
        if (itemOpt.isEmpty() || itemOpt.get() == Items.AIR) {
            return new CreateResult(CreativePickItemStatus.UNKNOWN_ITEM, null);
        }
        Item item = itemOpt.get();
        if (enabledFeatures != null && !item.isEnabled(enabledFeatures)) {
            return new CreateResult(CreativePickItemStatus.UNSUPPORTED_OPERATION, null);
        }
        if (item instanceof BlockItem blockItem
                && blockItem.getBlock() instanceof GameMasterBlock
                && !canUseGameMasterBlocks) {
            return new CreateResult(CreativePickItemStatus.NO_PERMISSION, null);
        }

        if (potionId != null && !potionId.isEmpty()) {
            Identifier potKey = Identifier.tryParse(potionId);
            Optional<Holder.Reference<Potion>> potionOpt = potKey != null
                    ? BuiltInRegistries.POTION.get(potKey)
                    : Optional.empty();
            if (potionOpt.isEmpty()) {
                return new CreateResult(CreativePickItemStatus.UNSUPPORTED_OPERATION, null);
            }
            ItemStack stack = PotionContents.createItemStack(item, potionOpt.get());
            int clamped = Math.max(1, Math.min(requestedCount, stack.getMaxStackSize()));
            stack.setCount(clamped);
            return new CreateResult(CreativePickItemStatus.SUCCESS, stack);
        }

        int clamped = Math.max(1, Math.min(requestedCount, item.getDefaultMaxStackSize()));
        return new CreateResult(CreativePickItemStatus.SUCCESS, new ItemStack(item, clamped));
    }

    public static CreativePickItemStatus execute(
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            CreativePickItemC2S req
    ) {
        ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAndBudget(player, 1, false);
        if (check != ServerSecurityGuard.PreCheckResult.OK) {
            return toCreativePickStatus(check);
        }
        if (!player.hasInfiniteMaterials()) {
            return CreativePickItemStatus.NOT_CREATIVE;
        }
        if (!ServerWireConverter.isValidHotbarSlot(req.hotbarSlot())) {
            return CreativePickItemStatus.INVALID_SLOT;
        }

        CreateResult result = createCreativeStack(
                req.itemId(),
                req.count(),
                req.potionId(),
                player.canUseGameMasterBlocks(),
                player.level().enabledFeatures()
        );
        if (result.status() != CreativePickItemStatus.SUCCESS || result.stack() == null) {
            return result.status();
        }

        Inventory inv = player.getInventory();
        inv.setItem(req.hotbarSlot(), result.stack());
        inv.setChanged();
        player.inventoryMenu.broadcastChanges();
        return CreativePickItemStatus.SUCCESS;
    }

    private static CreativePickItemStatus toCreativePickStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> CreativePickItemStatus.SUCCESS;
            case NO_PERMISSION -> CreativePickItemStatus.NO_PERMISSION;
            case PLAYER_INVALID -> CreativePickItemStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> CreativePickItemStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> CreativePickItemStatus.RATE_LIMITED;
            case OUT_OF_RANGE, OUT_OF_BOUNDS, PROTECTED -> CreativePickItemStatus.NO_PERMISSION;
        };
    }
}
