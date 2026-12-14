package pwt.litematica.printer.client.compat;

import com.mojang.authlib.properties.Property;
import fi.dy.masa.litematica.util.RayTraceUtils;
import fi.dy.masa.litematica.util.WorldUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.util.StringUtils;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.client.config.PrinterSettings;
import pwt.litematica.printer.client.network.PrinterServerGuard;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.common.logic.PlayerHeadValidation;
import pwt.litematica.printer.common.protocol.GivePlayerHeadC2S;
import pwt.litematica.printer.common.protocol.GivePlayerHeadS2C;
import pwt.litematica.printer.common.protocol.PlayerHeadMode;
import pwt.litematica.printer.common.protocol.PlayerHeadStatus;
import pwt.litematica.printer.mcnet.PrinterPayloads;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Handles Ctrl+Middle-Click on player entities, world player heads, and schematic player heads
 * by requesting the matching player head from the companion server.
 */
public final class PlayerHeadPickHandler {
    private static final long DEDUP_COOLDOWN_MS = 100L;
    private static final int MAX_PENDING_ENTRIES = 64;
    private static final PlayerHeadPickHandler INSTANCE = new PlayerHeadPickHandler();

    private record HeadRequest(PlayerHeadMode mode, String value) {
    }

    private final AtomicInteger requestIdSeq = new AtomicInteger(1);
    private final Map<Integer, HeadRequest> pendingRequests = new ConcurrentHashMap<>();
    private long lastDispatchMs;

    private PlayerHeadPickHandler() {
    }

    public static PlayerHeadPickHandler get() {
        return INSTANCE;
    }

    public synchronized void clear() {
        pendingRequests.clear();
        lastDispatchMs = 0L;
    }

    public synchronized boolean tryHandleCtrlMiddleClick(Minecraft mc) {
        if (!PrinterSettings.get().ctrlMiddleClickPlayerHead()
                || !PrinterServerGuard.get().isReady()
                || mc == null
                || mc.player == null
                || mc.level == null
                || mc.getConnection() == null
                || ClientPlatformAdapter.get().getCurrentScreen(mc) != null
                || !mc.player.isAlive()
                || mc.player.isSpectator()) {
            return false;
        }
        if (!mc.hasControlDown() && !GuiBase.isCtrlDown()) {
            return false;
        }

        HeadRequest request = resolveTargetRequest(mc);
        if (request == null) {
            return false;
        }

        long now = System.currentTimeMillis();
        if (now - lastDispatchMs < DEDUP_COOLDOWN_MS) {
            return true;
        }
        lastDispatchMs = now;

        if (pendingRequests.size() >= MAX_PENDING_ENTRIES) {
            pendingRequests.clear();
        }
        int requestId = nextRequestId();
        pendingRequests.put(requestId, request);
        ClientPlayNetworking.send(new PrinterPayloads.GivePlayerHeadC2SPayload(
                new GivePlayerHeadC2S(requestId, request.mode(), request.value())
        ));
        return true;
    }

    public void onServerResponse(Minecraft mc, GivePlayerHeadS2C resp) {
        HeadRequest req = pendingRequests.remove(resp.requestId());
        if (mc == null || mc.player == null) {
            return;
        }
        String text;
        if (resp.status() == PlayerHeadStatus.SUCCESS) {
            if (req != null && req.mode() == PlayerHeadMode.PLAYER_NAME) {
                text = StringUtils.translate("pwt_printer.message.player_head_given_name", req.value());
            } else {
                text = StringUtils.translate("pwt_printer.message.player_head_given_texture");
            }
        } else {
            text = StringUtils.translate("pwt_printer.message.player_head_failed", resp.status().name());
        }
        ClientPlatformAdapter.get().showOverlayMessage(mc, Component.literal(text), false);
    }

    private static @Nullable HeadRequest resolveTargetRequest(Minecraft mc) {
        if (mc.hitResult instanceof EntityHitResult entityHit && entityHit.getEntity() instanceof Player targetPlayer) {
            String name = targetPlayer.getGameProfile().name();
            if (name == null || name.isBlank()) {
                name = targetPlayer.getScoreboardName();
            }
            if (name != null) {
                String trimmed = name.trim();
                if (PlayerHeadValidation.isValidPlayerName(trimmed)) {
                    return new HeadRequest(PlayerHeadMode.PLAYER_NAME, trimmed);
                }
            }
        }

        Entity camera = mc.getCameraEntity() != null ? mc.getCameraEntity() : mc.player;
        double reach = WorldUtils.getValidBlockRange(mc);
        RayTraceUtils.RayTraceWrapper trace = RayTraceUtils.getGenericTraceNoFluids(mc.level, camera, reach);
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();

        if (trace != null && trace.getBlockHitResult() != null) {
            BlockPos pos = trace.getBlockHitResult().getBlockPos();
            if (trace.getHitType() == RayTraceUtils.RayTraceWrapper.HitType.SCHEMATIC_BLOCK) {
                HeadRequest schemReq = extractFromLevel(schematicWorld, pos);
                if (schemReq != null) {
                    return schemReq;
                }
            } else if (trace.getHitType() == RayTraceUtils.RayTraceWrapper.HitType.VANILLA_BLOCK) {
                HeadRequest worldReq = extractFromLevel(mc.level, pos);
                if (worldReq != null) {
                    return worldReq;
                }
                if (ClientPlatformAdapter.get().isPositionWithinRenderLayer(pos)) {
                    HeadRequest schemFallback = extractFromLevel(schematicWorld, pos);
                    if (schemFallback != null) {
                        return schemFallback;
                    }
                }
            }
        }

        if (mc.hitResult instanceof BlockHitResult blockHit) {
            return extractFromLevel(mc.level, blockHit.getBlockPos());
        }
        return null;
    }

    private static @Nullable HeadRequest extractFromLevel(@Nullable Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return null;
        }
        BlockState state = level.getBlockState(pos);
        if (!state.is(Blocks.PLAYER_HEAD) && !state.is(Blocks.PLAYER_WALL_HEAD)) {
            return null;
        }
        if (!(level.getBlockEntity(pos) instanceof SkullBlockEntity skull)) {
            return null;
        }
        ResolvableProfile profile = skull.getOwnerProfile();
        if (profile == null) {
            profile = skull.components().get(DataComponents.PROFILE);
        }
        if (profile == null) {
            return null;
        }
        for (Property prop : profile.partialProfile().properties().get("textures")) {
            String value = prop.value();
            if (value != null) {
                String trimmed = value.trim();
                if (PlayerHeadValidation.isValidTextureValue(trimmed)) {
                    return new HeadRequest(PlayerHeadMode.TEXTURE, trimmed);
                }
            }
        }
        Optional<String> nameOpt = profile.name();
        if (nameOpt.isEmpty() || nameOpt.get().isBlank()) {
            String partialName = profile.partialProfile().name();
            if (partialName != null && !partialName.isBlank()) {
                nameOpt = Optional.of(partialName);
            }
        }
        if (nameOpt.isPresent()) {
            String trimmedName = nameOpt.get().trim();
            if (PlayerHeadValidation.isValidPlayerName(trimmedName)) {
                return new HeadRequest(PlayerHeadMode.PLAYER_NAME, trimmedName);
            }
        }
        return null;
    }

    private int nextRequestId() {
        int next = requestIdSeq.getAndIncrement();
        if (next <= 0) {
            requestIdSeq.set(1);
            return 1;
        }
        return next;
    }
}
