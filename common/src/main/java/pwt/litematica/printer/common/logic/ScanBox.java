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

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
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
