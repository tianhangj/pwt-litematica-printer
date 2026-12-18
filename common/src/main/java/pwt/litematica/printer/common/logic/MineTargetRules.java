package pwt.litematica.printer.common.logic;

/**
 * Pure Java target-filtering helpers for Mine mode, including the Clear Kelp sub-mode.
 */
public final class MineTargetRules {
    public static final String KELP_BLOCK_ID = "minecraft:kelp";
    public static final String KELP_PLANT_BLOCK_ID = "minecraft:kelp_plant";

    private MineTargetRules() {
    }

    /**
     * Returns {@code true} if the block ID represents either the kelp tip ({@code minecraft:kelp})
     * or kelp stem ({@code minecraft:kelp_plant}).
     */
    public static boolean isKelpBlockId(String blockId) {
        return KELP_BLOCK_ID.equals(blockId) || KELP_PLANT_BLOCK_ID.equals(blockId);
    }

    /**
     * Returns {@code true} when the target block is a kelp root:
     * the block itself is kelp and the block directly below it is not kelp.
     */
    public static boolean isKelpRoot(String blockId, String belowBlockId) {
        return isKelpBlockId(blockId) && !isKelpBlockId(belowBlockId);
    }
}
