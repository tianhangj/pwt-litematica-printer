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
import net.minecraft.world.level.block.SignBlock;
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
        floatingCandlePlanner.resetScanCache();
        SignTextSyncPlanner.get().clear();
        notifiedUnsupportedIds.clear();
    }

    @Override
    public void onDeactivate(Minecraft mc) {
        scanner.reset();
        batchPlanner.clear();
        floatingCandlePlanner.resetScanCache();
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
        double reachDistance = settings.reachDistance();
        ScanBox reachBox = TimeBudgetedAreaScanner.buildReachBox(player, reachDistance);
        if (reachBox == null) {
            return;
        }
        List<ScanBox> schematicBoxes = platform.getSchematicPlacementBoxes();
        List<ScanBox> activeBoxes = TimeBudgetedAreaScanner.intersectWithReachAndLayer(
                schematicBoxes,
                reachBox,
                settings.respectRenderLayer(),
                platform
        );
        if (activeBoxes.isEmpty()) {
            floatingCandlePlanner.cleanupCompletedTempSupports(
                    mc, clientLevel, schematicWorld, player, reachBox, reachDistance
            );
            return;
        }

        long scanDeadline = TimeBudgetedAreaScanner.computeDeadlineNanos(settings.scanTimeBudgetMs());
        floatingCandlePlanner.refreshScope(clientLevel, schematicWorld, reachBox, schematicBoxes, platform);
        floatingCandlePlanner.executeInReach(mc, clientLevel, schematicWorld, player, reachBox, reachDistance, platform);

        batchPlanner.clear();
        var compat = PrinterServerGuard.get().compatFilter();
        int maxCandidatesPerTick = Math.max(
                64,
                Math.max(settings.multiPlaceBatchSize() * 4, engine.remainingActionBudgetThisTick())
        );

        boolean creative = player.hasInfiniteMaterials();
        boolean copySignText = settings.copySignText();
        boolean anyOptionalAutoInteract = settings.hasAnyOptionalAutoInteractEnabled();
        boolean anyWaterOrIce = settings.placeWaterWithBucket()
                || settings.placeLavaWithBucket()
                || settings.placeWaterWithIce();
        boolean autoTillFarmland = settings.autoTillFarmland();
        boolean autoPathShovelTop = settings.autoPathShovelTop();
        boolean autoStripLogs = settings.autoStripLogs();
        boolean autoCarvePumpkin = settings.autoCarvePumpkin();
        boolean autoBonemealCrops = settings.autoBonemealCrops();
        boolean deadCoralWithLive = settings.interactDeadCoralWithLive();
        boolean gravityBlockCheck = settings.printGravityBlockCheck();
        boolean emptyShulkerBoxOnly = settings.emptyShulkerBoxOnly();
        OptimisticBlockPlacementTracker optimisticTracker = OptimisticBlockPlacementTracker.get();
        SignTextSyncPlanner signTextSync = SignTextSyncPlanner.get();
        // Per-tick lazy tool availability cache (tri-state: -1=unknown, 0=no, 1=yes); scan loop does not mutate tools.
        final byte[] hasAxeCache = {-1};
        final byte[] hasShearsCache = {-1};
        final byte[] hasBoneMealCache = {-1};

        scanner.scanWithDeadline(player, reachDistance, activeBoxes, scanDeadline, TimeBudgetedAreaScanner.ScanOrder.BOTTOM_UP, pos -> {
            if (!engine.canScheduleNewRequests() || batchPlanner.size() >= maxCandidatesPerTick) {
                return false;
            }
            BlockState schemState = schematicWorld.getBlockState(pos);
            if (schemState.isAir()) {
                return true;
            }
            BlockState worldState = clientLevel.getBlockState(pos);
            if (worldState.equals(schemState)) {
                if (copySignText && worldState.getBlock() instanceof SignBlock) {
                    signTextSync.trySync(mc, clientLevel, schematicWorld, pos);
                }
                return true;
            }
            Block targetBlock = schemState.getBlock();
            if (!compat.isBlockSupported(targetBlock)) {
                notifyUnsupportedOnce(mc, platform, ClientWireConverter.getBlockId(targetBlock));
                return true;
            }

            // Sign text synchronization when the matching sign block already exists.
            if (copySignText && worldState.is(targetBlock) && targetBlock instanceof SignBlock) {
                signTextSync.trySync(mc, clientLevel, schematicWorld, pos);
            }

            if (engine.isPosPendingOrCooldown(pos.getX(), pos.getY(), pos.getZ())) {
                return true;
            }

            // 1. Automated interactions (optional interactions default false; cake candle placement always enabled).
            if ((anyOptionalAutoInteract || worldState.is(Blocks.CAKE))
                    && AutoInteractPlanner.tryHandleAlreadyChecked(mc, clientLevel, player, pos, worldState, schemState, settings, engine)) {
                hasAxeCache[0] = -1;
                hasShearsCache[0] = -1;
                hasBoneMealCache[0] = -1;
                return engine.canScheduleNewRequests();
            }

            // 2. Water/Lava buckets & Ice-to-Water placement (defer support slots reserved for incomplete floating candles).
            if (anyWaterOrIce
                    && !schemState.getFluidState().isEmpty()
                    && !floatingCandlePlanner.isBlockedForWaterOrIce(pos)
                    && WaterAndIcePlanner.tryHandleAlreadyChecked(mc, clientLevel, player, pos, worldState, schemState, settings, engine, platform)) {
                return engine.canScheduleNewRequests();
            }

            // 3. Skip non-direct-placeable blocks & secondary halves of multi-block structures.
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
            } else if (autoTillFarmland && targetBlock == Blocks.FARMLAND) {
                if (!compat.isBlockSupported(Blocks.DIRT)) {
                    return true;
                }
                placementBlock = Blocks.DIRT;
                placementState = Blocks.DIRT.defaultBlockState();
            } else if (autoPathShovelTop && platform.isDirtPathBlock(targetBlock)) {
                if (!compat.isBlockSupported(Blocks.DIRT)) {
                    return true;
                }
                placementBlock = Blocks.DIRT;
                placementState = Blocks.DIRT.defaultBlockState();
            } else {
                boolean substituted = false;
                if (autoStripLogs && !creative && targetBlock.asItem() != Items.AIR) {
                    Optional<String> unstrippedIdOpt = StrippableBlocksCatalog.getUnstrippedBlockId(
                            ClientWireConverter.getBlockId(targetBlock)
                    );
                    if (unstrippedIdOpt.isPresent()
                            && !engine.hasItemAvailable(ClientWireConverter.getItemId(targetBlock.asItem()))) {
                        Block unstrippedBlock = ClientWireConverter.resolveBlockOrNull(unstrippedIdOpt.get());
                        if (unstrippedBlock != null && compat.isBlockSupported(unstrippedBlock)) {
                            Item unstrippedItem = unstrippedBlock.asItem();
                            if (unstrippedItem != Items.AIR
                                    && compat.isItemSupported(unstrippedItem)
                                    && engine.hasItemAvailable(ClientWireConverter.getItemId(unstrippedItem))) {
                                if (hasAxeCache[0] < 0) {
                                    hasAxeCache[0] = ToolEvaluator.findMatchingTool(
                                            player, engine.optimisticSnapshot(), engine.toolHotbarSlot(), platform::isAxe
                                    ) != null ? (byte) 1 : (byte) 0;
                                }
                                if (hasAxeCache[0] == 1) {
                                    placementBlock = unstrippedBlock;
                                    placementState = unstrippedBlock.withPropertiesOf(schemState);
                                    substituted = true;
                                }
                            }
                        }
                    }
                }
                if (!substituted
                        && autoCarvePumpkin
                        && targetBlock == Blocks.CARVED_PUMPKIN
                        && !creative
                        && !engine.hasItemAvailable("minecraft:carved_pumpkin")
                        && compat.isBlockSupported(Blocks.PUMPKIN)
                        && engine.hasItemAvailable("minecraft:pumpkin")) {
                    if (hasShearsCache[0] < 0) {
                        hasShearsCache[0] = ToolEvaluator.findMatchingTool(
                                player,
                                engine.optimisticSnapshot(),
                                engine.toolHotbarSlot(),
                                stack -> "minecraft:shears".equals(ClientWireConverter.getItemId(stack.getItem()))
                        ) != null ? (byte) 1 : (byte) 0;
                    }
                    if (hasShearsCache[0] == 1) {
                        placementBlock = Blocks.PUMPKIN;
                        placementState = Blocks.PUMPKIN.defaultBlockState();
                        substituted = true;
                    }
                }
                if (!substituted
                        && autoBonemealCrops
                        && AutoInteractPlanner.getShortPlantForTallTarget(targetBlock) != null) {
                    Block shortBlock = AutoInteractPlanner.getShortPlantForTallTarget(targetBlock);
                    if (worldState.is(shortBlock)) {
                        if (targetBlock.asItem() == Items.AIR
                                || (!creative
                                    && !engine.hasItemAvailable(ClientWireConverter.getItemId(targetBlock.asItem())))) {
                            return true;
                        }
                    } else if (targetBlock == Blocks.TALL_SEAGRASS) {
                        if (!compat.isBlockSupported(shortBlock)
                                || !worldState.getFluidState().is(FluidTags.WATER)
                                || !worldState.getFluidState().isSource()
                                || !optimisticTracker.getConfirmedBlockState(clientLevel, pos.above()).is(Blocks.WATER)) {
                            return true;
                        }
                        placementBlock = shortBlock;
                        placementState = shortBlock.defaultBlockState();
                        substituted = true;
                    } else {
                        Item tallItem = targetBlock.asItem();
                        Item shortItem = shortBlock.asItem();
                        if (!creative
                                && compat.isBlockSupported(shortBlock)
                                && (tallItem == Items.AIR || !engine.hasItemAvailable(ClientWireConverter.getItemId(tallItem)))
                                && shortItem != Items.AIR
                                && engine.hasItemAvailable(ClientWireConverter.getItemId(shortItem))) {
                            if (hasBoneMealCache[0] < 0) {
                                hasBoneMealCache[0] = engine.hasItemAvailable("minecraft:bone_meal") ? (byte) 1 : (byte) 0;
                            }
                            if (hasBoneMealCache[0] == 1) {
                                var confirmedLevel = optimisticTracker.confirmedLevelView(clientLevel);
                                if (confirmedLevel.getBlockState(pos.above()).isAir()
                                        && shortBlock.defaultBlockState().canSurvive(confirmedLevel, pos)) {
                                    placementBlock = shortBlock;
                                    placementState = shortBlock.defaultBlockState();
                                    substituted = true;
                                }
                            }
                        }
                    }
                }
                if (!substituted && deadCoralWithLive && DEAD_CORAL_TO_LIVE.containsKey(targetBlock)) {
                    Block liveBlock = DEAD_CORAL_TO_LIVE.get(targetBlock);
                    if (liveBlock != null && compat.isBlockSupported(liveBlock)) {
                        placementBlock = liveBlock;
                        placementState = liveBlock.withPropertiesOf(schemState);
                    }
                }
            }

            // 6. Gravity block support check: skip placing falling blocks when the confirmed block below cannot support them.
            if (gravityBlockCheck
                    && placementBlock instanceof FallingBlock
                    && FallingBlock.isFree(optimisticTracker.getConfirmedBlockState(clientLevel, pos.below()))) {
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
            boolean requireEmptyShulker = emptyShulkerBoxOnly && placementBlock instanceof ShulkerBoxBlock;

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
