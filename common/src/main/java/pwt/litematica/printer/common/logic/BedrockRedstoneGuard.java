package pwt.litematica.printer.common.logic;

import pwt.litematica.printer.common.wire.WireBlockPos;

import java.util.HashSet;
import java.util.Set;

/**
 * Pure-Java redstone &amp; quasi-connectivity (QC) interference zone calculations for
 * concurrent headless-piston Bedrock-breaking tasks.
 */
public final class BedrockRedstoneGuard {
    private static final int[][] CARDINAL_OFFSETS = {
            {0, -1, 0},
            {0, 1, 0},
            {0, 0, -1},
            {0, 0, 1},
            {-1, 0, 0},
            {1, 0, 0}
    };

    private BedrockRedstoneGuard() {
    }

    /**
     * All coordinates from which a redstone source could power {@code pistonPos},
     * including direct 6-neighbors and QC neighbors around {@code pistonPos.above()}.
     */
    public static Set<WireBlockPos> computePistonSensitiveZone(WireBlockPos pistonPos) {
        Set<WireBlockPos> zone = new HashSet<>(16);
        int x = pistonPos.x();
        int y = pistonPos.y();
        int z = pistonPos.z();
        WireBlockPos above = new WireBlockPos(x, y + 1, z);
        zone.add(above);
        for (int[] off : CARDINAL_OFFSETS) {
            zone.add(new WireBlockPos(x + off[0], y + off[1], z + off[2]));
            zone.add(new WireBlockPos(x + off[0], y + 1 + off[1], z + off[2]));
        }
        zone.remove(pistonPos);
        return zone;
    }

    /**
     * All coordinates that a redstone torch at {@code torchPos} can directly power
     * or strongly power via the block immediately above it.
     */
    public static Set<WireBlockPos> computeTorchPowerZone(WireBlockPos torchPos) {
        Set<WireBlockPos> zone = new HashSet<>(16);
        int x = torchPos.x();
        int y = torchPos.y();
        int z = torchPos.z();
        zone.add(torchPos);
        for (int[] off : CARDINAL_OFFSETS) {
            zone.add(new WireBlockPos(x + off[0], y + off[1], z + off[2]));
            zone.add(new WireBlockPos(x + off[0], y + 1 + off[1], z + off[2]));
        }
        return zone;
    }

    /**
     * Returns {@code true} if the candidate layout overlaps any active task's physical footprint
     * or causes redstone/QC cross-talk in either direction.
     */
    public static boolean conflictsWithActive(
            Set<WireBlockPos> candidateFootprint,
            Set<WireBlockPos> candidatePowerZone,
            Set<WireBlockPos> candidateSensitiveZone,
            Set<WireBlockPos> activeFootprints,
            Set<WireBlockPos> activePowerZones,
            Set<WireBlockPos> activeSensitiveZones
    ) {
        if (intersects(candidateFootprint, activeFootprints)) {
            return true;
        }
        if (intersects(candidateSensitiveZone, activePowerZones)) {
            return true;
        }
        return intersects(candidatePowerZone, activeSensitiveZones);
    }

    private static boolean intersects(Set<WireBlockPos> a, Set<WireBlockPos> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        Set<WireBlockPos> smaller = a.size() <= b.size() ? a : b;
        Set<WireBlockPos> larger = smaller == a ? b : a;
        for (WireBlockPos pos : smaller) {
            if (larger.contains(pos)) {
                return true;
            }
        }
        return false;
    }
}
