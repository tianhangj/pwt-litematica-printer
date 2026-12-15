package pwt.litematica.printer.common.logic;

/**
 * Immutable inclusive integer bounding box used by cross-version scanning and region clamping.
 */
public record ScanBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    public ScanBox {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException(
                    "Invalid ScanBox bounds: (" + minX + "," + minY + "," + minZ + ") -> (" + maxX + "," + maxY + "," + maxZ + ")"
            );
        }
    }

    public static ScanBox fromCorners(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new ScanBox(
                Math.min(x1, x2),
                Math.min(y1, y2),
                Math.min(z1, z2),
                Math.max(x1, x2),
                Math.max(y1, y2),
                Math.max(z1, z2)
        );
    }

    public static ScanBox tryCreate(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            return null;
        }
        return new ScanBox(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public static ScanBox reachBox(
            double eyeX,
            double eyeY,
            double eyeZ,
            double reachDistance,
            int levelMinY,
            int levelMaxY
    ) {
        if (!Double.isFinite(eyeX)
                || !Double.isFinite(eyeY)
                || !Double.isFinite(eyeZ)
                || !Double.isFinite(reachDistance)
                || levelMinY > levelMaxY) {
            return null;
        }
        int r = (int) Math.ceil(Math.max(1.0, reachDistance));
        int minY = Math.max(levelMinY, (int) Math.floor(eyeY) - r);
        int maxY = Math.min(levelMaxY, (int) Math.ceil(eyeY) + r);
        return tryCreate(
                (int) Math.floor(eyeX) - r,
                minY,
                (int) Math.floor(eyeZ) - r,
                (int) Math.ceil(eyeX) + r,
                maxY,
                (int) Math.ceil(eyeZ) + r
        );
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }

    /**
     * Checks whether the unit block AABB {@code [blockX..blockX+1, blockY..blockY+1, blockZ..blockZ+1]}
     * is within spherical {@code reachDistance} of the player's eye position, matching vanilla
     * {@code Player#isWithinBlockInteractionRange} ({@code new AABB(pos).distanceToSqr(eye) < reach * reach}).
     */
    public static boolean isBlockWithinSphere(
            double eyeX,
            double eyeY,
            double eyeZ,
            int blockX,
            int blockY,
            int blockZ,
            double reachDistance
    ) {
        if (!Double.isFinite(eyeX)
                || !Double.isFinite(eyeY)
                || !Double.isFinite(eyeZ)
                || !Double.isFinite(reachDistance)
                || reachDistance <= 0.0) {
            return false;
        }
        double dx = Math.max(Math.max(blockX - eyeX, eyeX - (blockX + 1.0)), 0.0);
        double dy = Math.max(Math.max(blockY - eyeY, eyeY - (blockY + 1.0)), 0.0);
        double dz = Math.max(Math.max(blockZ - eyeZ, eyeZ - (blockZ + 1.0)), 0.0);
        return (dx * dx + dy * dy + dz * dz) < (reachDistance * reachDistance);
    }

    public ScanBox intersect(ScanBox other) {
        if (other == null) {
            return null;
        }
        int ix1 = Math.max(this.minX, other.minX);
        int iy1 = Math.max(this.minY, other.minY);
        int iz1 = Math.max(this.minZ, other.minZ);
        int ix2 = Math.min(this.maxX, other.maxX);
        int iy2 = Math.min(this.maxY, other.maxY);
        int iz2 = Math.min(this.maxZ, other.maxZ);
        if (ix1 > ix2 || iy1 > iy2 || iz1 > iz2) {
            return null;
        }
        return new ScanBox(ix1, iy1, iz1, ix2, iy2, iz2);
    }

    public ScanBox merge(ScanBox other) {
        if (other == null) {
            return this;
        }
        return new ScanBox(
                Math.min(this.minX, other.minX),
                Math.min(this.minY, other.minY),
                Math.min(this.minZ, other.minZ),
                Math.max(this.maxX, other.maxX),
                Math.max(this.maxY, other.maxY),
                Math.max(this.maxZ, other.maxZ)
        );
    }

    public long volume() {
        return (long) (maxX - minX + 1) * (long) (maxY - minY + 1) * (long) (maxZ - minZ + 1);
    }
}
