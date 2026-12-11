package pwt.litematica.printer.client.network;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.ProtocolHelloS2C;

/**
 * Tracks companion server handshake status and disables all printer automation
 * whenever a compatible companion server is absent or has a protocol mismatch.
 */
public final class PrinterServerGuard {
    public enum State {
        DISCONNECTED,
        MISSING_SERVER,
        PROTOCOL_MISMATCH,
        READY
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(PrinterConstants.MOD_ID + "/guard");
    private static final long NOTIFY_COOLDOWN_MS = 2000L;
    private static final PrinterServerGuard INSTANCE = new PrinterServerGuard();

    private final ServerCompatFilter compatFilter = new ServerCompatFilter();
    private volatile State state = State.DISCONNECTED;
    private volatile @Nullable ProtocolHelloS2C serverHello;
    private volatile long lastNotifyMs;

    private PrinterServerGuard() {
    }

    public static PrinterServerGuard get() {
        return INSTANCE;
    }

    public ServerCompatFilter compatFilter() {
        return compatFilter;
    }

    public State state() {
        return state;
    }

    public @Nullable ProtocolHelloS2C serverHello() {
        return serverHello;
    }

    public boolean isReady() {
        return state == State.READY;
    }

    public synchronized void onJoinServer() {
        state = State.MISSING_SERVER;
        serverHello = null;
        lastNotifyMs = 0L;
        compatFilter.reset();
        LOGGER.info("Joined server: printer automation locked ({}) awaiting ProtocolHelloS2C", state);
    }

    public synchronized void onDisconnect() {
        state = State.DISCONNECTED;
        serverHello = null;
        lastNotifyMs = 0L;
        compatFilter.reset();
        LOGGER.info("Disconnected from server: printer guard state reset to {}", state);
    }

    public synchronized void onServerHello(Minecraft mc, ProtocolHelloS2C hello) {
        serverHello = hello;
        if (hello.protocolVersion() != PrinterConstants.PROTOCOL_VERSION) {
            state = State.PROTOCOL_MISMATCH;
            compatFilter.reset();
            LOGGER.warn(
                    "Protocol version mismatch with companion server: serverProtocol={} vs clientProtocol={} (serverMc={})",
                    hello.protocolVersion(),
                    PrinterConstants.PROTOCOL_VERSION,
                    hello.serverMcVersion()
            );
            notifyLocked(mc);
            return;
        }

        state = State.READY;
        compatFilter.rebuildForServer(hello.serverMcVersion(), hello.serverDataVersion());
        LOGGER.info(
                "Handshake READY: protocol={}, serverMc={}, serverDataVersion={}, maxBatch={}, maxActionsPerTick={}, capabilities={}, unsupportedBlocks={}, unsupportedItems={}",
                hello.protocolVersion(),
                hello.serverMcVersion(),
                hello.serverDataVersion(),
                hello.maxBatchSize(),
                hello.maxActionsPerTick(),
                hello.capabilities(),
                compatFilter.unsupportedBlockCount(),
                compatFilter.unsupportedItemCount()
        );
    }

    public boolean ensureReadyOrNotify(Minecraft mc) {
        if (state == State.READY) {
            return true;
        }
        notifyLocked(mc);
        return false;
    }

    private void notifyLocked(Minecraft mc) {
        long now = System.currentTimeMillis();
        if (now - lastNotifyMs < NOTIFY_COOLDOWN_MS) {
            return;
        }
        lastNotifyMs = now;

        String text;
        if (state == State.PROTOCOL_MISMATCH && serverHello != null) {
            text = String.format(
                    "服务端伴生模组协议版本不匹配（服务端 v%d，客户端 v%d），功能已禁用",
                    serverHello.protocolVersion(),
                    PrinterConstants.PROTOCOL_VERSION
            );
        } else {
            text = "未检测到兼容的服务端伴生模组，功能已禁用";
        }
        LOGGER.warn("Printer disabled (state={}): {}", state, text);

        Component msg = Component.literal("[PWT Printer] " + text);
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        platform.showOverlayMessage(mc, msg, false);
        if (mc.player != null) {
            platform.sendChatMessage(mc, msg);
        }
    }
}
