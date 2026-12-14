package pwt.litematica.printer.server.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.logic.PlayerHeadValidation;
import pwt.litematica.printer.common.protocol.PlayerHeadMode;
import pwt.litematica.printer.common.protocol.PlayerHeadStatus;
import pwt.litematica.printer.server.executor.GivePlayerHeadExecutor;
import pwt.litematica.printer.server.security.ServerSecurityGuard;

/**
 * Registers {@code /pwthead} allowing any player to obtain player heads by player name or base64 texture.
 */
public final class PlayerHeadCommand {
    private PlayerHeadCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, ServerSecurityGuard securityGuard) {
        dispatcher.register(
                Commands.literal("pwthead")
                        .requires(CommandSourceStack::isPlayer)
                        .then(Commands.literal("name")
                                .then(Commands.argument("playerName", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                ctx.getSource().getOnlinePlayerNames(), builder
                                        ))
                                        .executes(ctx -> executeName(
                                                ctx.getSource(),
                                                securityGuard,
                                                StringArgumentType.getString(ctx, "playerName"),
                                                1
                                        ))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, PrinterConstants.PLAYER_HEAD_MAX_COMMAND_COUNT))
                                                .executes(ctx -> executeName(
                                                        ctx.getSource(),
                                                        securityGuard,
                                                        StringArgumentType.getString(ctx, "playerName"),
                                                        IntegerArgumentType.getInteger(ctx, "count")
                                                )))))
                        .then(Commands.literal("texture")
                                .then(Commands.argument("texture", StringArgumentType.greedyString())
                                        .executes(ctx -> executeTexture(
                                                ctx.getSource(),
                                                securityGuard,
                                                StringArgumentType.getString(ctx, "texture")
                                        ))))
        );
    }

    private static int executeName(
            CommandSourceStack source,
            ServerSecurityGuard securityGuard,
            String playerName,
            int count
    ) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[PWT Printer] Only players can use /pwthead."));
            return 0;
        }
        PlayerHeadStatus status = GivePlayerHeadExecutor.execute(
                player, securityGuard, PlayerHeadMode.PLAYER_NAME, playerName, count
        );
        return reportResult(source, status, PlayerHeadMode.PLAYER_NAME, playerName.trim(), count);
    }

    private static int executeTexture(
            CommandSourceStack source,
            ServerSecurityGuard securityGuard,
            String rawArg
    ) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[PWT Printer] Only players can use /pwthead."));
            return 0;
        }
        PlayerHeadValidation.ParsedTextureCommand parsed = PlayerHeadValidation.parseTextureCommandArg(rawArg);
        if (parsed == null) {
            source.sendFailure(Component.literal(
                    "[PWT Printer] Invalid texture payload or count (usage: /pwthead texture <base64> [1..64])."
            ));
            return 0;
        }
        PlayerHeadStatus status = GivePlayerHeadExecutor.execute(
                player, securityGuard, PlayerHeadMode.TEXTURE, parsed.textureValue(), parsed.count()
        );
        return reportResult(source, status, PlayerHeadMode.TEXTURE, "texture", parsed.count());
    }

    private static int reportResult(
            CommandSourceStack source,
            PlayerHeadStatus status,
            PlayerHeadMode mode,
            String label,
            int count
    ) {
        if (status == PlayerHeadStatus.SUCCESS) {
            String desc = mode == PlayerHeadMode.PLAYER_NAME
                    ? "player head (" + label + ")"
                    : "textured player head";
            source.sendSuccess(
                    () -> Component.literal("[PWT Printer] Gave " + count + "x " + desc + "."),
                    false
            );
            return count;
        }
        String reason = switch (status) {
            case PLAYER_INVALID -> "Player must be alive and not in spectator mode.";
            case RATE_LIMITED -> "Rate limited; please wait a moment.";
            case INVALID_VALUE -> "Invalid player head parameter.";
            case SUCCESS -> "";
        };
        source.sendFailure(Component.literal("[PWT Printer] Failed to give player head: " + reason));
        return 0;
    }
}
