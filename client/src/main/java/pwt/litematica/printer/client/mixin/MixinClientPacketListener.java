package pwt.litematica.printer.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pwt.litematica.printer.client.mode.PrinterModeController;
import pwt.litematica.printer.client.scan.DirtyRegionTracker;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;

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
        DirtyRegionTracker.get().markBlockDirty(packet.getPos());
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"))
    private void pwt$onHandleChunkBlocksUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        packet.runUpdates((pos, state) -> DirtyRegionTracker.get().markBlockDirty(pos));
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"))
    private void pwt$onHandleLevelChunkWithLight(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        //#if MC >= 260300
        //$$ DirtyRegionTracker.get().markChunkDirty(packet.x(), packet.z());
        //#else
        DirtyRegionTracker.get().markChunkDirty(packet.getX(), packet.getZ());
        //#endif
    }
}
