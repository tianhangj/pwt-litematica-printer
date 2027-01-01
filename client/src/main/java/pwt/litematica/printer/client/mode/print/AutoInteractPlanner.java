package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractCandleBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.CakeBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.CarvedPumpkinBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.portal.PortalShape;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.queue.PendingAction;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.client.state.MissingBlockTracker;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.CandleCakeCatalog;
import pwt.litematica.printer.common.logic.MissingItemTrackerCore;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireHand;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Automated block/item interactions for Print mode (optional interactions default to {@code false} in
 * {@link PrinterSettings}, while candle-on-cake insertion is always enabled), routed through
 * {@code VerifiedInteract} with {@link ExplosionSafetyGuard}.
 */
public final class AutoInteractPlanner {
    private static final Direction[] ALL_DIRECTIONS = Direction.values();
    private static final Map<Block, Block> TALL_TO_SHORT_BONEMEAL_PLANTS = Map.of(
            Blocks.TALL_GRASS, Blocks.SHORT_GRASS,
            Blocks.LARGE_FERN, Blocks.FERN,
            Blocks.TALL_SEAGRASS, Blocks.SEAGRASS
    );

    private AutoInteractPlanner() {
    }

    static @Nullable Block getShortPlantForTallTarget(Block tallBlock) {
        return TALL_TO_SHORT_BONEMEAL_PLANTS.get(tallBlock);
    }

    private static boolean canGrowTallPlant(
            ClientLevel level,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState
    ) {
        Block expectedShort = getShortPlantForTallTarget(schemState.getBlock());
        if (expectedShort == null
                || !worldState.is(expectedShort)
                || !schemState.hasProperty(DoublePlantBlock.HALF)
                || schemState.getValue(DoublePlantBlock.HALF) != DoubleBlockHalf.LOWER) {
            return false;
        }
        BlockPos above = pos.above();
        if (!level.isInWorldBounds(above)) {
            return false;
        }
        var confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(level);
        if (expectedShort == Blocks.SEAGRASS) {
            return confirmed.getBlockState(above).is(Blocks.WATER);
        }
        return confirmed.getBlockState(above).isAir() && schemState.canSurvive(confirmed, pos);
    }

    public static boolean tryHandle(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState
    ) {
        PrinterSettings settings = PrinterSettings.get();
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (engine.isPosPendingOrCooldown(pos.getX(), pos.getY(), pos.getZ()) || !engine.canScheduleNewRequests()) {
            return false;
        }
        return tryHandleAlreadyChecked(mc, level, player, pos, worldState, schemState, settings, engine);
    }

    static boolean tryHandleAlreadyChecked(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            PrinterSettings settings,
            ClientPrinterStateEngine engine
    ) {
        if (tryPlaceCandleOnCake(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.cauldronFill() && tryCauldronInteract(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoLightNetherPortal() && tryLightPortal(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoIgnite() && tryIgnite(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoStripLogs() && tryStripLog(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoPathShovelTop() && tryFlattenDirtPath(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoTillFarmland() && tryTillFarmland(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoCarvePumpkin() && tryCarvePumpkin(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoBonemealCrops() && tryBonemeal(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoChargeRespawnAnchor() && tryChargeAnchor(mc, level, pos, worldState, schemState, engine)) {
            return true;
        }
        if (settings.autoPotPlants() && tryPotPlant(mc, level, player, pos, worldState, schemState, engine)) {
            return true;
        }
        return tryGenericStateInteract(mc, level, player, pos, worldState, schemState, settings, engine);
    }

    private static boolean tryCauldronInteract(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        Block worldBlock = worldState.getBlock();
        Block schemBlock = schemState.getBlock();
        if (!isCauldronFamily(worldBlock)
                || !isCauldronFamily(schemBlock)
                || worldState.equals(schemState)
                || player.isSecondaryUseActive()) {
            return false;
        }

        InventorySnapshot optimistic = engine.optimisticSnapshot();
        if (schemBlock == Blocks.LAVA_CAULDRON && worldBlock == Blocks.CAULDRON) {
            if (OptimisticBlockPlacementTracker.get().getConfirmedFluidState(level, pos.above()).is(FluidTags.WATER)) {
                return false;
            }
            if (!player.hasInfiniteMaterials() && !hasItemAvailable(optimistic, "minecraft:lava_bucket")) {
                recordMissingInteractItem(player, pos, optimistic, "minecraft:lava_bucket", MissingItemTrackerCore.RequirementKind.ANY);
                return false;
            }
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, "minecraft:lava_bucket",
                    (byte) 0, PendingAction.ExpectedInteractEffect.TRANSFORM_TO_BUCKET, ItemPredicates.ANY_NON_EMPTY, engine);
        }
        if (schemBlock == Blocks.POWDER_SNOW_CAULDRON && worldBlock == Blocks.CAULDRON
                && schemState.getValue(LayeredCauldronBlock.LEVEL) == LayeredCauldronBlock.MAX_FILL_LEVEL) {
            if (OptimisticBlockPlacementTracker.get().getConfirmedFluidState(level, pos.above()).is(FluidTags.WATER)) {
                return false;
            }
            if (!player.hasInfiniteMaterials() && !hasItemAvailable(optimistic, "minecraft:powder_snow_bucket")) {
                recordMissingInteractItem(player, pos, optimistic, "minecraft:powder_snow_bucket", MissingItemTrackerCore.RequirementKind.ANY);
                return false;
            }
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, "minecraft:powder_snow_bucket",
                    (byte) 0, PendingAction.ExpectedInteractEffect.TRANSFORM_TO_BUCKET, ItemPredicates.ANY_NON_EMPTY, engine);
        }
        if (schemBlock == Blocks.WATER_CAULDRON) {
            int targetLevel = schemState.getValue(LayeredCauldronBlock.LEVEL);
            int currentLevel = worldBlock == Blocks.WATER_CAULDRON ? worldState.getValue(LayeredCauldronBlock.LEVEL) : 0;
            if (worldBlock != Blocks.CAULDRON && worldBlock != Blocks.WATER_CAULDRON) {
                return false;
            }
            if (currentLevel < targetLevel) {
                if (targetLevel == LayeredCauldronBlock.MAX_FILL_LEVEL
                        && (player.hasInfiniteMaterials() || hasItemAvailable(optimistic, "minecraft:water_bucket"))) {
                    return sendInteract(mc, level, pos, worldState, WireDirection.UP, "minecraft:water_bucket",
                            (byte) 0, PendingAction.ExpectedInteractEffect.TRANSFORM_TO_BUCKET, ItemPredicates.ANY_NON_EMPTY, engine);
                }
                if (player.hasInfiniteMaterials() || hasMatchingItemAvailable(optimistic, "minecraft:potion", ItemPredicates.WATER_POTION)) {
                    return sendInteract(mc, level, pos, worldState, WireDirection.UP, "minecraft:potion",
                            (byte) 0, PendingAction.ExpectedInteractEffect.TRANSFORM_TO_GLASS_BOTTLE, ItemPredicates.WATER_POTION, engine);
                }
                if (targetLevel == LayeredCauldronBlock.MAX_FILL_LEVEL) {
                    recordMissingInteractItem(player, pos, optimistic, "minecraft:water_bucket", MissingItemTrackerCore.RequirementKind.ANY);
                } else {
                    recordMissingInteractItem(player, pos, optimistic, "minecraft:potion", MissingItemTrackerCore.RequirementKind.WATER_POTION);
                }
                return false;
            }
            if (currentLevel > targetLevel) {
                if (!player.hasInfiniteMaterials() && !hasItemAvailable(optimistic, "minecraft:glass_bottle")) {
                    recordMissingInteractItem(player, pos, optimistic, "minecraft:glass_bottle", MissingItemTrackerCore.RequirementKind.ANY);
                    return false;
                }
                return sendInteract(mc, level, pos, worldState, WireDirection.UP, "minecraft:glass_bottle",
                        (byte) 0, PendingAction.ExpectedInteractEffect.CONSUME_ONE, ItemPredicates.ANY_NON_EMPTY, engine);
            }
        }
        return false;
    }

    private static boolean tryLightPortal(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        if (!schemState.is(Blocks.NETHER_PORTAL) || !worldState.isAir()) {
            return false;
        }
        Direction.Axis axis = schemState.getValue(BlockStateProperties.HORIZONTAL_AXIS);
        if (PortalShape.findEmptyPortalShape(level, pos, axis).isEmpty()) {
            return false;
        }
        var confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(level);
        // Obsidian frame sits below or beside the portal air cell.
        BlockPos[] frameNeighbors = {
                pos.below(),
                pos.above(),
                pos.relative(axis == Direction.Axis.X ? Direction.EAST : Direction.SOUTH),
                pos.relative(axis == Direction.Axis.X ? Direction.WEST : Direction.NORTH)
        };
        for (BlockPos framePos : frameNeighbors) {
            BlockState frameState = confirmed.getBlockState(framePos);
            if (frameState.is(Blocks.OBSIDIAN)) {
                WireDirection face = ClientWireConverter.toWireDirection(Direction.UP);
                for (Direction d : ALL_DIRECTIONS) {
                    if (framePos.relative(d).equals(pos)) {
                        face = ClientWireConverter.toWireDirection(d);
                        break;
                    }
                }
                return useIgniter(mc, level, player, framePos, frameState, face, engine);
            }
        }
        return false;
    }

    private static boolean tryIgnite(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        if ((schemState.is(Blocks.FIRE) || schemState.is(Blocks.SOUL_FIRE)) && worldState.isAir()) {
            BlockPos below = pos.below();
            BlockState belowState = OptimisticBlockPlacementTracker.get().getConfirmedBlockState(level, below);
            if (!belowState.isAir()) {
                return useIgniter(mc, level, player, below, belowState, WireDirection.UP, engine);
            }
            return false;
        }
        if ((worldState.getBlock() instanceof AbstractCandleBlock || worldState.getBlock() instanceof CampfireBlock)
                && worldState.is(schemState.getBlock())
                && worldState.hasProperty(AbstractCandleBlock.LIT)
                && !worldState.getValue(AbstractCandleBlock.LIT)
                && schemState.getValue(AbstractCandleBlock.LIT)
                && (!worldState.hasProperty(BlockStateProperties.WATERLOGGED)
                || !worldState.getValue(BlockStateProperties.WATERLOGGED))) {
            return useIgniter(mc, level, player, pos, worldState, WireDirection.UP, engine);
        }
        return false;
    }

    private static boolean tryStripLog(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        if (!platform.isStrippableLogPair(worldState.getBlock(), schemState.getBlock())) {
            return false;
        }
        if (worldState.hasProperty(BlockStateProperties.AXIS) && schemState.hasProperty(BlockStateProperties.AXIS)
                && worldState.getValue(BlockStateProperties.AXIS) != schemState.getValue(BlockStateProperties.AXIS)) {
            return false;
        }
        byte toolHotbar = engine.toolHotbarSlot();
        ToolEvaluator.ToolCandidate axe = ToolEvaluator.findMatchingTool(
                player, engine.optimisticSnapshot(), toolHotbar, platform::isAxe
        );
        if (axe != null) {
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, axe.itemId(),
                    (byte) 0, PendingAction.ExpectedInteractEffect.DAMAGE_ONE, axe.durabilityPredicate(), engine);
        }
        if (player.hasInfiniteMaterials()) {
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, "minecraft:iron_axe",
                    (byte) 0, PendingAction.ExpectedInteractEffect.NONE, ItemPredicates.ANY_NON_EMPTY, engine);
        }
        return false;
    }

    private static boolean tryPlaceCandleOnCake(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        if (!worldState.is(Blocks.CAKE)
                || worldState.getValue(CakeBlock.BITES) != 0
                || !(schemState.getBlock() instanceof CandleCakeBlock)) {
            return false;
        }
        if (player.isSecondaryUseActive()) {
            return false;
        }
        String schemBlockId = ClientWireConverter.getBlockId(schemState.getBlock());
        Optional<String> candleItemOpt = CandleCakeCatalog.getCandleItemId(schemBlockId);
        if (candleItemOpt.isEmpty()) {
            return false;
        }
        String candleItemId = candleItemOpt.get();
        if (!PrinterServerGuard.get().compatFilter().isItemSupportedById(candleItemId)) {
            return false;
        }
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        if (!player.hasInfiniteMaterials() && !hasItemAvailable(optimistic, candleItemId)) {
            if (MissingBlockTracker.get().isWithinReach(player, pos)) {
                MissingBlockTracker.get().recordMissingFromOptimistic(
                        candleItemId, MissingItemTrackerCore.RequirementKind.ANY, optimistic
                );
            }
            return false;
        }
        return sendInteract(
                mc,
                level,
                pos,
                worldState,
                WireDirection.UP,
                candleItemId,
                (byte) 0,
                PendingAction.ExpectedInteractEffect.CONSUME_ONE,
                ItemPredicates.ANY_NON_EMPTY,
                engine
        );
    }

    private static boolean tryFlattenDirtPath(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        if (!platform.isFlattenableToPath(worldState.getBlock())
                || !platform.isDirtPathBlock(schemState.getBlock())
                || !OptimisticBlockPlacementTracker.get().getConfirmedBlockState(level, pos.above()).isAir()) {
            return false;
        }
        byte toolHotbar = engine.toolHotbarSlot();
        ToolEvaluator.ToolCandidate shovel = ToolEvaluator.findMatchingTool(
                player, engine.optimisticSnapshot(), toolHotbar, platform::isShovel
        );
        if (shovel != null) {
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, shovel.itemId(),
                    (byte) 0, PendingAction.ExpectedInteractEffect.DAMAGE_ONE, shovel.durabilityPredicate(), engine);
        }
        if (player.hasInfiniteMaterials()) {
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, "minecraft:iron_shovel",
                    (byte) 0, PendingAction.ExpectedInteractEffect.NONE, ItemPredicates.ANY_NON_EMPTY, engine);
        }
        return false;
    }

    private static boolean tryTillFarmland(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        if (!schemState.is(Blocks.FARMLAND)
                || !platform.isTillableToFarmland(worldState.getBlock())
                || !OptimisticBlockPlacementTracker.get().getConfirmedBlockState(level, pos.above()).isAir()) {
            return false;
        }
        byte toolHotbar = engine.toolHotbarSlot();
        ToolEvaluator.ToolCandidate hoe = ToolEvaluator.findMatchingTool(
                player, engine.optimisticSnapshot(), toolHotbar, platform::isHoe
        );
        if (hoe != null) {
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, hoe.itemId(),
                    (byte) 0, PendingAction.ExpectedInteractEffect.DAMAGE_ONE, hoe.durabilityPredicate(), engine);
        }
        if (player.hasInfiniteMaterials()) {
            return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, "minecraft:iron_hoe",
                    (byte) 0, PendingAction.ExpectedInteractEffect.NONE, ItemPredicates.ANY_NON_EMPTY, engine);
        }
        return false;
    }

    private static boolean tryCarvePumpkin(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        if (!worldState.is(Blocks.PUMPKIN) || !schemState.is(Blocks.CARVED_PUMPKIN)) {
            return false;
        }
        byte toolHotbar = engine.toolHotbarSlot();
        ToolEvaluator.ToolCandidate shears = ToolEvaluator.findMatchingTool(
                player, engine.optimisticSnapshot(), toolHotbar,
                stack -> ClientWireConverter.getItemId(stack.getItem()).equals("minecraft:shears")
        );
        Direction facing = schemState.getValue(CarvedPumpkinBlock.FACING);
        if (shears != null) {
            return sendInteract(mc, level, pos, worldState, ClientWireConverter.toWireDirection(facing),
                    toolHotbar, "minecraft:shears", (byte) 0, PendingAction.ExpectedInteractEffect.DAMAGE_ONE,
                    shears.durabilityPredicate(), engine);
        }
        if (player.hasInfiniteMaterials()) {
            return sendInteract(mc, level, pos, worldState, ClientWireConverter.toWireDirection(facing),
                    toolHotbar, "minecraft:shears", (byte) 0, PendingAction.ExpectedInteractEffect.NONE,
                    ItemPredicates.ANY_NON_EMPTY, engine);
        }
        return false;
    }

    private static boolean tryBonemeal(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        if (!(worldState.getBlock() instanceof BonemealableBlock bonemealable)) {
            return false;
        }
        boolean canGrow = false;
        boolean hasDirectPlacementAlternative = false;
        if (worldState.is(schemState.getBlock())) {
            IntegerProperty ageProp = findAgeProperty(worldState);
            canGrow = ageProp != null && worldState.getValue(ageProp) < schemState.getValue(ageProp);
        } else {
            Block expectedShort = getShortPlantForTallTarget(schemState.getBlock());
            if (expectedShort != null && canGrowTallPlant(level, pos, worldState, schemState)) {
                canGrow = true;
                Item tallItem = schemState.getBlock().asItem();
                if (tallItem != Items.AIR) {
                    hasDirectPlacementAlternative = hasItemAvailable(
                            engine.optimisticSnapshot(),
                            ClientWireConverter.getItemId(tallItem)
                    );
                }
            }
        }
        if (!canGrow) {
            return false;
        }
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        if (!player.hasInfiniteMaterials() && !hasItemAvailable(optimistic, "minecraft:bone_meal")) {
            if (!hasDirectPlacementAlternative) {
                recordMissingInteractItem(player, pos, optimistic, "minecraft:bone_meal", MissingItemTrackerCore.RequirementKind.ANY);
            }
            return false;
        }
        return sendInteract(mc, level, pos, worldState, WireDirection.UP, "minecraft:bone_meal",
                (byte) 0, PendingAction.ExpectedInteractEffect.CONSUME_ONE, ItemPredicates.ANY_NON_EMPTY, engine);
    }

    private static boolean tryChargeAnchor(
            Minecraft mc,
            ClientLevel level,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        if (!worldState.is(Blocks.RESPAWN_ANCHOR) || !schemState.is(Blocks.RESPAWN_ANCHOR)) {
            return false;
        }
        int cur = worldState.getValue(RespawnAnchorBlock.CHARGE);
        int target = schemState.getValue(RespawnAnchorBlock.CHARGE);
        if (cur >= target || cur >= RespawnAnchorBlock.MAX_CHARGES) {
            return false;
        }
        return sendInteract(mc, level, pos, worldState, WireDirection.UP, "minecraft:glowstone",
                (byte) 0, PendingAction.ExpectedInteractEffect.CONSUME_ONE, ItemPredicates.ANY_NON_EMPTY, engine);
    }

    private static boolean tryPotPlant(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            ClientPrinterStateEngine engine
    ) {
        if (!worldState.is(Blocks.FLOWER_POT) || !(schemState.getBlock() instanceof FlowerPotBlock potBlock)) {
            return false;
        }
        Block pottedBlock = potBlock.getPotted();
        if (pottedBlock == Blocks.AIR || player.isSecondaryUseActive()) {
            return false;
        }
        Item plantItem = pottedBlock.asItem();
        if (plantItem == Items.AIR || !(plantItem instanceof BlockItem blockItem) || blockItem.getBlock() != pottedBlock) {
            return false;
        }
        if (!PrinterServerGuard.get().compatFilter().isItemSupported(plantItem)) {
            return false;
        }
        String plantItemId = ClientWireConverter.getItemId(plantItem);
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        if (!player.hasInfiniteMaterials() && !hasItemAvailable(optimistic, plantItemId)) {
            if (MissingBlockTracker.get().isWithinReach(player, pos)) {
                MissingBlockTracker.get().recordMissingFromOptimistic(
                        plantItemId, MissingItemTrackerCore.RequirementKind.ANY, optimistic
                );
            }
            return false;
        }
        return sendInteract(
                mc,
                level,
                pos,
                worldState,
                WireDirection.UP,
                plantItemId,
                (byte) 0,
                PendingAction.ExpectedInteractEffect.CONSUME_ONE,
                ItemPredicates.ANY_NON_EMPTY,
                engine
        );
    }

    private static boolean tryGenericStateInteract(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos pos,
            BlockState worldState,
            BlockState schemState,
            PrinterSettings settings,
            ClientPrinterStateEngine engine
    ) {
        if (!worldState.is(schemState.getBlock())) {
            return false;
        }
        Block block = worldState.getBlock();

        if (settings.interactRepeater() && block instanceof RepeaterBlock
                && !worldState.getValue(RepeaterBlock.DELAY).equals(schemState.getValue(RepeaterBlock.DELAY))) {
            return sendEmptyHandToggle(mc, level, pos, worldState, engine);
        }
        if (settings.interactComparator() && block instanceof ComparatorBlock
                && worldState.getValue(ComparatorBlock.MODE) != schemState.getValue(ComparatorBlock.MODE)) {
            return sendEmptyHandToggle(mc, level, pos, worldState, engine);
        }
        if (settings.interactNoteBlock() && block instanceof NoteBlock
                && !worldState.getValue(NoteBlock.NOTE).equals(schemState.getValue(NoteBlock.NOTE))
                && OptimisticBlockPlacementTracker.get().getConfirmedBlockState(level, pos.above()).isAir()) {
            return sendEmptyHandToggle(mc, level, pos, worldState, engine);
        }
        if (settings.interactDaylightDetector() && block instanceof DaylightDetectorBlock
                && worldState.getValue(DaylightDetectorBlock.INVERTED) != schemState.getValue(DaylightDetectorBlock.INVERTED)) {
            return sendEmptyHandToggle(mc, level, pos, worldState, engine);
        }
        if (settings.interactOpenables()) {
            if (block instanceof DoorBlock && !worldState.is(Blocks.IRON_DOOR)
                    && worldState.getValue(DoorBlock.OPEN) != schemState.getValue(DoorBlock.OPEN)) {
                return sendEmptyHandToggle(mc, level, pos, worldState, engine);
            }
            if (block instanceof TrapDoorBlock && !worldState.is(Blocks.IRON_TRAPDOOR)
                    && worldState.getValue(TrapDoorBlock.OPEN) != schemState.getValue(TrapDoorBlock.OPEN)) {
                return sendEmptyHandToggle(mc, level, pos, worldState, engine);
            }
            if (block instanceof FenceGateBlock
                    && worldState.getValue(FenceGateBlock.OPEN) != schemState.getValue(FenceGateBlock.OPEN)) {
                return sendEmptyHandToggle(mc, level, pos, worldState, engine);
            }
            if (block instanceof LeverBlock
                    && worldState.getValue(LeverBlock.POWERED) != schemState.getValue(LeverBlock.POWERED)) {
                return sendEmptyHandToggle(mc, level, pos, worldState, engine);
            }
        }
        if (settings.interactExtinguishCandle()) {
            if (block instanceof AbstractCandleBlock
                    && worldState.getValue(AbstractCandleBlock.LIT)
                    && !schemState.getValue(AbstractCandleBlock.LIT)) {
                return sendEmptyHandToggle(mc, level, pos, worldState, engine);
            }
            if (block instanceof CampfireBlock
                    && worldState.getValue(CampfireBlock.LIT)
                    && !schemState.getValue(CampfireBlock.LIT)) {
                byte toolHotbar = engine.toolHotbarSlot();
                ToolEvaluator.ToolCandidate shovel = ToolEvaluator.findMatchingTool(
                        player, engine.optimisticSnapshot(), toolHotbar,
                        ClientPlatformAdapter.get()::isShovel
                );
                if (shovel != null) {
                    return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, shovel.itemId(),
                            (byte) 0, PendingAction.ExpectedInteractEffect.DAMAGE_ONE,
                            shovel.durabilityPredicate(), engine);
                }
                if (player.hasInfiniteMaterials()) {
                    return sendInteract(mc, level, pos, worldState, WireDirection.UP, toolHotbar, "minecraft:iron_shovel",
                            (byte) 0, PendingAction.ExpectedInteractEffect.NONE,
                            ItemPredicates.ANY_NON_EMPTY, engine);
                }
            }
        }
        if (settings.interactComposter() && block instanceof ComposterBlock
                && worldState.getValue(ComposterBlock.LEVEL) < schemState.getValue(ComposterBlock.LEVEL)
                && worldState.getValue(ComposterBlock.LEVEL) < ComposterBlock.MAX_LEVEL) {
            String compostItemId = findFirstCompostableItemId(player, engine.optimisticSnapshot());
            if (compostItemId == null && player.hasInfiniteMaterials()) {
                compostItemId = "minecraft:pumpkin_pie";
            }
            if (compostItemId != null) {
                return sendInteract(mc, level, pos, worldState, WireDirection.UP, compostItemId,
                        (byte) 0, PendingAction.ExpectedInteractEffect.CONSUME_ONE,
                        ItemPredicates.ANY_NON_EMPTY, engine);
            }
        }
        return false;
    }

    private static boolean useIgniter(
            Minecraft mc,
            ClientLevel level,
            LocalPlayer player,
            BlockPos targetPos,
            BlockState targetState,
            WireDirection face,
            ClientPrinterStateEngine engine
    ) {
        byte toolHotbar = engine.toolHotbarSlot();
        ToolEvaluator.ToolCandidate flint = ToolEvaluator.findMatchingTool(
                player, engine.optimisticSnapshot(), toolHotbar,
                stack -> "minecraft:flint_and_steel".equals(ClientWireConverter.getItemId(stack.getItem()))
        );
        if (flint != null) {
            return sendInteract(mc, level, targetPos, targetState, face, toolHotbar, "minecraft:flint_and_steel",
                    (byte) 0, PendingAction.ExpectedInteractEffect.DAMAGE_ONE, flint.durabilityPredicate(), engine);
        }
        return sendInteract(mc, level, targetPos, targetState, face, "minecraft:fire_charge",
                (byte) 0, PendingAction.ExpectedInteractEffect.CONSUME_ONE, ItemPredicates.ANY_NON_EMPTY, engine);
    }

    private static boolean sendEmptyHandToggle(
            Minecraft mc,
            ClientLevel level,
            BlockPos pos,
            BlockState worldState,
            ClientPrinterStateEngine engine
    ) {
        return sendInteract(
                mc,
                level,
                pos,
                worldState,
                WireDirection.UP,
                "",
                PrinterConstants.INTERACT_FLAG_EMPTY_HAND_BLOCK_USE,
                PendingAction.ExpectedInteractEffect.NONE,
                ItemPredicates.ANY_NON_EMPTY,
                engine
        );
    }

    private static boolean sendInteract(
            Minecraft mc,
            ClientLevel level,
            BlockPos pos,
            BlockState worldState,
            WireDirection face,
            String expectedItemId,
            byte flags,
            PendingAction.ExpectedInteractEffect effect,
            Predicate<WireItemStack> filter,
            ClientPrinterStateEngine engine
    ) {
        return sendInteract(
                mc,
                level,
                pos,
                worldState,
                face,
                engine.printerHotbarSlot(),
                expectedItemId,
                flags,
                effect,
                filter,
                engine
        );
    }

    private static boolean sendInteract(
            Minecraft mc,
            ClientLevel level,
            BlockPos pos,
            BlockState worldState,
            WireDirection face,
            byte hotbarSlot,
            String expectedItemId,
            byte flags,
            PendingAction.ExpectedInteractEffect effect,
            Predicate<WireItemStack> filter,
            ClientPrinterStateEngine engine
    ) {
        if (!ExplosionSafetyGuard.isSafeToInteract(level, pos, worldState, expectedItemId)) {
            return false;
        }
        byte finalFlags = PrinterSettings.get().preventIntentionalGameDesign()
                ? flags
                : (byte) (flags | PrinterConstants.INTERACT_FLAG_ALLOW_UNSAFE_EXPLOSIONS);
        return engine.scheduleInteract(
                mc,
                hotbarSlot,
                WireHand.MAIN_HAND,
                ClientWireConverter.toWireBlockPos(pos),
                face,
                expectedItemId,
                ClientWireConverter.toWireBlockState(worldState),
                finalFlags,
                effect,
                filter
        );
    }

    private static boolean isCauldronFamily(Block block) {
        return block == Blocks.CAULDRON
                || block == Blocks.WATER_CAULDRON
                || block == Blocks.LAVA_CAULDRON
                || block == Blocks.POWDER_SNOW_CAULDRON;
    }

    private static @Nullable IntegerProperty findAgeProperty(BlockState state) {
        for (Property<?> prop : state.getProperties()) {
            if (prop instanceof IntegerProperty intProp && "age".equals(prop.getName())) {
                return intProp;
            }
        }
        return null;
    }

    static boolean hasItemAvailable(InventorySnapshot snapshot, String itemId) {
        return hasMatchingItemAvailable(snapshot, itemId, ItemPredicates.ANY_NON_EMPTY);
    }

    private static boolean hasMatchingItemAvailable(
            InventorySnapshot snapshot,
            String itemId,
            Predicate<WireItemStack> filter
    ) {
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (snapshot == engine.optimisticSnapshot()) {
            return engine.hasMatchingItemAvailable(itemId, filter);
        }
        return snapshot.hasMatchingItem(itemId, filter);
    }

    private static void recordMissingInteractItem(
            LocalPlayer player,
            BlockPos pos,
            InventorySnapshot optimistic,
            String itemId,
            MissingItemTrackerCore.RequirementKind kind
    ) {
        if (MissingBlockTracker.get().isWithinReach(player, pos)) {
            MissingBlockTracker.get().recordMissingFromOptimistic(itemId, kind, optimistic);
        }
    }

    private static @Nullable String findFirstCompostableItemId(LocalPlayer player, InventorySnapshot snapshot) {
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        ToolEvaluator.ToolCandidate candidate = ToolEvaluator.findMatchingTool(
                player, snapshot, ClientPrinterStateEngine.get().printerHotbarSlot(), platform::isCompostable
        );
        return candidate != null ? candidate.itemId() : null;
    }
}
