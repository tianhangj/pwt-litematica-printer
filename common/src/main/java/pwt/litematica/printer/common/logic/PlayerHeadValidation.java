package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.protocol.PlayerHeadMode;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Pure-Java validation and command argument parsing helpers for player head requests.
 */
public final class PlayerHeadValidation {
    public record ParsedTextureCommand(String textureValue, int count) {
    }

    private PlayerHeadValidation() {
    }

    /**
     * Validates a Minecraft player name (non-empty, length {@code 1..16}, ASCII printable non-whitespace).
     */
    public static boolean isValidPlayerName(String name) {
        if (name == null || name.isEmpty() || name.length() > PrinterConstants.PLAYER_HEAD_MAX_NAME_LENGTH) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c <= 32 || c >= 127) {
                return false;
            }
        }
        return true;
    }

    /**
     * Validates a base64-encoded Minecraft skin texture payload representing a JSON object.
     */
    public static boolean isValidTextureValue(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > PrinterConstants.PLAYER_HEAD_MAX_TEXTURE_LENGTH) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            if (!isBase64Char(trimmed.charAt(i))) {
                return false;
            }
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(trimmed);
            String json = new String(decoded, StandardCharsets.UTF_8).trim();
            return json.startsWith("{") && json.endsWith("}");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static boolean isValid(PlayerHeadMode mode, String value) {
        if (mode == null) {
            return false;
        }
        return switch (mode) {
            case PLAYER_NAME -> isValidPlayerName(value);
            case TEXTURE -> isValidTextureValue(value);
        };
    }

    /**
     * Parses {@code /pwthead texture <raw>} accepting {@code <base64>}, {@code "<base64>"},
     * or {@code <base64> <count>} (with optional surrounding quotes on the base64 token).
     * Returns {@code null} when syntax, count bounds, or texture validation fails.
     */
    public static ParsedTextureCommand parseTextureCommandArg(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length > 2) {
            return null;
        }
        String texture = stripMatchingQuotes(tokens[0]);
        if (!isValidTextureValue(texture)) {
            return null;
        }
        int count = 1;
        if (tokens.length == 2) {
            try {
                count = Integer.parseInt(tokens[1]);
            } catch (NumberFormatException e) {
                return null;
            }
            if (count < 1 || count > PrinterConstants.PLAYER_HEAD_MAX_COMMAND_COUNT) {
                return null;
            }
        }
        return new ParsedTextureCommand(texture, count);
    }

    private static String stripMatchingQuotes(String token) {
        if (token.length() >= 2 && token.startsWith("\"") && token.endsWith("\"")) {
            return token.substring(1, token.length() - 1);
        }
        return token;
    }

    private static boolean isBase64Char(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '+'
                || c == '/'
                || c == '=';
    }
}
