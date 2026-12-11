package pwt.litematica.printer.server;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.server.network.ServerNetworkHandler;

/**
 * Server companion entrypoint fixed to Minecraft 26.1.2.
 */
public final class PwtPrinterServerMod implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger(PrinterConstants.SERVER_MOD_ID);

    @Override
    public void onInitialize() {
        ServerNetworkHandler.register();
        boolean quickShulkerLoaded = FabricLoader.getInstance().isModLoaded("quickshulker");
        LOGGER.info(
                "Initialized {} (protocolVersion={}, targetMc={}, quickshulker={})",
                PrinterConstants.SERVER_MOD_ID,
                PrinterConstants.PROTOCOL_VERSION,
                PrinterConstants.TARGET_SERVER_MC_VERSION,
                quickShulkerLoaded
        );
    }
}
