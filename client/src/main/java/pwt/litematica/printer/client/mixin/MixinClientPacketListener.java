package pwt.litematica.printer.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.mode.PrinterModeController;
import pwt.litematica.printer.client.scan.DirtyRegionTracker;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;

/**
 * Observes authoritative server inventory packets for dual-branch Fast Path vs Barrier Sync reconciliation.
 */
@Mixin(ClientPacketListener.class)
public abstract class MixinClientPacketListener {
    @Inject(method = "handleLogin", at = @At("TAIL"))
    private void pwt$onHandleLogin(ClientboundLoginPacket packet, CallbackInfo ci) {
        PrinterModeController.get().onEnterWorld(Minecraft.getInstance());
    }

    @Inject(method = "handleRespawn", at = @At("TAIL"))
    private void pwt$onHandleRespawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        PrinterModeController.get().onRespawn(Minecraft.getInstance());
    }

    @Inject(method = "handleContainerContent", at = @At("TAIL"))
    private void pwt$onHandleContainerContent(ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        ClientPrinterStateEngine.get().onServerContainerContent(Minecraft.getInstance(), packet);
    }

    @Inject(method = "handleContainerSetSlot", at = @At("TAIL"))
    private void pwt$onHandleContainerSetSlot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        ClientPrinterStateEngine.get().onServerContainerSetSlot(Minecraft.getInstance(), packet);
    }

    @Inject(method = "handleSetPlayerInventory", at = @At("TAIL"))
    private void pwt$onHandleSetPlayerInventory(ClientboundSetPlayerInventoryPacket packet, CallbackInfo ci) {
        ClientPrinterStateEngine.get().onServerSetPlayerInventory(Minecraft.getInstance(), packet);
    }

    @Inject(method = "handleBlockUpdate", at = @At("TAIL"))
    private void pwt$onHandleBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        boolean printerEnabled = PrinterModeController.get().isEnabled();
        OptimisticBlockPlacementTracker optimistic = OptimisticBlockPlacementTracker.get();
        boolean hasOptimistic = optimistic.hasPending();
        boolean shouldPrioritize = pwt$shouldPrioritizeServerRebuilds();
        if (!printerEnabled && !hasOptimistic && !shouldPrioritize) {
            return;
        }
        BlockPos pos = packet.getPos();
        BlockState state = packet.getBlockState();
        if (printerEnabled) {
            DirtyRegionTracker.get().markBlockDirty(pos);
        }
        if (hasOptimistic) {
            optimistic.onServerBlockUpdate(pos, state);
        }
        if (shouldPrioritize) {
            pwt$prioritizeNearbyBlockRebuild(pos, state);
        }
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"))
    private void pwt$onHandleChunkBlocksUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        boolean printerEnabled = PrinterModeController.get().isEnabled();
        OptimisticBlockPlacementTracker optimistic = OptimisticBlockPlacementTracker.get();
        boolean hasOptimistic = optimistic.hasPending();
        boolean shouldPrioritize = pwt$shouldPrioritizeServerRebuilds();
        if (!printerEnabled && !hasOptimistic && !shouldPrioritize) {
            return;
        }
        Minecraft mc = shouldPrioritize ? Minecraft.getInstance() : null;
        ClientLevel level = mc != null ? mc.level : null;
        LocalPlayer player = mc != null ? mc.player : null;
        double maxDistSq = shouldPrioritize ? pwt$rebuildPriorityDistanceSq() : 0.0;
        packet.runUpdates((pos, state) -> {
            if (printerEnabled) {
                DirtyRegionTracker.get().markBlockDirty(pos);
            }
            if (hasOptimistic) {
                optimistic.onServerBlockUpdate(pos, state);
            }
            if (level != null && player != null && pwt$isWithinDistSq(player, pos, maxDistSq)) {
                level.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL_IMMEDIATE);
            }
        });
    }

    @Unique
    private static boolean pwt$shouldPrioritizeServerRebuilds() {
        PrinterSettings settings = PrinterSettings.get();
        if (settings.optimisticBlockPlacement()) {
            return false;
        }
        return PrinterModeController.get().isEnabled() || settings.easyPlaceUseServerProtocol();
    }

    @Unique
    private static double pwt$rebuildPriorityDistanceSq() {
        double radius = Math.max(12.0, PrinterSettings.get().reachDistance() + 4.0);
        return radius * radius;
    }

    @Unique
    private static boolean pwt$isWithinDistSq(LocalPlayer player, BlockPos pos, double maxDistSq) {
        double dx = (pos.getX() + 0.5) - player.getX();
        double dy = (pos.getY() + 0.5) - player.getEyeY();
        double dz = (pos.getZ() + 0.5) - player.getZ();
        return dx * dx + dy * dy + dz * dz <= maxDistSq;
    }

    @Unique
    private static void pwt$prioritizeNearbyBlockRebuild(BlockPos pos, BlockState state) {
        if (!pwt$shouldPrioritizeServerRebuilds()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level != null && player != null && pwt$isWithinDistSq(player, pos, pwt$rebuildPriorityDistanceSq())) {
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL_IMMEDIATE);
        }
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"))
    private void pwt$onHandleLevelChunkWithLight(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        boolean printerEnabled = PrinterModeController.get().isEnabled();
        OptimisticBlockPlacementTracker optimistic = OptimisticBlockPlacementTracker.get();
        boolean hasOptimistic = optimistic.hasPending();
        if (!printerEnabled && !hasOptimistic) {
            return;
        }
        //#if MC >= 260300
        //$$ int chunkX = packet.x();
        //$$ int chunkZ = packet.z();
        //#else
        int chunkX = packet.getX();
        int chunkZ = packet.getZ();
        //#endif
        if (printerEnabled) {
            DirtyRegionTracker.get().markChunkDirty(chunkX, chunkZ);
        }
        if (hasOptimistic) {
            optimistic.onServerChunkLoad(chunkX, chunkZ);
        }
    }
}
