package pwt.litematica.printer.client.mode.print;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.client.state.ClientWireConverter;
import pwt.litematica.printer.client.state.OptimisticBlockPlacementTracker;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateC2S;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateS2C;
import pwt.litematica.printer.mcnet.PrinterPayloads;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Synchronizes sign front/back text from the schematic world to already-placed world signs
 * via {@link VerifiedSignUpdateC2S} without opening the vanilla sign editing screen.
 */
public final class SignTextSyncPlanner {
    private static final long SYNC_COOLDOWN_MS = 2000L;
    private static final long SUCCESS_COOLDOWN_MS = 500L;
    private static final long LONG_BACKOFF_MS = 10_000L;
    private static final SignTextSyncPlanner INSTANCE = new SignTextSyncPlanner();

    private record SignSideKey(BlockPos pos, boolean front) {
    }

    private final Map<SignSideKey, Long> cooldownUntilMs = new ConcurrentHashMap<>();
    private final AtomicInteger requestIdSeq = new AtomicInteger(1);

    private SignTextSyncPlanner() {
    }

    public static SignTextSyncPlanner get() {
        return INSTANCE;
    }

    public void clear() {
        cooldownUntilMs.clear();
    }

    public void trySync(Minecraft mc, ClientLevel clientLevel, Level schematicWorld, BlockPos pos) {
        if (!PrinterSettings.get().copySignText()
                || !PrinterServerGuard.get().isReady()
                || mc.getConnection() == null
                || OptimisticBlockPlacementTracker.get().hasPendingAt(pos)) {
            return;
        }
        BlockEntity worldBe = clientLevel.getBlockEntity(pos);
        BlockEntity schemBe = schematicWorld.getBlockEntity(pos);
        if (!(worldBe instanceof SignBlockEntity worldSign) || !(schemBe instanceof SignBlockEntity schemSign)) {
            return;
        }
        if (worldSign.isWaxed()) {
            return;
        }

        long now = System.currentTimeMillis();
        ClientPlatformAdapter platform = ClientPlatformAdapter.get();
        BlockPos immutablePos = pos.immutable();
        syncSide(platform, immutablePos, worldSign, schemSign, true, now);
        syncSide(platform, immutablePos, worldSign, schemSign, false, now);
    }

    public void onServerResponse(VerifiedSignUpdateS2C resp) {
        BlockPos pos = new BlockPos(resp.pos().x(), resp.pos().y(), resp.pos().z());
        SignSideKey key = new SignSideKey(pos, resp.frontText());
        long now = System.currentTimeMillis();
        long backoff = switch (resp.status()) {
            case SUCCESS, NO_CHANGE -> SUCCESS_COOLDOWN_MS;
            case WAXED, NOT_EDITABLE, PROTECTED, NO_PERMISSION -> LONG_BACKOFF_MS;
            default -> SYNC_COOLDOWN_MS;
        };
        cooldownUntilMs.put(key, now + backoff);
    }

    private void syncSide(
            ClientPlatformAdapter platform,
            BlockPos pos,
            SignBlockEntity worldSign,
            SignBlockEntity schemSign,
            boolean front,
            long now
    ) {
        SignSideKey key = new SignSideKey(pos, front);
        Long cooldownUntil = cooldownUntilMs.get(key);
        if (cooldownUntil != null && now < cooldownUntil) {
            return;
        }
        String[] schemLines = platform.getSignTextLines(schemSign, front);
        String[] worldLines = platform.getSignTextLines(worldSign, front);
        if (Arrays.equals(schemLines, worldLines)) {
            return;
        }
        boolean anyNonEmpty = false;
        for (String line : schemLines) {
            if (line != null && !line.isEmpty()) {
                anyNonEmpty = true;
                break;
            }
        }
        if (!anyNonEmpty) {
            return;
        }

        List<String> normalized = List.of(
                normalizeLine(schemLines, 0),
                normalizeLine(schemLines, 1),
                normalizeLine(schemLines, 2),
                normalizeLine(schemLines, 3)
        );
        cooldownUntilMs.put(key, now + SYNC_COOLDOWN_MS);
        int reqId = requestIdSeq.getAndIncrement();
        ClientPlayNetworking.send(new PrinterPayloads.VerifiedSignUpdateC2SPayload(
                new VerifiedSignUpdateC2S(reqId, ClientWireConverter.toWireBlockPos(pos), front, normalized)
        ));
    }

    private static String normalizeLine(String[] lines, int index) {
        if (lines == null || index >= lines.length || lines[index] == null) {
            return "";
        }
        String s = lines[index];
        if (s.length() > PrinterConstants.SIGN_MAX_LINE_LENGTH) {
            return s.substring(0, PrinterConstants.SIGN_MAX_LINE_LENGTH);
        }
        return s;
    }
}
