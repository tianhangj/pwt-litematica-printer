package pwt.litematica.printer.client.mode.print;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;

/**
 * Client-side "Prevent Intentional Game Design" guard preventing automatic bed
 * or respawn anchor interactions in dimensions where they explode.
 */
public final class ExplosionSafetyGuard {
    private ExplosionSafetyGuard() {
    }

    public static boolean isSafeToInteract(
            ClientLevel level,
            BlockPos pos,
            BlockState currentState,
            String expectedItemId
    ) {
        if (!PrinterSettings.get().preventIntentionalGameDesign()) {
            return true;
        }
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        Block block = currentState.getBlock();
        if (block instanceof BedBlock) {
            return !platform.isBedDangerous(level, pos);
        }
        if (block instanceof RespawnAnchorBlock) {
            if (platform.isRespawnAnchorSafe(level, pos)) {
                return true;
            }
            return "minecraft:glowstone".equals(expectedItemId)
                    && currentState.getValue(RespawnAnchorBlock.CHARGE) < RespawnAnchorBlock.MAX_CHARGES;
        }
        return true;
    }
}
