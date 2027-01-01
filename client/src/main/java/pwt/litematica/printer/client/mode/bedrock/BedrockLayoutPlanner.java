package pwt.litematica.printer.client.mode.bedrock;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.scan.TimeBudgetedAreaScanner;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.logic.BedrockRedstoneGuard;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Geometric and redstone-isolation layout planner for headless-piston Bedrock removal.
 * Decouples piston placement side ({@code reversedFacing}) from initial extension direction
 * ({@code initialFacing}), supports standing and wall-mounted redstone torches, and scores
 * valid candidates while avoiding player collision, reach edge failures, and QC cross-talk.
 */
public final class BedrockLayoutPlanner {
    private static final double REACH_SAFETY_BUFFER = 0.5;
    private static final Direction[] ALL_DIRECTIONS = Direction.values();
    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    public record StaticSupportValidation(boolean valid, @Nullable String reason) {
    }

    public record TempSupportSpec(
            boolean valid,
            @Nullable Block block,
            @Nullable String blockId,
            @Nullable String itemId,
            boolean sticky,
            boolean expectsToolDamage,
            @Nullable String invalidReason
    ) {
    }

    public record BedrockLayout(
            BlockPos bedrockPos,
            BlockPos pistonPos,
            BlockPos headPos,
            Direction initialFacing,
            Direction reversedFacing,
            BlockPos torchPos,
            String torchBlockId,
            BlockState torchState,
            @Nullable BlockPos supportPos,
            @Nullable Block supportBlock,
            @Nullable String supportBlockId,
            @Nullable String supportItemId,
            boolean supportExpectsToolDamage,
            Set<WireBlockPos> footprint,
            Set<WireBlockPos> powerZone,
            Set<WireBlockPos> pistonSensitiveZone,
            int score
    ) {
        public boolean needsSupport() {
            return supportPos != null;
        }
    }

    private BedrockLayoutPlanner() {
    }

    public static StaticSupportValidation validateTempSupportBlockStatic(@Nullable Block block) {
        if (block == null) {
            return new StaticSupportValidation(false, "未知方块 ID");
        }
        BlockState state = block.defaultBlockState();
        Item item = block.asItem();
        if (state.isAir() || !state.getFluidState().isEmpty() || item == Items.AIR) {
            return new StaticSupportValidation(false, "不可作为可放置临时方块");
        }
        if (block instanceof ScaffoldingBlock || block instanceof FallingBlock) {
            return new StaticSupportValidation(false, "脚手架或重力方块无法悬空支撑");
        }
        if (block instanceof TntBlock || block instanceof PistonBaseBlock || state.isSignalSource()) {
            return new StaticSupportValidation(false, "危险或红石源方块不可作为火把支撑");
        }
        if (!state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, Direction.UP, SupportType.CENTER)) {
            return new StaticSupportValidation(false, "顶面不支持红石火把中心附着");
        }
        return new StaticSupportValidation(true, null);
    }

    public static TempSupportSpec validateTempSupportBlock(
            LocalPlayer player,
            ClientLevel level,
            String configuredBlockId,
            ItemStack pickaxeStack
    ) {
        if (configuredBlockId == null || configuredBlockId.isBlank()) {
            return new TempSupportSpec(false, null, null, null, false, false, "未配置临时支撑方块 ID");
        }
        Optional<Block> blockOpt = ClientWireConverter.resolveBlock(configuredBlockId.trim());
        if (blockOpt.isEmpty()) {
            return new TempSupportSpec(false, null, null, null, false, false, "未知方块 ID: " + configuredBlockId);
        }
        Block block = blockOpt.get();
        StaticSupportValidation staticValidation = validateTempSupportBlockStatic(block);
        if (!staticValidation.valid()) {
            return new TempSupportSpec(false, block, null, null, false, false, staticValidation.reason());
        }
        BlockState state = block.defaultBlockState();
        Item item = block.asItem();
        float destroyTime = block.defaultDestroyTime();
        float progress = ToolEvaluator.estimateDestroyProgress(player, level, state, pickaxeStack);
        if (destroyTime != 0.0F && !ToolEvaluator.isInstantBreakProgress(progress)) {
            return new TempSupportSpec(false, block, null, null, false, false, "当前镐子无法瞬破该临时支撑方块");
        }
        String blockId = ClientWireConverter.getBlockId(block);
        String itemId = ClientWireConverter.getItemId(item);
        boolean sticky = block instanceof SlimeBlock || block instanceof HoneyBlock;
        return new TempSupportSpec(true, block, blockId, itemId, sticky, destroyTime > 0.0F, null);
    }

    public static @Nullable BedrockLayout planBestLayout(
            LocalPlayer player,
            ClientLevel level,
            BlockPos bedrockPos,
            ScanBox reachBox,
            boolean allowHorizontal,
            boolean allowDownward,
            List<TempSupportSpec> availableSupportSpecs,
            Set<WireBlockPos> activeFootprints,
            Set<WireBlockPos> activePowerZones,
            Set<WireBlockPos> activeSensitiveZones
    ) {
        BedrockLayout best = null;
        CollisionContext placementContext = CollisionContext.placementContext(player);

        Direction[] pistonSides = buildCandidatePistonSides(allowHorizontal, allowDownward);
        for (Direction pistonSide : pistonSides) {
            BlockPos pistonPos = bedrockPos.relative(pistonSide);
            Direction reversedFacing = pistonSide.getOpposite();
            if (!isPlaceableSolidInReach(player, level, pistonPos, reachBox, Blocks.PISTON.defaultBlockState(), placementContext)) {
                continue;
            }
            if (hasAmbientRedstonePower(level, pistonPos)) {
                continue;
            }

            WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(pistonPos);
            if (activeFootprints.contains(wirePiston) || activePowerZones.contains(wirePiston)) {
                continue;
            }
            Set<WireBlockPos> sensitiveZone = BedrockRedstoneGuard.computePistonSensitiveZone(wirePiston);
            if (intersects(sensitiveZone, activePowerZones)) {
                continue;
            }

            // Try all 5 valid initial extension directions (anything except pointing into bedrock).
            Direction[] extensionOrder = buildExtensionOrder(pistonSide, reversedFacing);
            for (Direction initialFacing : extensionOrder) {
                BlockPos headPos = pistonPos.relative(initialFacing);
                // Note: headPos only needs to be replaceable in-bounds; player does not need to reach headPos.
                if (!isReplaceableInBounds(level, headPos)) {
                    continue;
                }
                WireBlockPos wireHead = ClientWireConverter.toWireBlockPos(headPos);
                if (activeFootprints.contains(wireHead)) {
                    continue;
                }

                BedrockLayout candidate = findBestPowerForPiston(
                        player,
                        level,
                        bedrockPos,
                        pistonPos,
                        headPos,
                        pistonSide,
                        initialFacing,
                        reversedFacing,
                        reachBox,
                        placementContext,
                        availableSupportSpecs,
                        sensitiveZone,
                        activeFootprints,
                        activePowerZones,
                        activeSensitiveZones
                );
                if (candidate != null && (best == null || candidate.score() > best.score())) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    private static @Nullable BedrockLayout findBestPowerForPiston(
            LocalPlayer player,
            ClientLevel level,
            BlockPos bedrockPos,
            BlockPos pistonPos,
            BlockPos headPos,
            Direction pistonSide,
            Direction initialFacing,
            Direction reversedFacing,
            ScanBox reachBox,
            CollisionContext placementContext,
            List<TempSupportSpec> availableSupportSpecs,
            Set<WireBlockPos> sensitiveZone,
            Set<WireBlockPos> activeFootprints,
            Set<WireBlockPos> activePowerZones,
            Set<WireBlockPos> activeSensitiveZones
    ) {
        BedrockLayout best = null;
        // Candidate torch positions: 4 horizontal neighbors + above piston (when not blocked by bedrock/head).
        Direction[] torchDirs = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        for (Direction torchDir : torchDirs) {
            BlockPos torchPos = pistonPos.relative(torchDir);
            if (torchPos.equals(bedrockPos) || torchPos.equals(headPos)) {
                continue;
            }
            if (!isReplaceableAndInReach(player, level, torchPos, reachBox)) {
                continue;
            }
            WireBlockPos wireTorch = ClientWireConverter.toWireBlockPos(torchPos);
            if (activeFootprints.contains(wireTorch)) {
                continue;
            }

            Set<WireBlockPos> powerZone = BedrockRedstoneGuard.computeTorchPowerZone(wireTorch);
            if (intersects(powerZone, activeSensitiveZones)) {
                continue;
            }

            // Option A: Natural standing redstone torch.
            var confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(level);
            BlockPos belowTorch = torchPos.below();
            boolean naturalStandingSupport = !belowTorch.equals(pistonPos)
                    && confirmed.getBlockState(belowTorch).isFaceSturdy(confirmed, belowTorch, Direction.UP, SupportType.CENTER)
                    && !confirmed.hasNeighborSignal(belowTorch);
            if (naturalStandingSupport) {
                BedrockLayout candidate = buildCandidate(
                        player, bedrockPos, pistonPos, headPos, pistonSide, initialFacing, reversedFacing,
                        torchPos, "minecraft:redstone_torch", Blocks.REDSTONE_TORCH.defaultBlockState(),
                        null, null, null, null, false,
                        powerZone, sensitiveZone, activeFootprints, activePowerZones, activeSensitiveZones, 30
                );
                if (candidate != null && (best == null || candidate.score() > best.score())) {
                    best = candidate;
                }
            }

            // Option B: Wall-mounted redstone torch (zero temporary blocks).
            for (Direction attachDir : HORIZONTAL) {
                BlockPos attachPos = torchPos.relative(attachDir);
                if (attachPos.equals(pistonPos) || attachPos.equals(headPos)) {
                    continue;
                }
                Direction torchFacing = attachDir.getOpposite();
                if (confirmed.getBlockState(attachPos).isFaceSturdy(confirmed, attachPos, torchFacing, SupportType.FULL)
                        && !confirmed.hasNeighborSignal(attachPos)) {
                    BlockState wallState = Blocks.REDSTONE_WALL_TORCH.defaultBlockState()
                            .setValue(RedstoneWallTorchBlock.FACING, torchFacing);
                    BedrockLayout candidate = buildCandidate(
                            player, bedrockPos, pistonPos, headPos, pistonSide, initialFacing, reversedFacing,
                            torchPos, "minecraft:redstone_wall_torch", wallState,
                            null, null, null, null, false,
                            powerZone, sensitiveZone, activeFootprints, activePowerZones, activeSensitiveZones, 25
                    );
                    if (candidate != null && (best == null || candidate.score() > best.score())) {
                        best = candidate;
                    }
                    break;
                }
            }

            // Option C: Standing redstone torch + temporary support block.
            if (availableSupportSpecs != null
                    && !availableSupportSpecs.isEmpty()
                    && !naturalStandingSupport
                    && !belowTorch.equals(bedrockPos)
                    && !belowTorch.equals(pistonPos)
                    && !belowTorch.equals(headPos)
                    && !level.hasNeighborSignal(belowTorch)) {
                for (TempSupportSpec supportSpec : availableSupportSpecs) {
                    if (supportSpec == null || !supportSpec.valid() || supportSpec.block() == null) {
                        continue;
                    }
                    if (supportSpec.sticky() && isAdjacent(belowTorch, headPos)) {
                        continue;
                    }
                    if (!isPlaceableSolidInReach(
                            player, level, belowTorch, reachBox, supportSpec.block().defaultBlockState(), placementContext)) {
                        continue;
                    }
                    BedrockLayout candidate = buildCandidate(
                            player, bedrockPos, pistonPos, headPos, pistonSide, initialFacing, reversedFacing,
                            torchPos, "minecraft:redstone_torch", Blocks.REDSTONE_TORCH.defaultBlockState(),
                            belowTorch, supportSpec.block(), supportSpec.blockId(), supportSpec.itemId(), supportSpec.expectsToolDamage(),
                            powerZone, sensitiveZone, activeFootprints, activePowerZones, activeSensitiveZones, 10
                    );
                    if (candidate != null) {
                        if (best == null || candidate.score() > best.score()) {
                            best = candidate;
                        }
                        break;
                    }
                }
            }
        }
        return best;
    }

    private static @Nullable BedrockLayout buildCandidate(
            LocalPlayer player,
            BlockPos bedrockPos,
            BlockPos pistonPos,
            BlockPos headPos,
            Direction pistonSide,
            Direction initialFacing,
            Direction reversedFacing,
            BlockPos torchPos,
            String torchBlockId,
            BlockState torchState,
            @Nullable BlockPos supportPos,
            @Nullable Block supportBlock,
            @Nullable String supportBlockId,
            @Nullable String supportItemId,
            boolean supportExpectsToolDamage,
            Set<WireBlockPos> powerZone,
            Set<WireBlockPos> sensitiveZone,
            Set<WireBlockPos> activeFootprints,
            Set<WireBlockPos> activePowerZones,
            Set<WireBlockPos> activeSensitiveZones,
            int powerBonus
    ) {
        Set<WireBlockPos> footprint = new HashSet<>(6);
        footprint.add(ClientWireConverter.toWireBlockPos(bedrockPos));
        footprint.add(ClientWireConverter.toWireBlockPos(pistonPos));
        footprint.add(ClientWireConverter.toWireBlockPos(headPos));
        footprint.add(ClientWireConverter.toWireBlockPos(torchPos));
        if (supportPos != null) {
            footprint.add(ClientWireConverter.toWireBlockPos(supportPos));
        }

        if (BedrockRedstoneGuard.conflictsWithActive(
                footprint, powerZone, sensitiveZone,
                activeFootprints, activePowerZones, activeSensitiveZones
        )) {
            return null;
        }

        int score = powerBonus;
        if (pistonSide == Direction.UP) {
            score += 20;
        } else if (pistonSide == Direction.DOWN) {
            score += 10;
        } else {
            score += 14;
        }
        if (initialFacing == pistonSide) {
            score += 8;
        } else if (initialFacing == Direction.UP) {
            score += 4;
        }
        double distSq = player.getEyePosition().distanceToSqr(
                bedrockPos.getX() + 0.5, bedrockPos.getY() + 0.5, bedrockPos.getZ() + 0.5
        );
        score -= (int) Math.min(20, distSq);

        return new BedrockLayout(
                bedrockPos.immutable(),
                pistonPos.immutable(),
                headPos.immutable(),
                initialFacing,
                reversedFacing,
                torchPos.immutable(),
                torchBlockId,
                torchState,
                supportPos == null ? null : supportPos.immutable(),
                supportBlock,
                supportBlockId,
                supportItemId,
                supportExpectsToolDamage,
                footprint,
                powerZone,
                sensitiveZone,
                score
        );
    }

    private static Direction[] buildCandidatePistonSides(boolean allowHorizontal, boolean allowDownward) {
        int count = 1 + (allowHorizontal ? 4 : 0) + (allowDownward ? 1 : 0);
        Direction[] sides = new Direction[count];
        int idx = 0;
        sides[idx++] = Direction.UP;
        if (allowHorizontal) {
            for (Direction d : HORIZONTAL) {
                sides[idx++] = d;
            }
        }
        if (allowDownward) {
            sides[idx] = Direction.DOWN;
        }
        return sides;
    }

    private static Direction[] buildExtensionOrder(Direction preferred, Direction forbidden) {
        Direction[] order = new Direction[5];
        int idx = 0;
        if (preferred != forbidden) {
            order[idx++] = preferred;
        }
        if (Direction.UP != preferred && Direction.UP != forbidden) {
            order[idx++] = Direction.UP;
        }
        for (Direction d : ALL_DIRECTIONS) {
            if (d != preferred && d != forbidden && d != Direction.UP) {
                order[idx++] = d;
            }
        }
        return order;
    }

    private static boolean hasAmbientRedstonePower(ClientLevel level, BlockPos pistonPos) {
        if (level.hasNeighborSignal(pistonPos)) {
            return true;
        }
        var confirmed = OptimisticBlockPlacementTracker.get().confirmedLevelView(level);
        BlockPos above = pistonPos.above();
        if (level.isInWorldBounds(above) && confirmed.hasNeighborSignal(above)) {
            return true;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int px = pistonPos.getX();
        int py = pistonPos.getY();
        int pz = pistonPos.getZ();
        for (Direction d : ALL_DIRECTIONS) {
            cursor.set(px + d.getStepX(), py + d.getStepY(), pz + d.getStepZ());
            if (level.isInWorldBounds(cursor) && confirmed.getBlockState(cursor).isSignalSource()) {
                return true;
            }
            cursor.set(px + d.getStepX(), py + 1 + d.getStepY(), pz + d.getStepZ());
            if (level.isInWorldBounds(cursor) && confirmed.getBlockState(cursor).isSignalSource()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReplaceableInBounds(ClientLevel level, BlockPos pos) {
        if (!level.isInWorldBounds(pos)) {
            return false;
        }
        BlockState state = OptimisticBlockPlacementTracker.get().getConfirmedBlockState(level, pos);
        return state.isAir() || state.canBeReplaced();
    }

    private static boolean isReplaceableAndInReach(
            LocalPlayer player,
            ClientLevel level,
            BlockPos pos,
            ScanBox reachBox
    ) {
        return isReplaceableInBounds(level, pos)
                && reachBox.contains(pos.getX(), pos.getY(), pos.getZ())
                && TimeBudgetedAreaScanner.isWithinReach(player, pos, PrinterSettings.get().reachDistance())
                && player.isWithinBlockInteractionRange(pos, REACH_SAFETY_BUFFER);
    }

    private static boolean isPlaceableSolidInReach(
            LocalPlayer player,
            ClientLevel level,
            BlockPos pos,
            ScanBox reachBox,
            BlockState targetState,
            CollisionContext placementContext
    ) {
        return isReplaceableAndInReach(player, level, pos, reachBox)
                && level.isUnobstructed(targetState, pos, placementContext);
    }

    private static boolean isAdjacent(BlockPos a, BlockPos b) {
        return Math.abs(a.getX() - b.getX())
                + Math.abs(a.getY() - b.getY())
                + Math.abs(a.getZ() - b.getZ()) == 1;
    }

    private static boolean intersects(Set<WireBlockPos> a, Set<WireBlockPos> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        for (WireBlockPos pos : a) {
            if (b.contains(pos)) {
                return true;
            }
        }
        return false;
    }
}
