package pwt.litematica.printer.server.executor;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.gameevent.GameEvent;
import org.jetbrains.annotations.Nullable;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.SignUpdateStatus;
import pwt.litematica.printer.common.protocol.VerifiedSignUpdateC2S;
import pwt.litematica.printer.server.protocol.ServerWireConverter;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Server-verified executor for {@link VerifiedSignUpdateC2S}, writing sign text directly
 * without requiring the client to open the sign editing screen.
 */
public final class VerifiedSignUpdateExecutor {
    private VerifiedSignUpdateExecutor() {
    }

    public static void executeAsync(
            MinecraftServer server,
            ServerPlayer player,
            ServerSecurityGuard securityGuard,
            VerifiedSignUpdateC2S req,
            Consumer<SignUpdateStatus> onComplete
    ) {
        ServerSecurityGuard.PreCheckResult playerCheck = securityGuard.checkPlayerAndBudget(player, 1, false);
        if (playerCheck != ServerSecurityGuard.PreCheckResult.OK) {
            onComplete.accept(toSignUpdateStatus(playerCheck));
            return;
        }
        if (!player.mayBuild()) {
            onComplete.accept(SignUpdateStatus.PROTECTED);
            return;
        }

        ServerLevel level = player.level();
        BlockPos pos = ServerWireConverter.toBlockPos(req.pos());
        ServerSecurityGuard.PreCheckResult posCheck = securityGuard.checkWorldPos(server, player, level, pos);
        if (posCheck != ServerSecurityGuard.PreCheckResult.OK) {
            onComplete.accept(toSignUpdateStatus(posCheck));
            return;
        }

        SignUpdateStatus preCheck = validateEditableSign(player, level, pos, req.frontText());
        if (preCheck != null) {
            onComplete.accept(preCheck);
            return;
        }

        SignBlockEntity sign = (SignBlockEntity) level.getBlockEntity(pos);
        List<String> sanitizedLines = new ArrayList<>(PrinterConstants.SIGN_LINE_COUNT);
        for (int i = 0; i < PrinterConstants.SIGN_LINE_COUNT; i++) {
            sanitizedLines.add(sanitizeLine(req.lines().get(i)));
        }

        boolean textFiltering = player.isTextFilteringEnabled();
        if (alreadyMatches(sign.getText(req.frontText()), sanitizedLines, textFiltering)) {
            onComplete.accept(SignUpdateStatus.NO_CHANGE);
            return;
        }

        CompletableFuture<List<FilteredText>> filterFuture = player.getTextFilter().processMessageBundle(sanitizedLines);
        if (filterFuture.isDone() && !filterFuture.isCompletedExceptionally()) {
            onComplete.accept(applyFilteredOnServerThread(player, level, pos, req.frontText(), filterFuture.join()));
            return;
        }

        filterFuture.whenCompleteAsync((filteredLines, err) -> {
            if (err != null || filteredLines == null) {
                onComplete.accept(SignUpdateStatus.NOT_EDITABLE);
                return;
            }
            if (!player.isAlive() || player.isSpectator() || player.isRemoved() || !player.mayBuild()) {
                onComplete.accept(SignUpdateStatus.PLAYER_INVALID);
                return;
            }
            if (player.level() != level || !level.isInWorldBounds(pos) || !level.hasChunkAt(pos)) {
                onComplete.accept(SignUpdateStatus.OUT_OF_BOUNDS);
                return;
            }
            onComplete.accept(applyFilteredOnServerThread(player, level, pos, req.frontText(), filteredLines));
        }, server);
    }

    private static @Nullable SignUpdateStatus validateEditableSign(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            boolean frontText
    ) {
        if (!level.hasChunkAt(pos) || !(level.getBlockEntity(pos) instanceof SignBlockEntity sign)) {
            return SignUpdateStatus.NOT_A_SIGN;
        }
        if (sign.isWaxed()) {
            return SignUpdateStatus.WAXED;
        }
        UUID editor = sign.getPlayerWhoMayEdit();
        if (editor != null && !editor.equals(player.getUUID())) {
            return SignUpdateStatus.LOCKED_BY_OTHER;
        }
        if (!hasEditablePlainText(sign.getText(frontText), player.isTextFilteringEnabled())) {
            return SignUpdateStatus.NOT_EDITABLE;
        }
        return null;
    }

    private static SignUpdateStatus applyFilteredOnServerThread(
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos,
            boolean frontText,
            List<FilteredText> filteredLines
    ) {
        SignUpdateStatus check = validateEditableSign(player, level, pos, frontText);
        if (check != null) {
            return check;
        }
        SignBlockEntity sign = (SignBlockEntity) level.getBlockEntity(pos);
        boolean textFiltering = player.isTextFilteringEnabled();
        sign.updateText(current -> applyLines(current, filteredLines, textFiltering), frontText);
        player.resetLastActionTime();
        level.gameEvent(GameEvent.BLOCK_CHANGE, pos, GameEvent.Context.of(player, sign.getBlockState()));
        return SignUpdateStatus.SUCCESS;
    }

    public static String sanitizeLine(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String stripped = ChatFormatting.stripFormatting(raw);
        if (stripped == null || stripped.isEmpty()) {
            return "";
        }
        if (stripped.length() > PrinterConstants.SIGN_MAX_LINE_LENGTH) {
            return stripped.substring(0, PrinterConstants.SIGN_MAX_LINE_LENGTH);
        }
        return stripped;
    }

    public static boolean hasEditablePlainText(SignText text, boolean textFilteringEnabled) {
        for (Component message : text.getMessages(textFilteringEnabled)) {
            if (!message.equals(CommonComponents.EMPTY) && !(message.getContents() instanceof PlainTextContents)) {
                return false;
            }
        }
        return true;
    }

    public static boolean alreadyMatches(SignText text, List<String> sanitizedLines, boolean textFilteringEnabled) {
        int count = Math.min(PrinterConstants.SIGN_LINE_COUNT, sanitizedLines.size());
        for (int i = 0; i < count; i++) {
            String expected = sanitizedLines.get(i);
            String actual = text.getMessage(i, textFilteringEnabled).getString();
            if (!actual.equals(expected)) {
                return false;
            }
        }
        return true;
    }

    public static SignText applyLines(SignText current, List<FilteredText> filteredLines, boolean textFilteringEnabled) {
        SignText updated = current;
        int count = Math.min(PrinterConstants.SIGN_LINE_COUNT, filteredLines.size());
        for (int i = 0; i < count; i++) {
            FilteredText line = filteredLines.get(i);
            Style style = updated.getMessage(i, textFilteringEnabled).getStyle();
            if (textFilteringEnabled) {
                updated = updated.setMessage(i, Component.literal(line.filteredOrEmpty()).setStyle(style));
            } else {
                updated = updated.setMessage(
                        i,
                        Component.literal(line.raw()).setStyle(style),
                        Component.literal(line.filteredOrEmpty()).setStyle(style)
                );
            }
        }
        return updated;
    }

    private static SignUpdateStatus toSignUpdateStatus(ServerSecurityGuard.PreCheckResult check) {
        return switch (check) {
            case OK -> SignUpdateStatus.SUCCESS;
            case NO_PERMISSION -> SignUpdateStatus.NO_PERMISSION;
            case PLAYER_INVALID -> SignUpdateStatus.PLAYER_INVALID;
            case CONTAINER_OPEN -> SignUpdateStatus.CONTAINER_OPEN;
            case RATE_LIMITED -> SignUpdateStatus.RATE_LIMITED;
            case OUT_OF_RANGE -> SignUpdateStatus.OUT_OF_RANGE;
            case OUT_OF_BOUNDS -> SignUpdateStatus.OUT_OF_BOUNDS;
            case PROTECTED -> SignUpdateStatus.PROTECTED;
        };
    }
}
