package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.PrinterConstants;
import pwt.litematica.printer.common.wire.SlotRef;

/**
 * Defines item extraction priority:
 * <ol>
 *   <li>Player inventory slots before shulker inner slots.</li>
 *   <li>Within player inventory: main inventory back-to-front (35..9), then hotbar back-to-front (8..0), then offhand (40).</li>
 *   <li>Within shulker boxes: outer slot back-to-front, then inner slot back-to-front (26..0).</li>
 * </ol>
 */
public final class SlotExtractionOrder {
    private SlotExtractionOrder() {
    }

    public static int outerSlotRank(int outerSlot) {
        if (outerSlot >= 0 && outerSlot < PrinterConstants.PLAYER_MAIN_INV_SIZE) {
            return outerSlot + 1;
        }
        if (outerSlot == PrinterConstants.OFFHAND_SLOT) {
            return 0;
        }
        return -1;
    }

    public static int compare(SlotRef a, SlotRef b) {
        if (a.kind() != b.kind()) {
            return a.kind() == SlotRef.Kind.PLAYER_INV ? -1 : 1;
        }
        int rankA = outerSlotRank(a.outerSlot());
        int rankB = outerSlotRank(b.outerSlot());
        if (rankA != rankB) {
            return Integer.compare(rankB, rankA);
        }
        if (a.kind() == SlotRef.Kind.SHULKER_IN_PLAYER) {
            return Integer.compare(b.innerSlot(), a.innerSlot());
        }
        return 0;
    }

    public static boolean isHigherPriority(SlotRef candidate, SlotRef currentBest) {
        return currentBest == null || compare(candidate, currentBest) < 0;
    }
}
