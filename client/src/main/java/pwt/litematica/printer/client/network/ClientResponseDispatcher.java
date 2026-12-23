package pwt.litematica.printer.client.network;

import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pwt.litematica.printer.client.compat.EasyPlaceServerProtocolHandler;
import pwt.litematica.printer.client.compat.PlayerHeadPickHandler;
import pwt.litematica.printer.client.mode.print.SignTextSyncPlanner;
import pwt.litematica.printer.client.state.ClientPrinterStateEngine;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.AtomicActionSequenceS2C;
import pwt.litematica.printer.common.protocol.BreakStatus;
import pwt.litematica.printer.common.protocol.CreativePickItemS2C;
import pwt.litematica.printer.common.protocol.GivePlayerHeadS2C;
import pwt.litematica.printer.common.protocol.InteractStatus;
import pwt.litematica.printer.common.protocol.MergeItemS2C;
import pwt.litematica.printer.common.protocol.PlaceStatus;
import pwt.litematica.printer.common.protocol.SignUpdateStatus;
import pwt.litematica.printer.common.protocol.SwapAndMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapAndPlaceS2C;
import pwt.litematica.printer.common.protocol.SwapItemS2C;
import pwt.litematica.printer.common.protocol.VerifiedInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedInteractS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiInstantBreakS2C;
import pwt.litematica.printer.common.protocol.VerifiedMultiPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedPlaceS2C;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateS2C;

/**
 * Dispatches S2C action confirmations into {@link ClientPrinterStateEngine}
 * for {@code InFlightRequestRing} reconciliation and Tail Replay.
 */
public final class ClientResponseDispatcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(PrinterConstants.MOD_ID + "/dispatch");

    private ClientResponseDispatcher() {
    }

    public static void onVerifiedPlace(Minecraft mc, VerifiedPlaceS2C resp) {
        if (EasyPlaceServerProtocolHandler.get().onVerifiedPlace(mc, resp)) {
            return;
        }
        if (resp.status() == PlaceStatus.UNKNOWN_BLOCK) {
            LOGGER.debug("Server reported UNKNOWN_BLOCK for requestId={}", resp.requestId());
        }
        ClientPrinterStateEngine.get().onVerifiedPlace(mc, resp);
    }

    public static void onVerifiedMultiPlace(Minecraft mc, VerifiedMultiPlaceS2C resp) {
        ClientPrinterStateEngine.get().onVerifiedMultiPlace(mc, resp);
    }

    public static void onSwapItem(Minecraft mc, SwapItemS2C resp) {
        ClientPrinterStateEngine.get().onSwapItem(mc, resp);
    }

    public static void onSwapAndPlace(Minecraft mc, SwapAndPlaceS2C resp) {
        if (EasyPlaceServerProtocolHandler.get().onSwapAndPlace(mc, resp)) {
            return;
        }
        ClientPrinterStateEngine.get().onSwapAndPlace(mc, resp);
    }

    public static void onSwapAndMultiPlace(Minecraft mc, SwapAndMultiPlaceS2C resp) {
        ClientPrinterStateEngine.get().onSwapAndMultiPlace(mc, resp);
    }

    public static void onVerifiedInteract(Minecraft mc, VerifiedInteractS2C resp) {
        if (resp.status() == InteractStatus.UNKNOWN_BLOCK || resp.status() == InteractStatus.UNKNOWN_ITEM) {
            LOGGER.debug("Server reported {} for interact requestId={}", resp.status(), resp.requestId());
        }
        ClientPrinterStateEngine.get().onVerifiedInteract(mc, resp);
    }

    public static void onVerifiedInstantBreak(Minecraft mc, VerifiedInstantBreakS2C resp) {
        if (resp.status() == BreakStatus.UNKNOWN_BLOCK) {
            LOGGER.debug("Server reported UNKNOWN_BLOCK for break requestId={}", resp.requestId());
        }
        ClientPrinterStateEngine.get().onVerifiedInstantBreak(mc, resp);
    }

    public static void onVerifiedMultiInstantBreak(Minecraft mc, VerifiedMultiInstantBreakS2C resp) {
        ClientPrinterStateEngine.get().onVerifiedMultiInstantBreak(mc, resp);
    }

    public static void onVerifiedSignUpdate(Minecraft mc, VerifiedSignUpdateS2C resp) {
        if (resp.status() != SignUpdateStatus.SUCCESS && resp.status() != SignUpdateStatus.NO_CHANGE) {
            LOGGER.debug("Server reported {} for sign update requestId={} at {}", resp.status(), resp.requestId(), resp.pos());
        }
        SignTextSyncPlanner.get().onServerResponse(resp);
    }

    public static void onGivePlayerHead(Minecraft mc, GivePlayerHeadS2C resp) {
        PlayerHeadPickHandler.get().onServerResponse(mc, resp);
    }

    public static void onCreativePickItem(Minecraft mc, CreativePickItemS2C resp) {
        ClientPrinterStateEngine.get().onCreativePickItem(mc, resp);
    }

    public static void onMergeItem(Minecraft mc, MergeItemS2C resp) {
        ClientPrinterStateEngine.get().onMergeItem(mc, resp);
    }

    public static void onAtomicActionSequence(Minecraft mc, AtomicActionSequenceS2C resp) {
        ClientPrinterStateEngine.get().onAtomicActionSequence(mc, resp);
    }
}
