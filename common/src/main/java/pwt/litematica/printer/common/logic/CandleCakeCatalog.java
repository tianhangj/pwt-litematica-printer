package pwt.litematica.printer.common.logic;

import java.util.Map;
import java.util.Optional;

/**
 * Pure-Java vanilla 26.1.2 catalog mapping candle cake block IDs to their corresponding
 * candle item IDs for two-step cake placement + candle insertion.
 */
public final class CandleCakeCatalog {
    private static final String CANDLE_CAKE_SUFFIX = "_candle_cake";
    private static final String CANDLE_SUFFIX = "_candle";

    private static final Map<String, String> CANDLE_CAKE_TO_CANDLE_ITEM = Map.ofEntries(
            Map.entry("minecraft:candle_cake", "minecraft:candle"),
            Map.entry("minecraft:white_candle_cake", "minecraft:white_candle"),
            Map.entry("minecraft:orange_candle_cake", "minecraft:orange_candle"),
            Map.entry("minecraft:magenta_candle_cake", "minecraft:magenta_candle"),
            Map.entry("minecraft:light_blue_candle_cake", "minecraft:light_blue_candle"),
            Map.entry("minecraft:yellow_candle_cake", "minecraft:yellow_candle"),
            Map.entry("minecraft:lime_candle_cake", "minecraft:lime_candle"),
            Map.entry("minecraft:pink_candle_cake", "minecraft:pink_candle"),
            Map.entry("minecraft:gray_candle_cake", "minecraft:gray_candle"),
            Map.entry("minecraft:light_gray_candle_cake", "minecraft:light_gray_candle"),
            Map.entry("minecraft:cyan_candle_cake", "minecraft:cyan_candle"),
            Map.entry("minecraft:purple_candle_cake", "minecraft:purple_candle"),
            Map.entry("minecraft:blue_candle_cake", "minecraft:blue_candle"),
            Map.entry("minecraft:brown_candle_cake", "minecraft:brown_candle"),
            Map.entry("minecraft:green_candle_cake", "minecraft:green_candle"),
            Map.entry("minecraft:red_candle_cake", "minecraft:red_candle"),
            Map.entry("minecraft:black_candle_cake", "minecraft:black_candle")
    );

    private CandleCakeCatalog() {
    }

    public static Optional<String> getCandleItemId(String candleCakeBlockId) {
        if (candleCakeBlockId == null || candleCakeBlockId.isEmpty()) {
            return Optional.empty();
        }
        String known = CANDLE_CAKE_TO_CANDLE_ITEM.get(candleCakeBlockId);
        if (known != null) {
            return Optional.of(known);
        }
        int colon = candleCakeBlockId.indexOf(':');
        if (colon > 0 && colon + 1 < candleCakeBlockId.length()) {
            String ns = candleCakeBlockId.substring(0, colon);
            String path = candleCakeBlockId.substring(colon + 1);
            if ("candle_cake".equals(path)) {
                return Optional.of(ns + ":candle");
            }
            if (path.endsWith(CANDLE_CAKE_SUFFIX) && path.length() > CANDLE_CAKE_SUFFIX.length()) {
                String prefix = path.substring(0, path.length() - CANDLE_CAKE_SUFFIX.length());
                return Optional.of(ns + ":" + prefix + CANDLE_SUFFIX);
            }
        }
        return Optional.empty();
    }

    public static boolean isCandleCakeBlockId(String blockId) {
        return getCandleItemId(blockId).isPresent();
    }

    public static Map<String, String> allCandleCakes() {
        return CANDLE_CAKE_TO_CANDLE_ITEM;
    }
}
