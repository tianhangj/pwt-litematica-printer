package pwt.litematica.printer.client.mode.bedrock;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.HashSet;
import java.util.Set;

/**
 * Per-target headless-piston state machine for Bedrock removal using
 * offhand piston/torch/slime placement ({@code VerifiedPlace} with {@code PLACE_FLAG_USE_OFFHAND})
 * and main-hand instant pickaxe breaking ({@code VerifiedInstantBreak}).
 */
public final class BedrockBreakTask {
    public enum Stage {
        BUILD_EXTENDED,
        WAIT_EXTENDED,
        TRIGGER_HEADLESS,
        WAIT_CLEANUP,
        DONE,
        FAILED
    }

    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    private final BlockPos bedrockPos;
    private final BlockPos pistonPos;
    private final BlockPos headPos;
    private final BlockPos torchPos;
    private final @Nullable BlockPos slimePos;
    private final Direction initialFacing;
    private final Direction reversedFacing;
    private final Set<BlockPos> footprint;

    private Stage stage = Stage.BUILD_EXTENDED;
    private int ticksInStage;

    private BedrockBreakTask(
            BlockPos bedrockPos,
            BlockPos pistonPos,
            BlockPos headPos,
            BlockPos torchPos,
            @Nullable BlockPos slimePos,
            Direction initialFacing,
            Direction reversedFacing
    ) {
        this.bedrockPos = bedrockPos.immutable();
        this.pistonPos = pistonPos.immutable();
        this.headPos = headPos.immutable();
        this.torchPos = torchPos.immutable();
        this.slimePos = slimePos == null ? null : slimePos.immutable();
        this.initialFacing = initialFacing;
        this.reversedFacing = reversedFacing;
        this.footprint = new HashSet<>();
        this.footprint.add(this.bedrockPos);
        this.footprint.add(this.pistonPos);
        this.footprint.add(this.headPos);
        this.footprint.add(this.torchPos);
        if (this.slimePos != null) {
            this.footprint.add(this.slimePos);
        }
    }

    public BlockPos bedrockPos() {
        return bedrockPos;
    }

    public Stage stage() {
        return stage;
    }

    public Set<BlockPos> footprint() {
        return footprint;
    }

    public boolean overlaps(Set<BlockPos> occupiedFootprints) {
        for (BlockPos pos : footprint) {
            if (occupiedFootprints.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    public static @Nullable BedrockBreakTask tryPlan(
            ClientLevel level,
            BlockPos bedrockPos,
            ScanBox reachBox,
            boolean allowHorizontal,
            boolean hasSlimeBlocks,
            Set<BlockPos> occupiedFootprints
    ) {
        BedrockBreakTask vertical = tryBuildLayout(
                level, bedrockPos, Direction.UP, Direction.DOWN, reachBox, hasSlimeBlocks, occupiedFootprints
        );
        if (vertical != null) {
            return vertical;
        }
        if (!allowHorizontal) {
            return null;
        }
        for (Direction dir : HORIZONTAL) {
            BedrockBreakTask horizontal = tryBuildLayout(
                    level, bedrockPos, dir, dir.getOpposite(), reachBox, hasSlimeBlocks, occupiedFootprints
            );
            if (horizontal != null) {
                return horizontal;
            }
        }
        return null;
    }

    private static @Nullable BedrockBreakTask tryBuildLayout(
            ClientLevel level,
            BlockPos bedrockPos,
            Direction initialFacing,
            Direction reversedFacing,
            ScanBox reachBox,
            boolean hasSlimeBlocks,
            Set<BlockPos> occupiedFootprints
    ) {
        BlockPos pistonPos = bedrockPos.relative(initialFacing);
        BlockPos headPos = pistonPos.relative(initialFacing);
        if (!isReplaceableAndInReach(level, pistonPos, reachBox)
                || !isReplaceableAndInReach(level, headPos, reachBox)) {
            return null;
        }

        // Prefer natural torch support first, then temporary slime block support.
        for (boolean allowSlime : new boolean[]{false, true}) {
            if (allowSlime && !hasSlimeBlocks) {
                continue;
            }
            for (Direction side : HORIZONTAL) {
                BlockPos torchPos = pistonPos.relative(side);
                if (torchPos.equals(bedrockPos) || torchPos.equals(headPos)
                        || !isReplaceableAndInReach(level, torchPos, reachBox)) {
                    continue;
                }
                BlockPos belowTorch = torchPos.below();
                boolean naturalSupport = level.getBlockState(belowTorch).isFaceSturdy(level, belowTorch, Direction.UP, SupportType.CENTER);
                if (!allowSlime) {
                    if (naturalSupport) {
                        BedrockBreakTask candidate = new BedrockBreakTask(
                                bedrockPos, pistonPos, headPos, torchPos, null, initialFacing, reversedFacing
                        );
                        if (!candidate.overlaps(occupiedFootprints)) {
                            return candidate;
                        }
                    }
                } else if (!naturalSupport
                        && !belowTorch.equals(bedrockPos)
                        && !belowTorch.equals(pistonPos)
                        && !belowTorch.equals(headPos)
                        && isReplaceableAndInReach(level, belowTorch, reachBox)) {
                    BedrockBreakTask candidate = new BedrockBreakTask(
                            bedrockPos, pistonPos, headPos, torchPos, belowTorch, initialFacing, reversedFacing
                    );
                    if (!candidate.overlaps(occupiedFootprints)) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    private static boolean isReplaceableAndInReach(ClientLevel level, BlockPos pos, ScanBox reachBox) {
        if (!level.isInWorldBounds(pos) || !reachBox.contains(pos.getX(), pos.getY(), pos.getZ())) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        return state.isAir() || state.canBeReplaced();
    }

    public void tick(
            Minecraft mc,
            ClientLevel level,
            ClientPrinterStateEngine engine,
            ToolEvaluator.ToolCandidate pickaxe
    ) {
        if (stage == Stage.DONE || stage == Stage.FAILED) {
            return;
        }
        ticksInStage++;

        switch (stage) {
            case BUILD_EXTENDED -> tickBuildExtended(mc, level, engine);
            case WAIT_EXTENDED -> tickWaitExtended(level);
            case TRIGGER_HEADLESS -> tickTriggerHeadless(mc, level, engine, pickaxe);
            case WAIT_CLEANUP -> tickWaitCleanup(mc, level, engine);
            default -> {
            }
        }
    }

    private void tickBuildExtended(Minecraft mc, ClientLevel level, ClientPrinterStateEngine engine) {
        if (!level.getBlockState(bedrockPos).is(Blocks.BEDROCK)) {
            transition(Stage.WAIT_CLEANUP);
            return;
        }
        if (ticksInStage > 20) {
            transition(Stage.FAILED);
            return;
        }

        BlockState pistonWorld = level.getBlockState(pistonPos);
        if (pistonWorld.is(Blocks.PISTON) && pistonWorld.getValue(PistonBaseBlock.EXTENDED)) {
            transition(Stage.TRIGGER_HEADLESS);
            return;
        }

        if (!pistonWorld.is(Blocks.PISTON)) {
            WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(pistonPos);
            if (!engine.isPosPendingOrCooldown(wirePiston) && engine.canScheduleNewRequests()) {
                WireBlockState pistonState = ClientWireConverter.toWireBlockState(
                        Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, initialFacing)
                );
                engine.scheduleOffhandPlace(
                        mc, wirePiston, "minecraft:piston", "minecraft:piston", pistonState, 1, ItemPredicates.ANY_NON_EMPTY
                );
            }
        }

        if (slimePos != null) {
            BlockState slimeWorld = level.getBlockState(slimePos);
            if (!slimeWorld.is(Blocks.SLIME_BLOCK)) {
                WireBlockPos wireSlime = ClientWireConverter.toWireBlockPos(slimePos);
                if (!engine.isPosPendingOrCooldown(wireSlime) && engine.canScheduleNewRequests()) {
                    engine.scheduleOffhandPlace(
                            mc,
                            wireSlime,
                            "minecraft:slime_block",
                            "minecraft:slime_block",
                            WireBlockState.of("minecraft:slime_block"),
                            1,
                            ItemPredicates.ANY_NON_EMPTY
                    );
                }
                return;
            }
        }

        BlockState torchWorld = level.getBlockState(torchPos);
        if (!torchWorld.is(Blocks.REDSTONE_TORCH)) {
            WireBlockPos wireTorch = ClientWireConverter.toWireBlockPos(torchPos);
            if (!engine.isPosPendingOrCooldown(wireTorch) && engine.canScheduleNewRequests()) {
                engine.scheduleOffhandPlace(
                        mc,
                        wireTorch,
                        "minecraft:redstone_torch",
                        "minecraft:redstone_torch",
                        WireBlockState.of("minecraft:redstone_torch"),
                        1,
                        ItemPredicates.ANY_NON_EMPTY
                );
            }
            return;
        }

        transition(Stage.WAIT_EXTENDED);
    }

    private void tickWaitExtended(ClientLevel level) {
        BlockState pistonWorld = level.getBlockState(pistonPos);
        if (pistonWorld.is(Blocks.PISTON) && pistonWorld.getValue(PistonBaseBlock.EXTENDED)) {
            transition(Stage.TRIGGER_HEADLESS);
            return;
        }
        if (ticksInStage > 12) {
            transition(Stage.FAILED);
        }
    }

    private void tickTriggerHeadless(
            Minecraft mc,
            ClientLevel level,
            ClientPrinterStateEngine engine,
            ToolEvaluator.ToolCandidate pickaxe
    ) {
        if (!level.getBlockState(bedrockPos).is(Blocks.BEDROCK)) {
            transition(Stage.WAIT_CLEANUP);
            return;
        }
        if (ticksInStage > 16) {
            transition(Stage.FAILED);
            return;
        }
        if (!engine.canEnqueueCount(4)) {
            return;
        }

        ClientPrinterStateEngine.EnsureResult pickReady = engine.ensureItemInHotbar(
                mc, pickaxe.itemId(), pickaxe.durabilityPredicate()
        );
        if (pickReady != ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
            return;
        }

        InventorySnapshot optimistic = engine.optimisticSnapshot();
        if (countItem(optimistic, "minecraft:piston") < 1) {
            return;
        }

        BlockState torchWorld = level.getBlockState(torchPos);
        BlockState pistonWorld = level.getBlockState(pistonPos);
        if (!pistonWorld.is(Blocks.PISTON)) {
            transition(Stage.FAILED);
            return;
        }

        byte hotbarSlot = engine.printerHotbarSlot();
        if (torchWorld.is(Blocks.REDSTONE_TORCH)) {
            engine.scheduleInstantBreak(
                    mc,
                    hotbarSlot,
                    ClientWireConverter.toWireBlockPos(torchPos),
                    WireDirection.UP,
                    ClientWireConverter.toWireBlockState(torchWorld),
                    false
            );
        }

        engine.scheduleInstantBreak(
                mc,
                hotbarSlot,
                ClientWireConverter.toWireBlockPos(pistonPos),
                WireDirection.UP,
                ClientWireConverter.toWireBlockState(pistonWorld),
                true
        );

        WireBlockState reversedPistonState = ClientWireConverter.toWireBlockState(
                Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, reversedFacing)
        );
        engine.scheduleOffhandPlace(
                mc,
                ClientWireConverter.toWireBlockPos(pistonPos),
                "minecraft:piston",
                "minecraft:piston",
                reversedPistonState,
                1,
                ItemPredicates.ANY_NON_EMPTY
        );

        transition(Stage.WAIT_CLEANUP);
    }

    private void tickWaitCleanup(Minecraft mc, ClientLevel level, ClientPrinterStateEngine engine) {
        // Wait 2 ticks so headless retraction executes on the server before cleaning up the replacement piston.
        if (ticksInStage < 2) {
            return;
        }
        byte hotbarSlot = engine.printerHotbarSlot();

        BlockState pistonWorld = level.getBlockState(pistonPos);
        if (pistonWorld.is(Blocks.PISTON)) {
            WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(pistonPos);
            if (!engine.isPosPendingOrCooldown(wirePiston) && engine.canScheduleNewRequests()) {
                engine.scheduleInstantBreak(
                        mc,
                        hotbarSlot,
                        wirePiston,
                        WireDirection.UP,
                        ClientWireConverter.toWireBlockState(pistonWorld),
                        true
                );
            }
            if (ticksInStage > 24) {
                transition(Stage.FAILED);
            }
            return;
        }

        if (slimePos != null) {
            BlockState slimeWorld = level.getBlockState(slimePos);
            if (slimeWorld.is(Blocks.SLIME_BLOCK)) {
                WireBlockPos wireSlime = ClientWireConverter.toWireBlockPos(slimePos);
                if (!engine.isPosPendingOrCooldown(wireSlime) && engine.canScheduleNewRequests()) {
                    engine.scheduleInstantBreak(
                            mc,
                            hotbarSlot,
                            wireSlime,
                            WireDirection.UP,
                            ClientWireConverter.toWireBlockState(slimeWorld),
                            false
                    );
                }
                if (ticksInStage > 24) {
                    transition(Stage.FAILED);
                }
                return;
            }
        }

        transition(Stage.DONE);
    }

    private void transition(Stage next) {
        this.stage = next;
        this.ticksInStage = 0;
    }

    private static int countItem(InventorySnapshot snapshot, String itemId) {
        int total = 0;
        for (InventorySnapshot.SlotEntry entry : snapshot.allEntries()) {
            WireItemStack stack = entry.stack();
            if (!stack.empty() && itemId.equals(stack.itemId())) {
                total += stack.count();
            }
        }
        return total;
    }
}
