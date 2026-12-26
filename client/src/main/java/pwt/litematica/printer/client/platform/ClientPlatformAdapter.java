package pwt.litematica.printer.client.platform;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.logic.ScanBox;

import java.util.List;

/**
 * Thin platform adapter isolating Minecraft / MaLiLib / Litematica / input differences
 * across 26.1.2, 26.2, and 26.3.
 */
public interface ClientPlatformAdapter {
    static ClientPlatformAdapter get() {
        return ClientPlatformAdapterImpl.INSTANCE;
    }

    String minecraftVersion();

    int minecraftVersionCode();

    @Nullable Screen getCurrentScreen(Minecraft mc);

    void setCurrentScreen(Minecraft mc, @Nullable Screen screen);

    void showOverlayMessage(Minecraft mc, Component message, boolean tinted);

    void sendChatMessage(Minecraft mc, Component message);

    boolean isDirtPathBlock(Block block);

    boolean isRedstoneWireBlock(Block block);

    boolean isPositionWithinRenderLayer(BlockPos pos);

    @Nullable ScanBox clampToRenderLayer(ScanBox box);

    boolean isSchematicBlock(BlockPos pos);

    List<ScanBox> getSchematicPlacementBoxes();

    List<ScanBox> getSelectionBoxes();

    @Nullable Level getSchematicWorld();

    void notifySchematicVerifierBlockChange(BlockPos pos);

    void notifySchematicChunkRenderUpdate(int chunkX, int chunkZ);

    boolean isStrippableLogPair(Block currentBlock, Block targetBlock);

    boolean isFlattenableToPath(Block block);

    boolean isTillableToFarmland(Block block);

    boolean isAxe(ItemStack stack);

    boolean isShovel(ItemStack stack);

    boolean isHoe(ItemStack stack);

    boolean isPickaxe(ItemStack stack);

    boolean isCompostable(ItemStack stack);

    String[] getSignTextLines(SignBlockEntity sign, boolean front);

    boolean isBedDangerous(ClientLevel level, BlockPos pos);

    boolean isRespawnAnchorSafe(ClientLevel level, BlockPos pos);

    boolean doesWaterEvaporate(ClientLevel level, BlockPos pos);

    boolean canIceMeltIntoWaterBelow(BlockState belowState);

    boolean isGuiHidden(Minecraft mc);

    boolean isHudHidden(Minecraft mc);

    boolean isPrimaryMouseButton(@Nullable MouseButtonEvent event);

    boolean isSecondaryMouseButton(@Nullable MouseButtonEvent event);

    boolean isEscapeKey(@Nullable KeyEvent event);

    boolean isConfirmKey(@Nullable KeyEvent event);

    boolean isBackspaceKey(@Nullable KeyEvent event);

    void swingHand(LocalPlayer player, InteractionHand hand);
}
