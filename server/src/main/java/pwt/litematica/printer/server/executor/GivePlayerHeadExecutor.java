package pwt.litematica.printer.server.executor;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.PlayerHeadValidation;
import pwt.litematica.printer.common.protocol.PlayerHeadMode;
import pwt.litematica.printer.common.protocol.PlayerHeadStatus;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.Optional;

/**
 * Server-side executor that constructs {@code minecraft:player_head} items for either
 * player-name or base64-texture mode and inserts them into the player's inventory
 * using vanilla {@code /give} semantics.
 */
public final class GivePlayerHeadExecutor {
    private GivePlayerHeadExecutor() {
    }

    public static Optional<ItemStack> createPlayerHeadStack(PlayerHeadMode mode, String rawValue) {
        if (mode == null || rawValue == null) {
            return Optional.empty();
        }
        String value = rawValue.trim();
        Optional<ResolvableProfile> profileOpt = switch (mode) {
            case PLAYER_NAME -> createNameProfile(value);
            case TEXTURE -> createTextureProfile(value);
        };
        if (profileOpt.isEmpty()) {
            return Optional.empty();
        }
        ItemStack stack = new ItemStack(Items.PLAYER_HEAD);
        stack.set(DataComponents.PROFILE, profileOpt.get());
        return Optional.of(stack);
    }

    private static Optional<ResolvableProfile> createNameProfile(String value) {
        if (!PlayerHeadValidation.isValidPlayerName(value) || !StringUtil.isValidPlayerName(value)) {
            return Optional.empty();
        }
        return Optional.of(ResolvableProfile.createUnresolved(value));
    }

    private static Optional<ResolvableProfile> createTextureProfile(String value) {
        if (!PlayerHeadValidation.isValidTextureValue(value)) {
            return Optional.empty();
        }
        // Build via NBT + ResolvableProfile.CODEC so Partial(name=empty, id=empty, properties=[textures])
        // is produced without an empty "" name that would alter PlayerHeadItem display names.
        CompoundTag propEntry = new CompoundTag();
        propEntry.putString("name", "textures");
        propEntry.putString("value", value);

        ListTag properties = new ListTag();
        properties.add(propEntry);

        CompoundTag profileTag = new CompoundTag();
        profileTag.put("properties", properties);

        return ResolvableProfile.CODEC.parse(NbtOps.INSTANCE, profileTag).result();
    }

    public static PlayerHeadStatus execute(
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            PlayerHeadMode mode,
            String rawValue,
            int count
    ) {
        if (count < 1 || count > PrinterConstants.PLAYER_HEAD_MAX_COMMAND_COUNT) {
            return PlayerHeadStatus.INVALID_VALUE;
        }
        ServerSecurityGuard.PreCheckResult check = securityGuard.checkPlayerAliveAndBudget(player, 1);
        if (check == ServerSecurityGuard.PreCheckResult.PLAYER_INVALID) {
            return PlayerHeadStatus.PLAYER_INVALID;
        }
        if (check == ServerSecurityGuard.PreCheckResult.RATE_LIMITED) {
            return PlayerHeadStatus.RATE_LIMITED;
        }
        Optional<ItemStack> prototypeOpt = createPlayerHeadStack(mode, rawValue);
        if (prototypeOpt.isEmpty()) {
            return PlayerHeadStatus.INVALID_VALUE;
        }
        giveToPlayer(player, prototypeOpt.get(), count);
        return PlayerHeadStatus.SUCCESS;
    }

    private static void giveToPlayer(ServerPlayer player, ItemStack prototype, int count) {
        int maxStackSize = prototype.getMaxStackSize();
        int remaining = count;
        while (remaining > 0) {
            int size = Math.min(maxStackSize, remaining);
            remaining -= size;
            ItemStack copyToInsert = prototype.copyWithCount(size);
            boolean added = player.getInventory().add(copyToInsert);
            if (added && copyToInsert.isEmpty()) {
                ItemEntity fakeDrop = player.drop(prototype.copy(), false);
                if (fakeDrop != null) {
                    fakeDrop.makeFakeItem();
                }
                player.level().playSound(
                        null,
                        player.getX(),
                        player.getY(),
                        player.getZ(),
                        SoundEvents.ITEM_PICKUP,
                        SoundSource.PLAYERS,
                        0.2F,
                        ((player.getRandom().nextFloat() - player.getRandom().nextFloat()) * 0.7F + 1.0F) * 2.0F
                );
                player.containerMenu.broadcastChanges();
            } else {
                ItemEntity drop = player.drop(copyToInsert, false);
                if (drop != null) {
                    drop.setNoPickUpDelay();
                    drop.setTarget(player.getUUID());
                }
            }
        }
    }
}
