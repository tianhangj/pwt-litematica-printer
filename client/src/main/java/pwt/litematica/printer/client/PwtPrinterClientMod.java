package pwt.litematica.printer.client;

import fi.dy.masa.malilib.event.InitializationHandler;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.client.compat.QuickShulkerClientBridge;
import pwt.litematica.printer.client.config.PrinterInitHandler;
import pwt.litematica.printer.client.network.ClientNetworkHandler;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.common.PrinterConstants;

/**
 * Multi-version client entrypoint for Minecraft 26.1.2 / 26.2 / 26.3.
 */
public final class PwtPrinterClientMod implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger(PrinterConstants.MOD_ID);

    @Override
    public void onInitializeClient() {
        ClientNetworkHandler.register();
        QuickShulkerClientBridge.registerUseItemCoordinator();
        InitializationHandler.getInstance().registerInitializationHandler(new PrinterInitHandler());
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        FabricLoader loader = FabricLoader.getInstance();
        LOGGER.info(
                "Initialized {} client (adapterMc={}, versionCode={}, protocolVersion={}, malilib={}, litematica={}, quickshulker={})",
                PrinterConstants.MOD_ID,
                platform.minecraftVersion(),
                platform.minecraftVersionCode(),
                PrinterConstants.PROTOCOL_VERSION,
                loader.isModLoaded("malilib"),
                loader.isModLoaded("litematica"),
                loader.isModLoaded("quickshulker")
        );
    }
}
