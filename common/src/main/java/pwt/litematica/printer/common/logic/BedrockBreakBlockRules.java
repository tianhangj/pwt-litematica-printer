package pwt.litematica.printer.common.logic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java normalization and exclusion rules for Bedrock mode's auxiliary support
 * block list and whitelisted block-breaking filter.
 */
public final class BedrockBreakBlockRules {
    public static final Set<String> FORBIDDEN_FIXED_BLOCKS = Set.of(
            "minecraft:piston",
            "minecraft:piston_head",
            "minecraft:moving_piston",
            "minecraft:redstone_torch",
            "minecraft:redstone_wall_torch"
    );

    private BedrockBreakBlockRules() {
    }

    public static String normalizeBlockId(String rawId) {
        if (rawId == null) {
            return null;
        }
        String trimmed = rawId.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.indexOf(':') >= 0 ? trimmed : ("minecraft:" + trimmed);
    }

    public static List<String> normalizeBlockIds(Collection<String> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String raw : rawIds) {
            String id = normalizeBlockId(raw);
            if (id != null) {
                normalized.add(id);
            }
        }
        return List.copyOf(normalized);
    }

    public static boolean isForbiddenBreakBlock(String rawBlockId, Collection<String> supportBlockIds) {
        String normalized = normalizeBlockId(rawBlockId);
        if (normalized == null) {
            return true;
        }
        if (FORBIDDEN_FIXED_BLOCKS.contains(normalized)) {
            return true;
        }
        if (supportBlockIds != null) {
            for (String supportRaw : supportBlockIds) {
                String supportNorm = normalizeBlockId(supportRaw);
                if (normalized.equals(supportNorm)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static List<String> sanitizeBreakBlockIds(
            Collection<String> rawBreakIds,
            Collection<String> supportBlockIds
    ) {
        if (rawBreakIds == null || rawBreakIds.isEmpty()) {
            return List.of();
        }
        Set<String> normalizedSupports = new LinkedHashSet<>();
        if (supportBlockIds != null) {
            for (String supportRaw : supportBlockIds) {
                String supportNorm = normalizeBlockId(supportRaw);
                if (supportNorm != null) {
                    normalizedSupports.add(supportNorm);
                }
            }
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : rawBreakIds) {
            String id = normalizeBlockId(raw);
            if (id != null && !FORBIDDEN_FIXED_BLOCKS.contains(id) && !normalizedSupports.contains(id)) {
                result.add(id);
            }
        }
        return new ArrayList<>(result);
    }

    public static boolean shouldBreakInBedrockMode(
            String rawBlockId,
            Set<String> whitelistIds,
            Collection<String> supportBlockIds
    ) {
        if (whitelistIds == null || whitelistIds.isEmpty()) {
            return false;
        }
        String normalized = normalizeBlockId(rawBlockId);
        if (normalized == null || isForbiddenBreakBlock(normalized, supportBlockIds)) {
            return false;
        }
        if (whitelistIds.contains(normalized)) {
            return true;
        }
        for (String entry : whitelistIds) {
            if (normalized.equals(normalizeBlockId(entry))) {
                return true;
            }
        }
        return false;
    }
}
