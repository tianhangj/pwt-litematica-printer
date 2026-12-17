package pwt.litematica.printer.client.compat;

import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.util.InventoryUtils;
import fi.dy.masa.litematica.util.RayTraceUtils;
import fi.dy.masa.litematica.util.WorldUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.registry.Registry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.print.ClientMultiItemRules;
import pwt.litematica.printer.client.mode.print.ClientPlacementSupportCheck;
import pwt.litematica.printer.client.mode.print.SignTextSyncPlanner;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.EasyPlacePendingTracker;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.SwapAndPlaceC2S;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapStatus;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.wire.SlotRef;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireItemStack;
import pwt.litematica.printer.mcnet.PrinterPayloads;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Intercepts Litematica Easy Place when enabled on a compatible companion server
 * and routes block placements through {@link VerifiedPlaceC2S} / {@link SwapAndPlaceC2S}.
 */
public final class EasyPlaceServerProtocolHandler {
    private static final EasyPlaceServerProtocolHandler INSTANCE = new EasyPlaceServerProtocolHandler();

    private static final Set<Block> NON_DIRECT_PLACEABLE_BLOCKS = Set.of(
            Blocks.AIR,
            Blocks.CAVE_AIR,
            Blocks.VOID_AIR,
            Blocks.WATER,
            Blocks.LAVA,
            Blocks.BUBBLE_COLUMN,
            Blocks.WATER_CAULDRON,
            Blocks.LAVA_CAULDRON,
            Blocks.POWDER_SNOW_CAULDRON,
            Blocks.MOVING_PISTON,
            Blocks.PISTON_HEAD,
            Blocks.NETHER_PORTAL,
            Blocks.END_PORTAL,
            Blocks.END_GATEWAY,
            Blocks.FIRE,
            Blocks.SOUL_FIRE,
            Blocks.FROSTED_ICE
    );

    private static final Map<Block, Block> NON_ITEM_PLANT_TO_HEAD = Map.of(
            Blocks.BIG_DRIPLEAF_STEM, Blocks.BIG_DRIPLEAF,
            Blocks.BAMBOO_SAPLING, Blocks.BAMBOO,
            Blocks.KELP_PLANT, Blocks.KELP,
            Blocks.WEEPING_VINES_PLANT, Blocks.WEEPING_VINES,
            Blocks.TWISTING_VINES_PLANT, Blocks.TWISTING_VINES,
            Blocks.CAVE_VINES_PLANT, Blocks.CAVE_VINES
    );

    private final EasyPlacePendingTracker tracker = new EasyPlacePendingTracker();
    private final Set<String> notifiedUnsupportedIds = ConcurrentHashMap.newKeySet();

    private EasyPlaceServerProtocolHandler() {
    }

    public static EasyPlaceServerProtocolHandler get() {
        return INSTANCE;
    }

    public @Nullable InteractionResult tryHandleEasyPlace(Minecraft mc, boolean allowPlacementPosOverride) {
        if (!PrinterSettings.get().easyPlaceUseServerProtocol()
                || !PrinterServerGuard.get().isReady()
                || mc == null
                || mc.player == null
                || mc.level == null
                || mc.getConnection() == null) {
            return null;
        }

        LocalPlayer player = mc.player;
        ClientLevel clientLevel = mc.level;
        BlockPos targetPos = resolveTargetPos(mc, clientLevel, player, allowPlacementPosOverride);
        if (targetPos == null) {
            return null;
        }

        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        if (schematicWorld == null) {
            return InteractionResult.FAIL;
        }

        BlockState schemState = schematicWorld.getBlockState(targetPos);
        if (schemState.isAir()) {
            return InteractionResult.FAIL;
        }

        // Redirect secondary half of multi-block structures to the primary placement coordinate.
        Block rawBlock = schemState.getBlock();
        if (rawBlock instanceof BedBlock && schemState.getValue(BedBlock.PART) == BedPart.HEAD) {
            BlockPos footPos = targetPos.relative(schemState.getValue(BedBlock.FACING).getOpposite());
            BlockState footState = schematicWorld.getBlockState(footPos);
            if (footState.is(rawBlock) && footState.getValue(BedBlock.PART) == BedPart.FOOT) {
                targetPos = footPos;
                schemState = footState;
            } else {
                return InteractionResult.FAIL;
            }
        } else if (rawBlock instanceof DoorBlock && schemState.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            BlockPos lowerPos = targetPos.below();
            BlockState lowerState = schematicWorld.getBlockState(lowerPos);
            if (lowerState.is(rawBlock) && lowerState.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                targetPos = lowerPos;
                schemState = lowerState;
            } else {
                return InteractionResult.FAIL;
            }
        } else if (rawBlock instanceof DoublePlantBlock && schemState.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER) {
            BlockPos lowerPos = targetPos.below();
            BlockState lowerState = schematicWorld.getBlockState(lowerPos);
            if (lowerState.is(rawBlock) && lowerState.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
                targetPos = lowerPos;
                schemState = lowerState;
            } else {
                return InteractionResult.FAIL;
            }
        }

        if (!player.isAlive() || player.isSpectator() || player.containerMenu != player.inventoryMenu) {
            return InteractionResult.FAIL;
        }
        if (!player.isWithinBlockInteractionRange(targetPos, 1.0)) {
            return InteractionResult.FAIL;
        }

        BlockState worldState = clientLevel.getBlockState(targetPos);
        if (worldState.equals(schemState)) {
            return InteractionResult.FAIL;
        }

        var compat = PrinterServerGuard.get().compatFilter();
        PrinterSettings settings = PrinterSettings.get();
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        Block placementBlock = schemState.getBlock();
        BlockState placementState = schemState;
        if (placementBlock instanceof CandleCakeBlock) {
            if (!worldState.isAir() && !worldState.canBeReplaced()) {
                return InteractionResult.FAIL;
            }
            placementBlock = Blocks.CAKE;
            placementState = Blocks.CAKE.defaultBlockState();
        } else if (placementBlock instanceof FlowerPotBlock potBlock && potBlock.getPotted() != Blocks.AIR) {
            if (!compat.isBlockSupported(potBlock)) {
                notifyUnsupportedOnce(mc, ClientWireConverter.getBlockId(potBlock));
                return InteractionResult.FAIL;
            }
            if (!worldState.isAir() && !worldState.canBeReplaced()) {
                return InteractionResult.FAIL;
            }
            placementBlock = Blocks.FLOWER_POT;
            placementState = Blocks.FLOWER_POT.defaultBlockState();
        } else if (placementBlock == Blocks.WATER_CAULDRON
                || placementBlock == Blocks.LAVA_CAULDRON
                || placementBlock == Blocks.POWDER_SNOW_CAULDRON) {
            if (worldState.is(Blocks.CAULDRON) || (!worldState.isAir() && !worldState.canBeReplaced())) {
                return InteractionResult.FAIL;
            }
            placementBlock = Blocks.CAULDRON;
            placementState = Blocks.CAULDRON.defaultBlockState();
        } else if (NON_ITEM_PLANT_TO_HEAD.containsKey(placementBlock)) {
            Block headBlock = NON_ITEM_PLANT_TO_HEAD.get(placementBlock);
            placementState = placementBlock == Blocks.BIG_DRIPLEAF_STEM
                    ? headBlock.withPropertiesOf(schemState)
                    : headBlock.defaultBlockState();
            placementBlock = headBlock;
        } else if (settings.autoTillFarmland() && placementBlock == Blocks.FARMLAND) {
            if (worldState.is(Blocks.DIRT) || (!worldState.isAir() && !worldState.canBeReplaced())) {
                return InteractionResult.FAIL;
            }
            placementBlock = Blocks.DIRT;
            placementState = Blocks.DIRT.defaultBlockState();
        } else if (settings.autoPathShovelTop() && platform.isDirtPathBlock(placementBlock)) {
            if (worldState.is(Blocks.DIRT) || (!worldState.isAir() && !worldState.canBeReplaced())) {
                return InteractionResult.FAIL;
            }
            placementBlock = Blocks.DIRT;
            placementState = Blocks.DIRT.defaultBlockState();
        } else if (NON_DIRECT_PLACEABLE_BLOCKS.contains(placementBlock)) {
            return InteractionResult.FAIL;
        }

        if (!compat.isBlockSupported(placementBlock)) {
            notifyUnsupportedOnce(mc, ClientWireConverter.getBlockId(placementBlock));
            return InteractionResult.FAIL;
        }
        Item item = placementBlock.asItem();
        if (item == Items.AIR) {
            return InteractionResult.FAIL;
        }
        if (!compat.isItemSupported(item)) {
            notifyUnsupportedOnce(mc, ClientWireConverter.getItemId(item));
            return InteractionResult.FAIL;
        }
        if (!ClientPlacementSupportCheck.canPlace(clientLevel, targetPos, placementState, item)) {
            return InteractionResult.FAIL;
        }

        ClientMultiItemRules.StackPlan stackPlan = ClientMultiItemRules.evaluate(worldState, placementState);
        if (stackPlan.isMultiItem()) {
            if (!stackPlan.valid() || stackPlan.delta() <= 0) {
                return InteractionResult.FAIL;
            }
            if (!worldState.is(placementBlock) && !worldState.isAir() && !worldState.canBeReplaced()) {
                return InteractionResult.FAIL;
            }
        } else if (!worldState.isAir() && !worldState.canBeReplaced()) {
            return InteractionResult.FAIL;
        }

        int expectedDelta = Math.max(1, stackPlan.delta());
        String itemId = ClientWireConverter.getItemId(item);
        String blockId = ClientWireConverter.getBlockId(placementBlock);
        WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(targetPos);
        WireBlockState wireTarget = ClientWireConverter.toWireBlockState(placementState);
        boolean requireEmptyShulker = PrinterSettings.get().emptyShulkerBoxOnly()
                && placementBlock instanceof ShulkerBoxBlock;
        Predicate<WireItemStack> itemFilter = requireEmptyShulker
                ? ItemPredicates.EMPTY_SHULKER
                : ItemPredicates.ANY_NON_EMPTY;

        // Branch A: Auto-printer engine is running (not IDLE); delegate to avoid inventory snapshot conflicts.
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (engine.state() != ClientPrinterStateEngine.SchedulerState.IDLE) {
            if (engine.state() != ClientPrinterStateEngine.SchedulerState.ACTIVE
                    || engine.isPosPendingOrCooldown(wirePos)) {
                return InteractionResult.FAIL;
            }
            boolean scheduled = engine.schedulePlace(
                    mc, wirePos, itemId, blockId, wireTarget, (byte) 0, expectedDelta, itemFilter
            );
            if (scheduled) {
                swingHandIfEnabled(player, InteractionHand.MAIN_HAND);
                return InteractionResult.SUCCESS;
            }
            return InteractionResult.FAIL;
        }

        // Branch B: Auto-printer engine is IDLE; dispatch directly with negative requestIds.
        return dispatchDirectEasyPlace(
                mc,
                player,
                schematicWorld,
                targetPos,
                wirePos,
                item,
                itemId,
                blockId,
                wireTarget,
                expectedDelta,
                requireEmptyShulker,
                itemFilter
        );
    }

    private synchronized InteractionResult dispatchDirectEasyPlace(
            Minecraft mc,
            LocalPlayer player,
            Level schematicWorld,
            BlockPos targetPos,
            WireBlockPos wirePos,
            Item item,
            String itemId,
            String blockId,
            WireBlockState wireTarget,
            int expectedDelta,
            boolean requireEmptyShulker,
            Predicate<WireItemStack> itemFilter
    ) {
        long now = System.currentTimeMillis();
        for (int expiredId : tracker.pruneExpiredAndReturnIds(now, EasyPlacePendingTracker.DEFAULT_TIMEOUT_MS)) {
            OptimisticBlockPlacementTracker.get().rollbackRequest(mc, expiredId);
        }
        if (tracker.isPosInFlightOrCooldown(wirePos, now)) {
            return InteractionResult.FAIL;
        }

        Inventory inv = player.getInventory();
        boolean creative = player.hasInfiniteMaterials();
        int effectiveDelta = creative ? 0 : expectedDelta;
        int selectedSlot = inv.getSelectedSlot();
        if (selectedSlot < 0 || selectedSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            selectedSlot = 0;
        }

        // 1. Creative Ctrl-Pick with BlockEntity NBT
        if (creative && GuiBase.isCtrlDown() && schematicWorld.getBlockEntity(targetPos) != null) {
            if (tracker.hasPendingSwap()) {
                return InteractionResult.FAIL;
            }
            InventoryUtils.schematicWorldPickBlock(new ItemStack(item), targetPos, schematicWorld, mc);
            int pickedSlot = inv.getSelectedSlot();
            if (pickedSlot >= 0 && pickedSlot < PrinterConstants.HOTBAR_SLOT_COUNT && inv.getItem(pickedSlot).is(item)) {
                return sendVerifiedPlace(
                        mc,
                        player,
                        (byte) pickedSlot,
                        pickedSlot,
                        (byte) 0,
                        wirePos,
                        itemId,
                        blockId,
                        wireTarget,
                        0,
                        InteractionHand.MAIN_HAND,
                        now
                );
            }
            return InteractionResult.FAIL;
        }

        // 2. Current main hand
        ItemStack mainStack = inv.getItem(selectedSlot);
        if (hasUsableStack(mainStack, item, requireEmptyShulker, itemFilter, expectedDelta, selectedSlot, creative)) {
            return sendVerifiedPlace(
                    mc,
                    player,
                    (byte) selectedSlot,
                    selectedSlot,
                    (byte) 0,
                    wirePos,
                    itemId,
                    blockId,
                    wireTarget,
                    effectiveDelta,
                    InteractionHand.MAIN_HAND,
                    now
            );
        }

        // 3. Offhand
        ItemStack offhandStack = inv.getItem(PrinterConstants.OFFHAND_SLOT);
        if (hasUsableStack(offhandStack, item, requireEmptyShulker, itemFilter, expectedDelta, PrinterConstants.OFFHAND_SLOT, creative)) {
            return sendVerifiedPlace(
                    mc,
                    player,
                    (byte) selectedSlot,
                    PrinterConstants.OFFHAND_SLOT,
                    PrinterConstants.PLACE_FLAG_USE_OFFHAND,
                    wirePos,
                    itemId,
                    blockId,
                    wireTarget,
                    effectiveDelta,
                    InteractionHand.OFF_HAND,
                    now
            );
        }

        // 4. Other hotbar slots (8..0)
        for (int slot = PrinterConstants.HOTBAR_SLOT_COUNT - 1; slot >= 0; slot--) {
            if (slot == selectedSlot) {
                continue;
            }
            ItemStack candidate = inv.getItem(slot);
            if (hasUsableStack(candidate, item, requireEmptyShulker, itemFilter, expectedDelta, slot, creative)) {
                inv.setSelectedSlot(slot);
                return sendVerifiedPlace(
                        mc,
                        player,
                        (byte) slot,
                        slot,
                        (byte) 0,
                        wirePos,
                        itemId,
                        blockId,
                        wireTarget,
                        effectiveDelta,
                        InteractionHand.MAIN_HAND,
                        now
                );
            }
        }

        // 5. Main inventory (35..9) via SwapAndPlaceC2S
        if (!tracker.hasPendingSwap()) {
            for (int slot = PrinterConstants.PLAYER_MAIN_INV_SIZE - 1; slot >= PrinterConstants.HOTBAR_SLOT_COUNT; slot--) {
                if (tracker.isOuterSlotBusy(slot)) {
                    continue;
                }
                ItemStack candidate = inv.getItem(slot);
                if (matchesStack(candidate, item, requireEmptyShulker, itemFilter, creative ? 1 : expectedDelta)) {
                    int destHotbar = chooseHotbarDestination(inv, selectedSlot, false, -1);
                    if (destHotbar >= 0) {
                        inv.setSelectedSlot(destHotbar);
                        return sendSwapAndPlace(
                                mc,
                                player,
                                SlotRef.playerSlot(slot),
                                slot,
                                (byte) destHotbar,
                                wirePos,
                                itemId,
                                blockId,
                                wireTarget,
                                effectiveDelta,
                                now
                        );
                    }
                }
            }

            // 6. Shulker boxes in player inventory (35..0, 40) via SwapAndPlaceC2S
            for (int i = PrinterConstants.PLAYER_MAIN_INV_SIZE - 1; i >= -1; i--) {
                int outerSlot = (i < 0) ? PrinterConstants.OFFHAND_SLOT : i;
                if (tracker.isOuterSlotBusy(outerSlot)) {
                    continue;
                }
                ItemStack outerStack = inv.getItem(outerSlot);
                if (outerStack.getCount() != 1 || !ClientWireConverter.isShulkerBoxItem(outerStack)) {
                    continue;
                }
                ItemContainerContents contents = outerStack.get(DataComponents.CONTAINER);
                if (contents == null) {
                    continue;
                }
                NonNullList<ItemStack> innerItems = NonNullList.withSize(PrinterConstants.SHULKER_SLOT_COUNT, ItemStack.EMPTY);
                contents.copyInto(innerItems);
                for (int innerSlot = PrinterConstants.SHULKER_SLOT_COUNT - 1; innerSlot >= 0; innerSlot--) {
                    ItemStack innerStack = innerItems.get(innerSlot);
                    if (matchesStack(innerStack, item, requireEmptyShulker, itemFilter, creative ? 1 : expectedDelta)) {
                        int destHotbar = chooseHotbarDestination(inv, selectedSlot, true, outerSlot);
                        if (destHotbar >= 0) {
                            inv.setSelectedSlot(destHotbar);
                            return sendSwapAndPlace(
                                    mc,
                                    player,
                                    SlotRef.shulkerSlot(outerSlot, innerSlot),
                                    outerSlot,
                                    (byte) destHotbar,
                                    wirePos,
                                    itemId,
                                    blockId,
                                    wireTarget,
                                    effectiveDelta,
                                    now
                            );
                        }
                    }
                }
            }
        }

        // 7. Creative fallback via Litematica schematicWorldPickBlock
        if (creative && !tracker.hasPendingSwap()) {
            InventoryUtils.schematicWorldPickBlock(new ItemStack(item), targetPos, schematicWorld, mc);
            int pickedSlot = inv.getSelectedSlot();
            if (pickedSlot >= 0 && pickedSlot < PrinterConstants.HOTBAR_SLOT_COUNT && inv.getItem(pickedSlot).is(item)) {
                return sendVerifiedPlace(
                        mc,
                        player,
                        (byte) pickedSlot,
                        pickedSlot,
                        (byte) 0,
                        wirePos,
                        itemId,
                        blockId,
                        wireTarget,
                        0,
                        InteractionHand.MAIN_HAND,
                        now
                );
            }
        }

        return InteractionResult.FAIL;
    }

    public synchronized boolean onVerifiedPlace(Minecraft mc, VerifiedPlaceS2C resp) {
        long failureCooldownMs = PrinterSettings.get().placeCooldownTicks() * 50L;
        EasyPlacePendingTracker.PendingRequest pending = tracker.complete(
                resp.requestId(),
                resp.status() == PlaceStatus.SUCCESS,
                System.currentTimeMillis(),
                failureCooldownMs
        );
        if (pending == null) {
            return false;
        }
        OptimisticBlockPlacementTracker.get().completeSingle(mc, resp.requestId(), resp.status() == PlaceStatus.SUCCESS);
        handlePlacementOutcome(mc, pending, resp.status());
        return true;
    }

    public synchronized boolean onSwapAndPlace(Minecraft mc, SwapAndPlaceS2C resp) {
        boolean success = resp.swapStatus() == SwapStatus.SUCCESS && resp.placeStatus() == PlaceStatus.SUCCESS;
        long failureCooldownMs = PrinterSettings.get().placeCooldownTicks() * 50L;
        EasyPlacePendingTracker.PendingRequest pending = tracker.complete(
                resp.requestId(),
                success,
                System.currentTimeMillis(),
                failureCooldownMs
        );
        if (pending == null) {
            return false;
        }
        OptimisticBlockPlacementTracker.get().completeSingle(mc, resp.requestId(), success);
        handlePlacementOutcome(mc, pending, resp.placeStatus());
        return true;
    }

    public synchronized void onClientTick(Minecraft mc) {
        for (int expiredId : tracker.pruneExpiredAndReturnIds(
                System.currentTimeMillis(),
                EasyPlacePendingTracker.DEFAULT_TIMEOUT_MS
        )) {
            OptimisticBlockPlacementTracker.get().rollbackRequest(mc, expiredId);
        }
    }

    public synchronized void clear() {
        tracker.clear();
        notifiedUnsupportedIds.clear();
    }

    private void handlePlacementOutcome(
            Minecraft mc,
            EasyPlacePendingTracker.PendingRequest pending,
            PlaceStatus status
    ) {
        if (status == PlaceStatus.SUCCESS) {
            if (mc.level != null) {
                BlockPos pos = new BlockPos(pending.pos().x(), pending.pos().y(), pending.pos().z());
                playPlacementSound(mc.level, pos, pending.blockId());
                Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
                if (schematicWorld != null) {
                    SignTextSyncPlanner.get().trySync(mc, mc.level, schematicWorld, pos);
                }
            }
            return;
        }
        if (status == PlaceStatus.UNKNOWN_BLOCK) {
            PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedBlock(pending.blockId());
        } else if (status == PlaceStatus.UNKNOWN_ITEM) {
            PrinterServerGuard.get().compatFilter().markRuntimeUnsupportedItem(pending.itemId());
        }
    }

    private static void playPlacementSound(ClientLevel level, BlockPos pos, String blockId) {
        Identifier id = Identifier.tryParse(blockId);
        Block block = id != null ? BuiltInRegistries.BLOCK.getOptional(id).orElse(null) : null;
        BlockState state = block != null ? block.defaultBlockState() : level.getBlockState(pos);
        SoundType soundType = state.getSoundType();
        level.playLocalSound(
                pos.getX() + 0.5,
                pos.getY() + 0.5,
                pos.getZ() + 0.5,
                soundType.getPlaceSound(),
                SoundSource.BLOCKS,
                (soundType.getVolume() + 1.0F) / 2.0F,
                soundType.getPitch() * 0.8F,
                false
        );
    }

    private InteractionResult sendVerifiedPlace(
            Minecraft mc,
            LocalPlayer player,
            byte hotbarSlot,
            int targetOuterSlot,
            byte flags,
            WireBlockPos wirePos,
            String itemId,
            String blockId,
            WireBlockState wireTarget,
            int effectiveDelta,
            InteractionHand swingHand,
            long now
    ) {
        int reqId = tracker.nextRequestId();
        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                reqId, wirePos, targetOuterSlot, -1, effectiveDelta, false, itemId, blockId, now
        ));
        ClientPlayNetworking.send(new PrinterPayloads.VerifiedPlaceC2SPayload(
                new VerifiedPlaceC2S(reqId, hotbarSlot, wirePos, itemId, blockId, wireTarget, flags)
        ));
        OptimisticBlockPlacementTracker.get().predictSingle(mc, reqId, itemId, wirePos, wireTarget, now);
        swingHandIfEnabled(player, swingHand);
        return InteractionResult.SUCCESS;
    }

    private InteractionResult sendSwapAndPlace(
            Minecraft mc,
            LocalPlayer player,
            SlotRef sourceSlot,
            int sourceOuterSlot,
            byte destHotbar,
            WireBlockPos wirePos,
            String itemId,
            String blockId,
            WireBlockState wireTarget,
            int effectiveDelta,
            long now
    ) {
        int reqId = tracker.nextRequestId();
        tracker.register(new EasyPlacePendingTracker.PendingRequest(
                reqId, wirePos, destHotbar, sourceOuterSlot, effectiveDelta, true, itemId, blockId, now
        ));
        ClientPlayNetworking.send(new PrinterPayloads.SwapAndPlaceC2SPayload(
                new SwapAndPlaceC2S(reqId, sourceSlot, destHotbar, wirePos, itemId, wireTarget, (byte) 0)
        ));
        OptimisticBlockPlacementTracker.get().predictSingle(mc, reqId, itemId, wirePos, wireTarget, now);
        swingHandIfEnabled(player, InteractionHand.MAIN_HAND);
        return InteractionResult.SUCCESS;
    }

    private boolean hasUsableStack(
            ItemStack stack,
            Item item,
            boolean requireEmptyShulker,
            Predicate<WireItemStack> itemFilter,
            int expectedDelta,
            int outerSlot,
            boolean creative
    ) {
        if (!matchesStack(stack, item, requireEmptyShulker, itemFilter, creative ? 1 : expectedDelta)) {
            return false;
        }
        if (creative) {
            return true;
        }
        int available = stack.getCount() - tracker.pendingConsumptionForOuterSlot(outerSlot);
        return available >= expectedDelta;
    }

    private static boolean matchesStack(
            ItemStack stack,
            Item item,
            boolean requireEmptyShulker,
            Predicate<WireItemStack> itemFilter,
            int minCount
    ) {
        if (stack.isEmpty() || !stack.is(item) || stack.getCount() < minCount) {
            return false;
        }
        if (!requireEmptyShulker) {
            return true;
        }
        return itemFilter.test(ClientWireConverter.toWireItemStack(stack, true));
    }

    private int chooseHotbarDestination(
            Inventory inv,
            int selectedSlot,
            boolean mustFitInsideShulker,
            int excludedOuterSlot
    ) {
        if (isValidHotbarDestination(inv, selectedSlot, true, mustFitInsideShulker, excludedOuterSlot)) {
            return selectedSlot;
        }
        for (int h = 0; h < PrinterConstants.HOTBAR_SLOT_COUNT; h++) {
            if (isValidHotbarDestination(inv, h, true, mustFitInsideShulker, excludedOuterSlot)) {
                return h;
            }
        }
        if (isValidHotbarDestination(inv, selectedSlot, false, mustFitInsideShulker, excludedOuterSlot)) {
            return selectedSlot;
        }
        int printerHotbar = ClientPrinterStateEngine.get().printerHotbarSlot();
        if (mustFitInsideShulker
                && isValidHotbarDestination(inv, printerHotbar, false, true, excludedOuterSlot)) {
            return printerHotbar;
        }
        for (int h = 0; h < PrinterConstants.HOTBAR_SLOT_COUNT; h++) {
            if (isValidHotbarDestination(inv, h, false, mustFitInsideShulker, excludedOuterSlot)) {
                return h;
            }
        }
        return -1;
    }

    private boolean isValidHotbarDestination(
            Inventory inv,
            int hotbarSlot,
            boolean requireEmpty,
            boolean mustFitInsideShulker,
            int excludedOuterSlot
    ) {
        if (hotbarSlot < 0 || hotbarSlot >= PrinterConstants.HOTBAR_SLOT_COUNT) {
            return false;
        }
        if (hotbarSlot == excludedOuterSlot || tracker.isOuterSlotBusy(hotbarSlot)) {
            return false;
        }
        ItemStack stack = inv.getItem(hotbarSlot);
        if (requireEmpty && !stack.isEmpty()) {
            return false;
        }
        if (mustFitInsideShulker && !canFitInsideShulker(stack)) {
            return false;
        }
        return true;
    }

    private static boolean canFitInsideShulker(ItemStack stack) {
        if (stack.isEmpty()) {
            return true;
        }
        return !ClientWireConverter.isShulkerBoxItem(stack) && stack.getItem().canFitInsideContainerItems();
    }

    private static @Nullable BlockPos resolveTargetPos(
            Minecraft mc,
            ClientLevel clientLevel,
            LocalPlayer player,
            boolean allowPlacementPosOverride
    ) {
        if (allowPlacementPosOverride) {
            BlockPos overridePos = Registry.BLOCK_PLACEMENT_POSITION_HANDLER.getCurrentPlacementPosition();
            if (overridePos != null) {
                return overridePos;
            }
        }
        double reach = WorldUtils.getValidBlockRange(mc);
        RayTraceUtils.RayTraceWrapper traceWrapper;
        if (Configs.Generic.EASY_PLACE_FIRST.getBooleanValue()) {
            Entity entity = allowPlacementPosOverride && mc.getCameraEntity() != null
                    ? mc.getCameraEntity()
                    : player;
            boolean includeFluids = Configs.InfoOverlays.INFO_OVERLAYS_TARGET_FLUIDS.getBooleanValue();
            traceWrapper = RayTraceUtils.getGenericTrace(clientLevel, entity, reach, true, includeFluids, false);
        } else {
            traceWrapper = RayTraceUtils.getFurthestSchematicWorldTraceBeforeVanilla(clientLevel, player, reach);
        }
        if (traceWrapper != null
                && traceWrapper.getHitType() == RayTraceUtils.RayTraceWrapper.HitType.SCHEMATIC_BLOCK
                && traceWrapper.getBlockHitResult() != null) {
            return traceWrapper.getBlockHitResult().getBlockPos();
        }
        return null;
    }

    private static void swingHandIfEnabled(LocalPlayer player, InteractionHand hand) {
        if (Configs.Generic.EASY_PLACE_SWING_HAND.getBooleanValue()) {
            ClientPlatformAdapter.get().swingHand(player, hand);
        }
    }

    private void notifyUnsupportedOnce(Minecraft mc, String id) {
        if (notifiedUnsupportedIds.add(id)) {
            Component msg = Component.literal("[PWT Printer] 服务端 26.1.2 不支持方块 '" + id + "'，已跳过");
            ClientPlatformAdapter.get().showOverlayMessage(mc, msg, false);
        }
    }
}
