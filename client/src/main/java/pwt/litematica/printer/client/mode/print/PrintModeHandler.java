package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import pwt.litematica.printer.client.config.PrinterMode;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ModeHandler;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.logic.StrippableBlocksCatalog;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Main {@code Print} mode handler (Phase 4 & Phase 5.1).
 * Never breaks wrong or extra blocks automatically; skips unsupported higher-version
 * blocks/items gracefully; coordinates floating candles, automated interactions,
 * water/ice placement, sign text sync, and topological {@code VerifiedMultiPlace} batching.
 */
public final class PrintModeHandler implements ModeHandler {
    private static final Set<Block> NON_DIRECT_PLACEABLE_BLOCKS = Set.of(
            Blocks.AIR,
            Blocks.CAVE_AIR,
            Blocks.VOID_AIR,
            Blocks.WATER,
            Blocks.LAVA,
            Blocks.BUBBLE_COLUMN,
            Blocks.MOVING_PISTON,
            Blocks.PISTON_HEAD,
            Blocks.NETHER_PORTAL,
            Blocks.END_PORTAL,
            Blocks.END_GATEWAY,
            Blocks.FIRE,
            Blocks.SOUL_FIRE,
            Blocks.FROSTED_ICE
    );

    private static final Map<Block, Block> DEAD_CORAL_TO_LIVE = Map.ofEntries(
            Map.entry(Blocks.DEAD_TUBE_CORAL_BLOCK, Blocks.TUBE_CORAL_BLOCK),
            Map.entry(Blocks.DEAD_BRAIN_CORAL_BLOCK, Blocks.BRAIN_CORAL_BLOCK),
            Map.entry(Blocks.DEAD_BUBBLE_CORAL_BLOCK, Blocks.BUBBLE_CORAL_BLOCK),
            Map.entry(Blocks.DEAD_FIRE_CORAL_BLOCK, Blocks.FIRE_CORAL_BLOCK),
            Map.entry(Blocks.DEAD_HORN_CORAL_BLOCK, Blocks.HORN_CORAL_BLOCK),
            Map.entry(Blocks.DEAD_TUBE_CORAL, Blocks.TUBE_CORAL),
            Map.entry(Blocks.DEAD_BRAIN_CORAL, Blocks.BRAIN_CORAL),
            Map.entry(Blocks.DEAD_BUBBLE_CORAL, Blocks.BUBBLE_CORAL),
            Map.entry(Blocks.DEAD_FIRE_CORAL, Blocks.FIRE_CORAL),
            Map.entry(Blocks.DEAD_HORN_CORAL, Blocks.HORN_CORAL),
            Map.entry(Blocks.DEAD_TUBE_CORAL_FAN, Blocks.TUBE_CORAL_FAN),
            Map.entry(Blocks.DEAD_BRAIN_CORAL_FAN, Blocks.BRAIN_CORAL_FAN),
            Map.entry(Blocks.DEAD_BUBBLE_CORAL_FAN, Blocks.BUBBLE_CORAL_FAN),
            Map.entry(Blocks.DEAD_FIRE_CORAL_FAN, Blocks.FIRE_CORAL_FAN),
            Map.entry(Blocks.DEAD_HORN_CORAL_FAN, Blocks.HORN_CORAL_FAN),
            Map.entry(Blocks.DEAD_TUBE_CORAL_WALL_FAN, Blocks.TUBE_CORAL_WALL_FAN),
            Map.entry(Blocks.DEAD_BRAIN_CORAL_WALL_FAN, Blocks.BRAIN_CORAL_WALL_FAN),
            Map.entry(Blocks.DEAD_BUBBLE_CORAL_WALL_FAN, Blocks.BUBBLE_CORAL_WALL_FAN),
            Map.entry(Blocks.DEAD_FIRE_CORAL_WALL_FAN, Blocks.FIRE_CORAL_WALL_FAN),
            Map.entry(Blocks.DEAD_HORN_CORAL_WALL_FAN, Blocks.HORN_CORAL_WALL_FAN)
    );

    private static final Map<Block, Block> NON_ITEM_PLANT_TO_HEAD = Map.of(
            Blocks.BIG_DRIPLEAF_STEM, Blocks.BIG_DRIPLEAF,
            Blocks.BAMBOO_SAPLING, Blocks.BAMBOO,
            Blocks.KELP_PLANT, Blocks.KELP,
            Blocks.WEEPING_VINES_PLANT, Blocks.WEEPING_VINES,
            Blocks.TWISTING_VINES_PLANT, Blocks.TWISTING_VINES,
            Blocks.CAVE_VINES_PLANT, Blocks.CAVE_VINES
    );

    private final TimeBudgetedAreaScanner scanner = new TimeBudgetedAreaScanner();
    private final PlacementBatchPlanner batchPlanner = new PlacementBatchPlanner();
    private final FloatingCandlePlanner floatingCandlePlanner = new FloatingCandlePlanner();
    private final Set<String> notifiedUnsupportedIds = ConcurrentHashMap.newKeySet();

    @Override
    public PrinterMode mode() {
        return PrinterMode.PRINT;
    }

    @Override
    public void onActivate(Minecraft mc) {
        scanner.reset();
        batchPlanner.clear();
        floatingCandlePlanner.reset();
        SignTextSyncPlanner.get().clear();
        notifiedUnsupportedIds.clear();
    }

    @Override
    public void onDeactivate(Minecraft mc) {
        scanner.reset();
        batchPlanner.clear();
        floatingCandlePlanner.reset();
        SignTextSyncPlanner.get().clear();
    }

    @Override
    public void onTick(Minecraft mc) {
        ClientLevel clientLevel = mc.level;
        LocalPlayer player = mc.player;
        if (clientLevel == null || player == null) {
            return;
        }
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        Level schematicWorld = platform.getSchematicWorld();
        if (schematicWorld == null) {
            return;
        }
        ClientPrinterStateEngine engine = ClientPrinterStateEngine.get();
        if (!engine.canScheduleNewRequests()) {
            return;
        }

        PrinterSettings settings = PrinterSettings.get();
        ScanBox reachBox = TimeBudgetedAreaScanner.buildReachBox(player, settings.reachDistance());
        if (reachBox == null) {
            return;
        }
        List<ScanBox> activeBoxes = TimeBudgetedAreaScanner.intersectWithReachAndLayer(
                platform.getSchematicPlacementBoxes(),
                reachBox,
                settings.respectRenderLayer(),
                platform
        );
        if (activeBoxes.isEmpty()) {
            floatingCandlePlanner.cleanupCompletedTempSupports(
                    mc, clientLevel, schematicWorld, player, reachBox, settings.reachDistance()
            );
            return;
        }

        long scanDeadline = TimeBudgetedAreaScanner.computeDeadlineNanos(settings.scanTimeBudgetMs());
        floatingCandlePlanner.refreshScope(clientLevel, schematicWorld, reachBox, platform);
        floatingCandlePlanner.executeInReach(mc, clientLevel, schematicWorld, player, reachBox, settings.reachDistance(), platform);

        batchPlanner.clear();
        var compat = PrinterServerGuard.get().compatFilter();
        int maxCandidatesPerTick = Math.max(
                64,
                Math.max(settings.multiPlaceBatchSize() * 4, engine.remainingActionBudgetThisTick())
        );

        scanner.scanWithDeadline(player, settings.reachDistance(), activeBoxes, scanDeadline, TimeBudgetedAreaScanner.ScanOrder.BOTTOM_UP, pos -> {
            if (!engine.canScheduleNewRequests() || batchPlanner.size() >= maxCandidatesPerTick) {
                return false;
            }
            if (!platform.isSchematicBlock(pos)) {
                return true;
            }
            if (settings.respectRenderLayer() && !platform.isPositionWithinRenderLayer(pos)) {
                return true;
            }
            BlockState schemState = schematicWorld.getBlockState(pos);
            if (schemState.isAir()) {
                return true;
            }
            BlockState worldState = clientLevel.getBlockState(pos);
            if (worldState.equals(schemState)) {
                SignTextSyncPlanner.get().trySync(mc, clientLevel, schematicWorld, pos);
                return true;
            }
            if (!compat.isBlockSupported(schemState.getBlock())) {
                notifyUnsupportedOnce(mc, platform, ClientWireConverter.getBlockId(schemState.getBlock()));
                return true;
            }

            // Sign text synchronization when the matching sign block already exists.
            if (worldState.is(schemState.getBlock())) {
                SignTextSyncPlanner.get().trySync(mc, clientLevel, schematicWorld, pos);
            }

            // 1. Automated interactions (default all false).
            if (AutoInteractPlanner.tryHandle(mc, clientLevel, player, pos, worldState, schemState)) {
                return engine.canScheduleNewRequests();
            }

            // 2. Water/Lava buckets & Ice-to-Water placement.
            if (WaterAndIcePlanner.tryHandle(mc, clientLevel, player, pos, worldState, schemState)) {
                return engine.canScheduleNewRequests();
            }

            // 3. Skip non-direct-placeable blocks & secondary halves of multi-block structures.
            Block targetBlock = schemState.getBlock();
            if (NON_DIRECT_PLACEABLE_BLOCKS.contains(targetBlock)) {
                return true;
            }
            if (targetBlock instanceof BedBlock && schemState.getValue(BedBlock.PART) != BedPart.FOOT) {
                return true;
            }
            if (targetBlock instanceof DoorBlock && schemState.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER) {
                return true;
            }
            if (targetBlock instanceof DoublePlantBlock && schemState.getValue(DoublePlantBlock.HALF) != DoubleBlockHalf.LOWER) {
                return true;
            }

            // 4. Floating candle column constraint: defer blocks beneath incomplete floating candles.
            if (floatingCandlePlanner.isBlockedForNormalPlacement(clientLevel, pos, schemState)) {
                return true;
            }

            WireBlockPos wirePos = ClientWireConverter.toWireBlockPos(pos);
            if (engine.isPosPendingOrCooldown(wirePos)) {
                return true;
            }

            // 5. Compute stacking delta or standard replaceability (never auto-break wrong/extra blocks!).
            ClientMultiItemRules.StackPlan stackPlan = ClientMultiItemRules.evaluate(worldState, schemState);
            if (stackPlan.isMultiItem()) {
                if (!stackPlan.valid() || stackPlan.delta() <= 0) {
                    return true;
                }
                if (!worldState.is(targetBlock) && !worldState.isAir() && !worldState.canBeReplaced()) {
                    return true;
                }
            } else {
                if (!worldState.isAir() && !worldState.canBeReplaced()) {
                    return true;
                }
            }

            Block placementBlock = targetBlock;
            BlockState placementState = schemState;
            if (targetBlock instanceof CandleCakeBlock) {
                if (!compat.isBlockSupported(Blocks.CAKE)) {
                    return true;
                }
                placementBlock = Blocks.CAKE;
                placementState = Blocks.CAKE.defaultBlockState();
            } else if (targetBlock instanceof FlowerPotBlock potBlock && potBlock.getPotted() != Blocks.AIR) {
                if (!compat.isBlockSupported(Blocks.FLOWER_POT)) {
                    return true;
                }
                placementBlock = Blocks.FLOWER_POT;
                placementState = Blocks.FLOWER_POT.defaultBlockState();
            } else if (targetBlock == Blocks.WATER_CAULDRON
                    || targetBlock == Blocks.LAVA_CAULDRON
                    || targetBlock == Blocks.POWDER_SNOW_CAULDRON) {
                if (!compat.isBlockSupported(Blocks.CAULDRON)) {
                    return true;
                }
                placementBlock = Blocks.CAULDRON;
                placementState = Blocks.CAULDRON.defaultBlockState();
            } else if (NON_ITEM_PLANT_TO_HEAD.containsKey(targetBlock)) {
                Block headBlock = NON_ITEM_PLANT_TO_HEAD.get(targetBlock);
                if (!compat.isBlockSupported(headBlock)) {
                    return true;
                }
                placementBlock = headBlock;
                placementState = targetBlock == Blocks.BIG_DRIPLEAF_STEM
                        ? headBlock.withPropertiesOf(schemState)
                        : headBlock.defaultBlockState();
            } else if (settings.autoTillFarmland() && targetBlock == Blocks.FARMLAND) {
                if (!compat.isBlockSupported(Blocks.DIRT)) {
                    return true;
                }
                placementBlock = Blocks.DIRT;
                placementState = Blocks.DIRT.defaultBlockState();
            } else if (settings.autoPathShovelTop() && platform.isDirtPathBlock(targetBlock)) {
                if (!compat.isBlockSupported(Blocks.DIRT)) {
                    return true;
                }
                placementBlock = Blocks.DIRT;
                placementState = Blocks.DIRT.defaultBlockState();
            } else if (settings.autoStripLogs()
                    && !player.hasInfiniteMaterials()
                    && targetBlock.asItem() != Items.AIR
                    && StrippableBlocksCatalog.getUnstrippedBlockId(ClientWireConverter.getBlockId(targetBlock)).isPresent()
                    && !AutoInteractPlanner.hasItemAvailable(
                            engine.optimisticSnapshot(), ClientWireConverter.getItemId(targetBlock.asItem()))) {
                Optional<String> unstrippedIdOpt = StrippableBlocksCatalog.getUnstrippedBlockId(
                        ClientWireConverter.getBlockId(targetBlock)
                );
                if (unstrippedIdOpt.isPresent()) {
                    Block unstrippedBlock = ClientWireConverter.resolveBlock(unstrippedIdOpt.get()).orElse(null);
                    if (unstrippedBlock != null && compat.isBlockSupported(unstrippedBlock)) {
                        Item unstrippedItem = unstrippedBlock.asItem();
                        if (unstrippedItem != Items.AIR
                                && compat.isItemSupported(unstrippedItem)
                                && AutoInteractPlanner.hasItemAvailable(
                                        engine.optimisticSnapshot(), ClientWireConverter.getItemId(unstrippedItem))
                                && ToolEvaluator.findMatchingTool(
                                        player, engine.optimisticSnapshot(), engine.toolHotbarSlot(), platform::isAxe) != null) {
                            placementBlock = unstrippedBlock;
                            placementState = unstrippedBlock.withPropertiesOf(schemState);
                        }
                    }
                }
            } else if (settings.autoCarvePumpkin()
                    && targetBlock == Blocks.CARVED_PUMPKIN
                    && !player.hasInfiniteMaterials()
                    && !AutoInteractPlanner.hasItemAvailable(engine.optimisticSnapshot(), "minecraft:carved_pumpkin")
                    && compat.isBlockSupported(Blocks.PUMPKIN)
                    && AutoInteractPlanner.hasItemAvailable(engine.optimisticSnapshot(), "minecraft:pumpkin")
                    && ToolEvaluator.findMatchingTool(
                            player,
                            engine.optimisticSnapshot(),
                            engine.toolHotbarSlot(),
                            stack -> "minecraft:shears".equals(ClientWireConverter.getItemId(stack.getItem()))) != null) {
                placementBlock = Blocks.PUMPKIN;
                placementState = Blocks.PUMPKIN.defaultBlockState();
            } else if (settings.autoBonemealCrops()
                    && AutoInteractPlanner.getShortPlantForTallTarget(targetBlock) != null) {
                Block shortBlock = AutoInteractPlanner.getShortPlantForTallTarget(targetBlock);
                if (worldState.is(shortBlock)) {
                    if (targetBlock.asItem() == Items.AIR
                            || (!player.hasInfiniteMaterials()
                                && !AutoInteractPlanner.hasItemAvailable(
                                        engine.optimisticSnapshot(),
                                        ClientWireConverter.getItemId(targetBlock.asItem())))) {
                        return true;
                    }
                } else if (targetBlock == Blocks.TALL_SEAGRASS) {
                    if (!compat.isBlockSupported(shortBlock)
                            || !worldState.getFluidState().is(FluidTags.WATER)
                            || !worldState.getFluidState().isSource()
                            || !OptimisticBlockPlacementTracker.get().getConfirmedBlockState(clientLevel, pos.above()).is(Blocks.WATER)) {
                        return true;
                    }
                    placementBlock = shortBlock;
                    placementState = shortBlock.defaultBlockState();
                } else {
                    Item tallItem = targetBlock.asItem();
                    Item shortItem = shortBlock.asItem();
                    var confirmedLevel = OptimisticBlockPlacementTracker.get().confirmedLevelView(clientLevel);
                    if (!player.hasInfiniteMaterials()
                            && compat.isBlockSupported(shortBlock)
                            && (tallItem == Items.AIR || !AutoInteractPlanner.hasItemAvailable(
                                    engine.optimisticSnapshot(), ClientWireConverter.getItemId(tallItem)))
                            && shortItem != Items.AIR
                            && AutoInteractPlanner.hasItemAvailable(
                                    engine.optimisticSnapshot(), ClientWireConverter.getItemId(shortItem))
                            && AutoInteractPlanner.hasItemAvailable(
                                    engine.optimisticSnapshot(), "minecraft:bone_meal")
                            && confirmedLevel.getBlockState(pos.above()).isAir()
                            && shortBlock.defaultBlockState().canSurvive(confirmedLevel, pos)) {
                        placementBlock = shortBlock;
                        placementState = shortBlock.defaultBlockState();
                    }
                }
            } else if (settings.interactDeadCoralWithLive() && DEAD_CORAL_TO_LIVE.containsKey(targetBlock)) {
                Block liveBlock = DEAD_CORAL_TO_LIVE.get(targetBlock);
                if (liveBlock != null && compat.isBlockSupported(liveBlock)) {
                    placementBlock = liveBlock;
                    placementState = liveBlock.withPropertiesOf(schemState);
                }
            }

            // 6. Gravity block support check: skip placing falling blocks when the confirmed block below cannot support them.
            if (settings.printGravityBlockCheck()
                    && placementBlock instanceof FallingBlock
                    && FallingBlock.isFree(OptimisticBlockPlacementTracker.get().getConfirmedBlockState(clientLevel, pos.below()))) {
                return true;
            }

            Item item = placementBlock.asItem();
            if (item == Items.AIR || !compat.isItemSupported(item)) {
                return true;
            }

            // 7. Attachment & survival check (top, bottom, and side faces) before attempting placement.
            if (!ClientPlacementSupportCheck.canPlace(clientLevel, pos, placementState, item)) {
                return true;
            }

            String itemId = ClientWireConverter.getItemId(item);
            String blockId = ClientWireConverter.getBlockId(placementBlock);
            WireBlockState wireTarget = ClientWireConverter.toWireBlockState(placementState);
            boolean requireEmptyShulker = settings.emptyShulkerBoxOnly() && placementBlock instanceof ShulkerBoxBlock;

            batchPlanner.add(new PlacementBatchPlanner.Candidate(
                    pos.immutable(),
                    itemId,
                    blockId,
                    wireTarget,
                    stackPlan.delta(),
                    requireEmptyShulker
            ));
            return true;
        });

        batchPlanner.flush(mc);
    }

    private void notifyUnsupportedOnce(Minecraft mc, ClientPlatformAdapter platform, String id) {
        if (notifiedUnsupportedIds.add(id)) {
            Component msg = Component.literal("[PWT Printer] 服务端 26.1.2 不支持方块 '" + id + "'，已跳过");
            platform.showOverlayMessage(mc, msg, false);
        }
    }
}
