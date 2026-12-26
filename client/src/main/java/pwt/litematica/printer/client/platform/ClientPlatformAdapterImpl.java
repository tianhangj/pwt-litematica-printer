package pwt.litematica.printer.client.platform;

import com.mojang.blaze3d.platform.InputConstants;
import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import fi.dy.masa.litematica.schematic.placement.SubRegionPlacement;
import fi.dy.masa.litematica.schematic.verifier.SchematicVerifier;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.selection.SelectionMode;
import fi.dy.masa.litematica.util.SchematicWorldRefresher;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
//#if MC >= 260300
//$$ import net.minecraft.world.level.block.entity.SignTextSlot;
//#endif
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.common.logic.ScanBox;
import pwt.litematica.printer.common.logic.StrippableBlocksCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Preprocessor-backed implementation of {@link ClientPlatformAdapter}.
 */
public final class ClientPlatformAdapterImpl implements ClientPlatformAdapter {
    public static final ClientPlatformAdapterImpl INSTANCE = new ClientPlatformAdapterImpl();

    private ClientPlatformAdapterImpl() {
    }

    @Override
    public String minecraftVersion() {
        //#if MC >= 260300
        //$$ return "26.3";
        //#elseif MC >= 260200
        //$$ return "26.2";
        //#else
        return "26.1.2";
        //#endif
    }

    @Override
    public int minecraftVersionCode() {
        //#if MC >= 260300
        //$$ return 260300;
        //#elseif MC >= 260200
        //$$ return 260200;
        //#else
        return 260102;
        //#endif
    }

    @Override
    public @Nullable Screen getCurrentScreen(Minecraft mc) {
        //#if MC >= 260200
        //$$ return mc.gui.screen();
        //#else
        return mc.screen;
        //#endif
    }

    @Override
    public void setCurrentScreen(Minecraft mc, @Nullable Screen screen) {
        //#if MC >= 260200
        //$$ mc.gui.setScreen(screen);
        //#else
        mc.setScreen(screen);
        //#endif
    }

    @Override
    public void showOverlayMessage(Minecraft mc, Component message, boolean tinted) {
        //#if MC >= 260200
        //$$ mc.gui.hud.setOverlayMessage(message, tinted);
        //#else
        mc.gui.setOverlayMessage(message, tinted);
        //#endif
    }

    @Override
    public void sendChatMessage(Minecraft mc, Component message) {
        //#if MC >= 260200
        //$$ mc.gui.hud.getChat().addClientSystemMessage(message);
        //#else
        mc.gui.getChat().addClientSystemMessage(message);
        //#endif
    }

    @Override
    public boolean isDirtPathBlock(Block block) {
        //#if MC >= 260300
        //$$ return block instanceof net.minecraft.world.level.block.PathBlock;
        //#else
        return block instanceof net.minecraft.world.level.block.DirtPathBlock;
        //#endif
    }

    @Override
    public boolean isRedstoneWireBlock(Block block) {
        //#if MC >= 260300
        //$$ return block instanceof net.minecraft.world.level.block.RedstoneWireBlock;
        //#else
        return block instanceof net.minecraft.world.level.block.RedStoneWireBlock;
        //#endif
    }

    @Override
    public boolean isPositionWithinRenderLayer(BlockPos pos) {
        return DataManager.getRenderLayerRange().isPositionWithinRange(pos);
    }

    @Override
    public @Nullable ScanBox clampToRenderLayer(ScanBox box) {
        if (box == null) {
            return null;
        }
        var clamped = DataManager.getRenderLayerRange().getClampedArea(
                box.minX(), box.minY(), box.minZ(),
                box.maxX(), box.maxY(), box.maxZ()
        );
        if (clamped == null) {
            return null;
        }
        int minX = clamped.minX();
        int minY = clamped.minY();
        int minZ = clamped.minZ();
        int maxX = clamped.maxX();
        int maxY = clamped.maxY();
        int maxZ = clamped.maxZ();
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            return null;
        }
        return new ScanBox(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public boolean isSchematicBlock(BlockPos pos) {
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        List<SchematicPlacementManager.PlacementPart> parts = manager.getAllPlacementsTouchingChunk(pos);
        for (SchematicPlacementManager.PlacementPart part : parts) {
            //#if MC >= 260200
            //$$ if (part.getBox().contains(pos)) {
            //#else
            if (part.getBox().containsPos(pos)) {
            //#endif
                return true;
            }
        }
        return false;
    }

    @Override
    public List<ScanBox> getSchematicPlacementBoxes() {
        List<ScanBox> result = new ArrayList<>();
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        for (SchematicPlacement placement : manager.getAllSchematicsPlacements()) {
            if (!placement.matchesRequirement(SubRegionPlacement.RequiredEnabled.RENDERING_ENABLED)) {
                continue;
            }
            Map<String, Box> boxes = placement.getSubRegionBoxes(SubRegionPlacement.RequiredEnabled.RENDERING_ENABLED);
            for (Box box : boxes.values()) {
                ScanBox scanBox = toScanBox(box);
                if (scanBox != null) {
                    result.add(scanBox);
                }
            }
        }
        return result;
    }

    @Override
    public List<ScanBox> getSelectionBoxes() {
        AreaSelection selection = DataManager.getSelectionManager().getCurrentSelection();
        if (selection == null) {
            return List.of();
        }
        List<ScanBox> result = new ArrayList<>();
        if (DataManager.getSelectionManager().getSelectionMode() == SelectionMode.NORMAL) {
            for (Box box : selection.getAllSubRegionBoxes()) {
                ScanBox scanBox = toScanBox(box);
                if (scanBox != null) {
                    result.add(scanBox);
                }
            }
        } else {
            var simple = DataManager.getSimpleArea();
            if (simple != null) {
                Box box = selection.getSubRegionBox(simple.getName());
                ScanBox scanBox = toScanBox(box);
                if (scanBox != null) {
                    result.add(scanBox);
                }
            }
        }
        return result;
    }

    @Override
    public @Nullable Level getSchematicWorld() {
        return SchematicWorldHandler.getSchematicWorld();
    }

    @Override
    public void notifySchematicVerifierBlockChange(BlockPos pos) {
        if (pos != null) {
            SchematicVerifier.markVerifierBlockChanges(pos);
        }
    }

    @Override
    public void notifySchematicChunkRenderUpdate(int chunkX, int chunkZ) {
        if (Configs.Visuals.ENABLE_RENDERING.getBooleanValue()
                && Configs.Visuals.ENABLE_SCHEMATIC_RENDERING.getBooleanValue()) {
            SchematicWorldRefresher.INSTANCE.markSchematicChunksForRenderUpdate(chunkX, chunkZ);
        }
    }

    @Override
    public boolean isStrippableLogPair(Block currentBlock, Block targetBlock) {
        return StrippableBlocksCatalog.isStrippablePair(
                ClientWireConverter.getBlockId(currentBlock),
                ClientWireConverter.getBlockId(targetBlock)
        );
    }

    @Override
    public boolean isFlattenableToPath(Block block) {
        return StrippableBlocksCatalog.isFlattenableToPath(ClientWireConverter.getBlockId(block));
    }

    @Override
    public boolean isTillableToFarmland(Block block) {
        return StrippableBlocksCatalog.isTillableToFarmland(ClientWireConverter.getBlockId(block));
    }

    @Override
    public boolean isAxe(ItemStack stack) {
        return !stack.isEmpty() && stack.is(ItemTags.AXES);
    }

    @Override
    public boolean isShovel(ItemStack stack) {
        return !stack.isEmpty() && stack.is(ItemTags.SHOVELS);
    }

    @Override
    public boolean isHoe(ItemStack stack) {
        return !stack.isEmpty() && stack.is(ItemTags.HOES);
    }

    @Override
    public boolean isPickaxe(ItemStack stack) {
        return !stack.isEmpty() && stack.is(ItemTags.PICKAXES);
    }

    @Override
    public boolean isCompostable(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        //#if MC >= 260300
        //$$ return stack.has(DataComponents.COMPOSTABLE);
        //#else
        return ComposterBlock.COMPOSTABLES.containsKey(stack.getItem());
        //#endif
    }

    @Override
    public String[] getSignTextLines(SignBlockEntity sign, boolean front) {
        String[] out = new String[4];
        //#if MC >= 260300
        //$$ SignText text = sign.getText(front ? SignTextSlot.FRONT : SignTextSlot.BACK);
        //$$ List<Component> msgs = text.getMessages(false);
        //$$ for (int i = 0; i < 4; i++) {
        //$$     out[i] = i < msgs.size() ? msgs.get(i).getString() : "";
        //$$ }
        //#else
        SignText text = front ? sign.getFrontText() : sign.getBackText();
        for (int i = 0; i < 4; i++) {
            out[i] = text.getMessage(i, false).getString();
        }
        //#endif
        return out;
    }

    @Override
    public boolean isBedDangerous(ClientLevel level, BlockPos pos) {
        //#if MC >= 260300
        //$$ return level.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos).destroyOnUse();
        //#else
        return level.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos).explodes();
        //#endif
    }

    @Override
    public boolean isRespawnAnchorSafe(ClientLevel level, BlockPos pos) {
        return Boolean.TRUE.equals(level.environmentAttributes().getValue(EnvironmentAttributes.RESPAWN_ANCHOR_WORKS, pos));
    }

    @Override
    public boolean doesWaterEvaporate(ClientLevel level, BlockPos pos) {
        return Boolean.TRUE.equals(level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos));
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean canIceMeltIntoWaterBelow(BlockState belowState) {
        //#if MC >= 260300
        //$$ return belowState.is(BlockTags.ICE_MELTS_WHEN_DESTROYED_ABOVE) || belowState.liquid();
        //#else
        return belowState.blocksMotion() || belowState.liquid();
        //#endif
    }

    @Override
    public boolean isGuiHidden(Minecraft mc) {
        //#if MC >= 260200
        //$$ return mc.gui.hud.isHidden();
        //#else
        return mc.options.hideGui;
        //#endif
    }

    @Override
    public boolean isHudHidden(Minecraft mc) {
        //#if MC >= 260200
        //$$ return mc.gui.hud.isHidden() || mc.gui.hud.getDebugOverlay().showDebugScreen();
        //#else
        return mc.options.hideGui || mc.gui.getDebugOverlay().showDebugScreen();
        //#endif
    }

    @Override
    public boolean isPrimaryMouseButton(@Nullable MouseButtonEvent event) {
        return event != null && event.button() == InputConstants.MOUSE_BUTTON_LEFT;
    }

    @Override
    public boolean isSecondaryMouseButton(@Nullable MouseButtonEvent event) {
        return event != null && event.button() == InputConstants.MOUSE_BUTTON_RIGHT;
    }

    @Override
    public boolean isEscapeKey(@Nullable KeyEvent event) {
        return event != null && event.key() == InputConstants.KEY_ESCAPE;
    }

    @Override
    public boolean isConfirmKey(@Nullable KeyEvent event) {
        return event != null && event.key() == InputConstants.KEY_RETURN;
    }

    @Override
    public boolean isBackspaceKey(@Nullable KeyEvent event) {
        return event != null && event.key() == InputConstants.KEY_BACKSPACE;
    }

    @Override
    public void swingHand(LocalPlayer player, InteractionHand hand) {
        //#if MC >= 260300
        //$$ player.swing(hand, net.minecraft.world.item.component.SwingAnimation.DEFAULT, true);
        //#else
        player.swing(hand);
        //#endif
    }

    private static @Nullable ScanBox toScanBox(@Nullable Box box) {
        if (box == null || box.getPos1() == null || box.getPos2() == null) {
            return null;
        }
        BlockPos p1 = box.getPos1();
        BlockPos p2 = box.getPos2();
        return ScanBox.fromCorners(p1.getX(), p1.getY(), p1.getZ(), p2.getX(), p2.getY(), p2.getZ());
    }
}
