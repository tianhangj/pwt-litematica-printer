package pwt.litematica.printer.common.search;

import me.towdium.pinin.PinIn;

import java.util.Locale;

/**
 * Mandarin pinyin and fuzzy subsequence matcher for Minecraft registry IDs
 * and localized block/item names, backed by {@code Towdium/PinIn} (MIT License).
 *
 * <p>Supports:
 * <ul>
 *     <li>Exact/substring match on registry ID (e.g. {@code minecraft:slime_block}, {@code slime})</li>
 *     <li>Exact/substring match on localized name (e.g. {@code 潜影盒}, {@code slime})</li>
 *     <li>Full pinyin, initial-letter shorthand, and mixed Chinese/pinyin match via {@link PinIn}</li>
 *     <li>Multi-token AND search separated by whitespace (e.g. {@code oak plank}, {@code 红石 灯})</li>
 *     <li>Ordered subsequence fuzzy matching on registry path (e.g. {@code slmblk})</li>
 * </ul>
 */
public final class PinyinSearchMatcher {
    private static final class PinInHolder {
        private static final PinIn INSTANCE = new PinIn();

        static {
            INSTANCE.config().accelerate(true).commit();
        }
    }

    private PinyinSearchMatcher() {
    }

    /**
     * Checks whether {@code query} matches the given registry ID and localized display name.
     * Whitespace splits {@code query} into AND-combined search tokens.
     */
    public static boolean matches(String query, String registryId, String localizedName) {
        if (query == null || query.isBlank()) {
            return true;
        }
        String[] tokens = query.trim().toLowerCase(Locale.ROOT).split("\\s+");
        String idLower = registryId == null ? "" : registryId.toLowerCase(Locale.ROOT);
        int colonIdx = idLower.indexOf(':');
        String idPath = colonIdx >= 0 ? idLower.substring(colonIdx + 1) : idLower;
        String idCompact = idPath.replace("_", "");
        String nameLower = localizedName == null ? "" : localizedName.toLowerCase(Locale.ROOT);

        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            if (idLower.contains(token) || idCompact.contains(token) || nameLower.contains(token)) {
                continue;
            }
            if (!nameLower.isEmpty() && matchesPinyin(nameLower, token)) {
                continue;
            }
            if (token.length() >= 2 && isAsciiAlphaNumeric(token) && isOrderedSubsequence(token, idCompact)) {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean matchesPinyin(String text, String pattern) {
        // PinIn.getChar(char) reuses an internal mutable Char.Dummy instance, so serialize access.
        synchronized (PinInHolder.INSTANCE) {
            return PinInHolder.INSTANCE.contains(text, pattern);
        }
    }

    private static boolean isAsciiAlphaNumeric(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean isOrderedSubsequence(String needle, String haystack) {
        if (needle.isEmpty() || haystack.length() < needle.length()) {
            return false;
        }
        int ni = 0;
        for (int hi = 0; hi < haystack.length() && ni < needle.length(); hi++) {
            if (haystack.charAt(hi) == needle.charAt(ni)) {
                ni++;
            }
        }
        return ni == needle.length();
    }
}
