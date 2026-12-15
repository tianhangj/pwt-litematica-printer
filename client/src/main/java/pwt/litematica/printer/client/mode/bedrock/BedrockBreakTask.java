package pwt.litematica.printer.client.mode.bedrock;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import pwt.litematica.printer.client.mode.ToolEvaluator;
import pwt.litematica.printer.client.queue.PendingAction;
import pwt.litematica.printer.client.scheduler.ItemPredicates;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.InventorySnapshot;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.AtomicActionOp;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakC2S;
import pwt.litematica.printer.common.protocol.VerifiedPlaceC2S;
import pwt.litematica.printer.common.wire.WireBlockPos;
import pwt.litematica.printer.common.wire.WireBlockState;
import pwt.litematica.printer.common.wire.WireDirection;
import pwt.litematica.printer.common.wire.WireItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Per-target headless-piston finite state machine for Bedrock removal.
 * Uses {@code bedrockHotbarSlot} for the instant-break pickaxe, offhand placement
 * (without optimistic world pollution), pre-trigger offhand piston staging,
 * single-tick {@code AtomicActionSequenceC2S} triggering, and mandatory cleanup on all exit paths.
 */
public final class BedrockBreakTask {
    public enum Stage {
        BUILD_EXTENDED,
        WAIT_EXTENDED,
        PREPARE_TRIGGER,
        TRIGGER_HEADLESS,
        WAIT_RETRACTION,
        CLEANUP,
        DONE,
        FAILED
    }

    private static final int BUILD_TIMEOUT_TICKS = 24;
    private static final int WAIT_EXTENDED_TIMEOUT_TICKS = 16;
    private static final int PREPARE_TIMEOUT_TICKS = 16;
    private static final int TRIGGER_TIMEOUT_TICKS = 16;
    private static final int MIN_RETRACTION_WAIT_TICKS = 3;
    private static final int MAX_RETRACTION_WAIT_TICKS = 18;
    private static final int CLEANUP_TIMEOUT_TICKS = 28;

    private final BedrockLayoutPlanner.BedrockLayout layout;
    private Stage stage = Stage.BUILD_EXTENDED;
    private int ticksInStage;
    private boolean failedBeforeCleanup;

    public BedrockBreakTask(BedrockLayoutPlanner.BedrockLayout layout) {
        this.layout = layout;
    }

    public BedrockLayoutPlanner.BedrockLayout layout() {
        return layout;
    }

    public BlockPos bedrockPos() {
        return layout.bedrockPos();
    }

    public Stage stage() {
        return stage;
    }

    public Set<WireBlockPos> footprint() {
        return layout.footprint();
    }

    public Set<WireBlockPos> powerZone() {
        return layout.powerZone();
    }

    public Set<WireBlockPos> pistonSensitiveZone() {
        return layout.pistonSensitiveZone();
    }

    /**
     * Collects all block positions occupied or required as torch support by this task
     * so whitelisted Bedrock block breaking never destroys an active mechanism or torch base.
     */
    public void collectProtectedPositions(Set<WireBlockPos> out) {
        out.addAll(layout.footprint());
        if (layout.torchState().is(Blocks.REDSTONE_TORCH)) {
            out.add(ClientWireConverter.toWireBlockPos(layout.torchPos().below()));
        } else if (layout.torchState().is(Blocks.REDSTONE_WALL_TORCH)) {
            out.add(ClientWireConverter.toWireBlockPos(
                    layout.torchPos().relative(layout.torchState().getValue(RedstoneWallTorchBlock.FACING).getOpposite())
            ));
        }
    }

    public boolean needsPickaxeInBedrockSlot() {
        return stage == Stage.PREPARE_TRIGGER
                || stage == Stage.TRIGGER_HEADLESS
                || stage == Stage.WAIT_RETRACTION
                || stage == Stage.CLEANUP;
    }

    /**
     * Higher priority tasks (triggering/cleaning up) advance before new builds.
     */
    public int schedulingPriority() {
        return switch (stage) {
            case TRIGGER_HEADLESS -> 5;
            case PREPARE_TRIGGER -> 4;
            case CLEANUP -> 3;
            case WAIT_RETRACTION, WAIT_EXTENDED -> 2;
            case BUILD_EXTENDED -> 1;
            case DONE, FAILED -> 0;
        };
    }

    public int remainingPistonsNeeded(ClientLevel level) {
        return switch (stage) {
            case BUILD_EXTENDED -> level.getBlockState(layout.pistonPos()).is(Blocks.PISTON) ? 1 : 2;
            case WAIT_EXTENDED, PREPARE_TRIGGER, TRIGGER_HEADLESS -> 1;
            case WAIT_RETRACTION, CLEANUP, DONE, FAILED -> 0;
        };
    }

    public int remainingTorchesNeeded(ClientLevel level) {
        if (stage != Stage.BUILD_EXTENDED) {
            return 0;
        }
        return isRedstoneTorch(level.getBlockState(layout.torchPos())) ? 0 : 1;
    }

    public int remainingSupportsNeeded(ClientLevel level) {
        if (stage != Stage.BUILD_EXTENDED || !layout.needsSupport() || layout.supportPos() == null || layout.supportBlock() == null) {
            return 0;
        }
        return level.getBlockState(layout.supportPos()).is(layout.supportBlock()) ? 0 : 1;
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
            case WAIT_EXTENDED -> tickWaitExtended(level, engine);
            case PREPARE_TRIGGER -> tickPrepareTrigger(mc, level, engine, pickaxe);
            case TRIGGER_HEADLESS -> tickTriggerHeadless(mc, level, engine, pickaxe);
            case WAIT_RETRACTION -> tickWaitRetraction(level, engine);
            case CLEANUP -> tickCleanup(mc, level, engine, pickaxe);
            default -> {
            }
        }
    }

    private void tickBuildExtended(Minecraft mc, ClientLevel level, ClientPrinterStateEngine engine) {
        if (!level.getBlockState(layout.bedrockPos()).is(Blocks.BEDROCK)) {
            enterCleanup(false);
            return;
        }
        if (ticksInStage > BUILD_TIMEOUT_TICKS) {
            enterCleanup(true);
            return;
        }

        BlockState pistonWorld = level.getBlockState(layout.pistonPos());
        if (pistonWorld.is(Blocks.PISTON)
                && pistonWorld.getValue(PistonBaseBlock.EXTENDED)
                && isRedstoneTorch(level.getBlockState(layout.torchPos()))) {
            transition(Stage.PREPARE_TRIGGER);
            return;
        }

        // Step 1: Temporary support block (if needed), must be server-confirmed before placing standing torch.
        if (layout.needsSupport() && layout.supportPos() != null && layout.supportBlock() != null
                && layout.supportBlockId() != null && layout.supportItemId() != null) {
            BlockState supportWorld = level.getBlockState(layout.supportPos());
            if (!supportWorld.is(layout.supportBlock())) {
                WireBlockPos wireSupport = ClientWireConverter.toWireBlockPos(layout.supportPos());
                if (!engine.isPosPendingOrCooldown(wireSupport) && engine.canScheduleNewRequests()) {
                    engine.scheduleOffhandPlace(
                            mc,
                            wireSupport,
                            layout.supportItemId(),
                            layout.supportBlockId(),
                            WireBlockState.of(layout.supportBlockId()),
                            1,
                            ItemPredicates.ANY_NON_EMPTY,
                            false
                    );
                }
                return;
            }
        }

        // Step 2: Initial piston facing initialFacing.
        boolean pistonPlaced = pistonWorld.is(Blocks.PISTON);
        if (!pistonPlaced) {
            WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(layout.pistonPos());
            if (!engine.isPosPendingOrCooldown(wirePiston) && engine.canScheduleNewRequests()) {
                WireBlockState pistonState = ClientWireConverter.toWireBlockState(
                        Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, layout.initialFacing())
                );
                engine.scheduleOffhandPlace(
                        mc,
                        wirePiston,
                        "minecraft:piston",
                        "minecraft:piston",
                        pistonState,
                        1,
                        ItemPredicates.ANY_NON_EMPTY,
                        false
                );
            }
        }

        // Step 3: Standing or wall redstone torch.
        boolean torchPlaced = isRedstoneTorch(level.getBlockState(layout.torchPos()));
        if (!torchPlaced) {
            WireBlockPos wireTorch = ClientWireConverter.toWireBlockPos(layout.torchPos());
            if (!engine.isPosPendingOrCooldown(wireTorch) && engine.canScheduleNewRequests()) {
                WireBlockState torchWireState = ClientWireConverter.toWireBlockState(layout.torchState());
                engine.scheduleOffhandPlace(
                        mc,
                        wireTorch,
                        "minecraft:redstone_torch",
                        layout.torchBlockId(),
                        torchWireState,
                        1,
                        ItemPredicates.ANY_NON_EMPTY,
                        false
                );
            }
            return;
        }

        if (pistonPlaced) {
            transition(Stage.WAIT_EXTENDED);
        }
    }

    private void tickWaitExtended(ClientLevel level, ClientPrinterStateEngine engine) {
        if (!level.getBlockState(layout.bedrockPos()).is(Blocks.BEDROCK)) {
            enterCleanup(false);
            return;
        }
        WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(layout.pistonPos());
        BlockState pistonWorld = level.getBlockState(layout.pistonPos());
        if (!engine.isPosPendingOrCooldown(wirePiston)
                && pistonWorld.is(Blocks.PISTON)
                && pistonWorld.getValue(PistonBaseBlock.EXTENDED)) {
            transition(Stage.PREPARE_TRIGGER);
            return;
        }
        if (ticksInStage > WAIT_EXTENDED_TIMEOUT_TICKS) {
            enterCleanup(true);
        }
    }

    private void tickPrepareTrigger(
            Minecraft mc,
            ClientLevel level,
            ClientPrinterStateEngine engine,
            ToolEvaluator.ToolCandidate pickaxe
    ) {
        if (!level.getBlockState(layout.bedrockPos()).is(Blocks.BEDROCK)) {
            enterCleanup(false);
            return;
        }
        if (ticksInStage > PREPARE_TIMEOUT_TICKS) {
            enterCleanup(true);
            return;
        }
        BlockState pistonWorld = level.getBlockState(layout.pistonPos());
        if (!pistonWorld.is(Blocks.PISTON) || !pistonWorld.getValue(PistonBaseBlock.EXTENDED)) {
            enterCleanup(true);
            return;
        }

        byte bedrockSlot = engine.bedrockHotbarSlot();
        ClientPrinterStateEngine.EnsureResult pickReady = engine.ensureItemInHotbar(
                mc, bedrockSlot, pickaxe.itemId(), pickaxe.durabilityPredicate()
        );
        if (pickReady == ClientPrinterStateEngine.EnsureResult.UNAVAILABLE) {
            enterCleanup(true);
            return;
        }
        if (pickReady != ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
            return;
        }

        // Pre-stage a piston into offhand so TRIGGER_HEADLESS never stalls on RETURN_FIRST swap.
        ClientPrinterStateEngine.EnsureResult pistonOffhandReady = engine.ensureItemInOffhand(
                mc, "minecraft:piston", 1, ItemPredicates.ANY_NON_EMPTY
        );
        if (pistonOffhandReady == ClientPrinterStateEngine.EnsureResult.UNAVAILABLE) {
            enterCleanup(true);
            return;
        }
        if (pistonOffhandReady != ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
            return;
        }

        transition(Stage.TRIGGER_HEADLESS);
    }

    private void tickTriggerHeadless(
            Minecraft mc,
            ClientLevel level,
            ClientPrinterStateEngine engine,
            ToolEvaluator.ToolCandidate pickaxe
    ) {
        if (!level.getBlockState(layout.bedrockPos()).is(Blocks.BEDROCK)) {
            enterCleanup(false);
            return;
        }
        if (ticksInStage > TRIGGER_TIMEOUT_TICKS) {
            enterCleanup(true);
            return;
        }

        BlockState pistonWorld = level.getBlockState(layout.pistonPos());
        if (!pistonWorld.is(Blocks.PISTON) || !pistonWorld.getValue(PistonBaseBlock.EXTENDED)) {
            enterCleanup(true);
            return;
        }

        byte bedrockSlot = engine.bedrockHotbarSlot();
        InventorySnapshot optimistic = engine.optimisticSnapshot();
        WireItemStack hotbarStack = optimistic.getPlayerStack(bedrockSlot);
        WireItemStack offhandStack = optimistic.getPlayerStack(PrinterConstants.OFFHAND_SLOT);
        if (hotbarStack.empty()
                || !pickaxe.itemId().equals(hotbarStack.itemId())
                || !pickaxe.durabilityPredicate().test(hotbarStack)
                || offhandStack.empty()
                || !"minecraft:piston".equals(offhandStack.itemId())) {
            transition(Stage.PREPARE_TRIGGER);
            return;
        }

        WireBlockPos wireTorch = ClientWireConverter.toWireBlockPos(layout.torchPos());
        WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(layout.pistonPos());
        if (engine.isPosPendingOrCooldown(wireTorch) || engine.isPosPendingOrCooldown(wirePiston)) {
            return;
        }

        BlockState torchWorld = level.getBlockState(layout.torchPos());
        boolean hasTorch = isRedstoneTorch(torchWorld);
        int neededCost = hasTorch ? 3 : 2;
        if (!engine.canEnqueueCount(1) || engine.remainingActionBudgetThisTick() < neededCost) {
            return;
        }

        long now = System.currentTimeMillis();
        List<ClientPrinterStateEngine.AtomicSequenceStep> steps = new ArrayList<>(neededCost);
        if (hasTorch) {
            VerifiedInstantBreakC2S breakTorchReq = new VerifiedInstantBreakC2S(
                    0,
                    bedrockSlot,
                    wireTorch,
                    WireDirection.UP,
                    ClientWireConverter.toWireBlockState(torchWorld),
                    (byte) 0
            );
            steps.add(new ClientPrinterStateEngine.AtomicSequenceStep(
                    new AtomicActionOp.InstantBreak(breakTorchReq),
                    new PendingAction.PendingInstantBreak(0, now, bedrockSlot, wireTorch, false)
            ));
        }

        VerifiedInstantBreakC2S breakPistonReq = new VerifiedInstantBreakC2S(
                0,
                bedrockSlot,
                wirePiston,
                WireDirection.UP,
                ClientWireConverter.toWireBlockState(pistonWorld),
                PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
        );
        steps.add(new ClientPrinterStateEngine.AtomicSequenceStep(
                new AtomicActionOp.InstantBreak(breakPistonReq),
                new PendingAction.PendingInstantBreak(0, now, bedrockSlot, wirePiston, true)
        ));

        WireBlockState reversedPistonState = ClientWireConverter.toWireBlockState(
                Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, layout.reversedFacing())
        );
        VerifiedPlaceC2S placeReversedReq = new VerifiedPlaceC2S(
                0,
                bedrockSlot,
                wirePiston,
                "minecraft:piston",
                "minecraft:piston",
                reversedPistonState,
                PrinterConstants.PLACE_FLAG_USE_OFFHAND
        );
        steps.add(new ClientPrinterStateEngine.AtomicSequenceStep(
                new AtomicActionOp.Place(placeReversedReq),
                new PendingAction.PendingPlace(
                        0, now, bedrockSlot, wirePiston, 1, true, "minecraft:piston", "minecraft:piston"
                )
        ));

        boolean dispatched = engine.scheduleAtomicSequence(mc, true, steps);
        if (!dispatched) {
            return;
        }
        transition(Stage.WAIT_RETRACTION);
    }

    private void tickWaitRetraction(ClientLevel level, ClientPrinterStateEngine engine) {
        WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(layout.pistonPos());
        if (ticksInStage < MIN_RETRACTION_WAIT_TICKS || engine.isPosPendingOrCooldown(wirePiston)) {
            if (ticksInStage > MAX_RETRACTION_WAIT_TICKS) {
                enterCleanup(false);
            }
            return;
        }

        BlockState pistonWorld = level.getBlockState(layout.pistonPos());
        if (pistonWorld.is(Blocks.MOVING_PISTON)) {
            if (ticksInStage > MAX_RETRACTION_WAIT_TICKS) {
                enterCleanup(false);
            }
            return;
        }

        enterCleanup(false);
    }

    private void tickCleanup(
            Minecraft mc,
            ClientLevel level,
            ClientPrinterStateEngine engine,
            ToolEvaluator.ToolCandidate pickaxe
    ) {
        if (ticksInStage > CLEANUP_TIMEOUT_TICKS) {
            transition(Stage.FAILED);
            return;
        }

        byte bedrockSlot = engine.bedrockHotbarSlot();

        // 1. Clean up redstone torch (standing or wall) if still present.
        BlockState torchWorld = level.getBlockState(layout.torchPos());
        if (isRedstoneTorch(torchWorld)) {
            WireBlockPos wireTorch = ClientWireConverter.toWireBlockPos(layout.torchPos());
            if (!engine.isPosPendingOrCooldown(wireTorch) && engine.canScheduleNewRequests()) {
                engine.scheduleInstantBreak(
                        mc,
                        bedrockSlot,
                        wireTorch,
                        WireDirection.UP,
                        ClientWireConverter.toWireBlockState(torchWorld),
                        false
                );
            }
            return;
        }

        // 2. Clean up piston (wait if still MOVING_PISTON).
        BlockState pistonWorld = level.getBlockState(layout.pistonPos());
        if (pistonWorld.is(Blocks.MOVING_PISTON)) {
            return;
        }
        if (pistonWorld.is(Blocks.PISTON)) {
            ClientPrinterStateEngine.EnsureResult pickReady = engine.ensureItemInHotbar(
                    mc, bedrockSlot, pickaxe.itemId(), pickaxe.durabilityPredicate()
            );
            if (pickReady != ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
                return;
            }
            WireBlockPos wirePiston = ClientWireConverter.toWireBlockPos(layout.pistonPos());
            if (!engine.isPosPendingOrCooldown(wirePiston) && engine.canScheduleNewRequests()) {
                engine.scheduleInstantBreak(
                        mc,
                        bedrockSlot,
                        wirePiston,
                        WireDirection.UP,
                        ClientWireConverter.toWireBlockState(pistonWorld),
                        true,
                        PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                );
            }
            return;
        }

        // 3. Clean up temporary support block if placed by this task.
        if (layout.needsSupport() && layout.supportPos() != null && layout.supportBlock() != null) {
            BlockState supportWorld = level.getBlockState(layout.supportPos());
            if (supportWorld.is(layout.supportBlock())) {
                if (layout.supportExpectsToolDamage()) {
                    ClientPrinterStateEngine.EnsureResult pickReady = engine.ensureItemInHotbar(
                            mc, bedrockSlot, pickaxe.itemId(), pickaxe.durabilityPredicate()
                    );
                    if (pickReady != ClientPrinterStateEngine.EnsureResult.READY_IN_HOTBAR) {
                        return;
                    }
                }
                WireBlockPos wireSupport = ClientWireConverter.toWireBlockPos(layout.supportPos());
                if (!engine.isPosPendingOrCooldown(wireSupport) && engine.canScheduleNewRequests()) {
                    engine.scheduleInstantBreak(
                            mc,
                            bedrockSlot,
                            wireSupport,
                            WireDirection.UP,
                            ClientWireConverter.toWireBlockState(supportWorld),
                            layout.supportExpectsToolDamage(),
                            layout.supportExpectsToolDamage()
                                    ? PrinterConstants.BREAK_FLAG_SWITCH_SELECTED_SLOT
                                    : (byte) 0
                    );
                }
                return;
            }
        }

        transition(failedBeforeCleanup ? Stage.FAILED : Stage.DONE);
    }

    private void enterCleanup(boolean failed) {
        if (failed) {
            this.failedBeforeCleanup = true;
        }
        transition(Stage.CLEANUP);
    }

    private void transition(Stage next) {
        this.stage = next;
        this.ticksInStage = 0;
    }

    private static boolean isRedstoneTorch(BlockState state) {
        return state.is(Blocks.REDSTONE_TORCH) || state.is(Blocks.REDSTONE_WALL_TORCH);
    }
}
