package pwt.litematica.printer.client.scan;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import pwt.litematica.printer.client.platform.ClientPlatformAdapter;
import pwt.litematica.printer.common.logic.ScanBox;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Time-budgeted incremental area scanner with dirty-coordinate priority and
 * persistent cursor resumption across ticks.
 */
public final class TimeBudgetedAreaScanner {
    public enum ScanOrder {
        BOTTOM_UP,
        TOP_DOWN
    }

    private int boxIndex;
    private int cursorX;
    private int cursorY;
    private int cursorZ;
    private boolean hasCursor;
    private ScanOrder lastOrder = ScanOrder.BOTTOM_UP;

    public void reset() {
        boxIndex = 0;
        hasCursor = false;
    }

    public static ScanBox buildReachBox(LocalPlayer player, double reachDistance) {
        Vec3 eye = player.getEyePosition();
        int r = (int) Math.ceil(Math.max(1.0, reachDistance));
        int minY = Math.max(player.level().getMinY(), (int) Math.floor(eye.y) - r);
        int maxY = Math.min(player.level().getMaxY(), (int) Math.ceil(eye.y) + r);
        return new ScanBox(
                (int) Math.floor(eye.x) - r,
                minY,
                (int) Math.floor(eye.z) - r,
                (int) Math.ceil(eye.x) + r,
                maxY,
                (int) Math.ceil(eye.z) + r
        );
    }

    public static List<ScanBox> intersectWithReachAndLayer(
            List<ScanBox> sourceBoxes,
            ScanBox reachBox,
            boolean clampRenderLayer,
            ClientPlatformAdapter platform
    ) {
        if (sourceBoxes.isEmpty() || reachBox == null) {
            return List.of();
        }
        List<ScanBox> result = new ArrayList<>(sourceBoxes.size());
        for (ScanBox source : sourceBoxes) {
            ScanBox clamped = clampRenderLayer ? platform.clampToRenderLayer(source) : source;
            if (clamped == null) {
                continue;
            }
            ScanBox intersected = clamped.intersect(reachBox);
            if (intersected != null) {
                result.add(intersected);
            }
        }
        return result;
    }

    /**
     * Visits dirty positions inside {@code activeBoxes} first, then resumes the sweep cursor
     * until {@code budgetMs} elapses or {@code visitor} returns {@code false}.
     */
    public void scan(
            List<ScanBox> activeBoxes,
            double budgetMs,
            ScanOrder order,
            Predicate<BlockPos> visitor
    ) {
        if (activeBoxes.isEmpty()) {
            reset();
            return;
        }
        if (order != lastOrder) {
            lastOrder = order;
            reset();
        }
        if (DirtyRegionTracker.get().consumeChunkRescanRequested()) {
            // Keep sweeping smoothly while prioritizing newly arrived dirty updates.
            boxIndex = 0;
            hasCursor = false;
        }

        long budgetNs = Math.max(200_000L, (long) (budgetMs * 1_000_000.0));
        long deadline = System.nanoTime() + budgetNs;

        final boolean[] keepGoing = {true};
        DirtyRegionTracker.get().drainDirtyWithin(activeBoxes, 256, pos -> {
            if (keepGoing[0] && !visitor.test(pos)) {
                keepGoing[0] = false;
            }
        });
        if (!keepGoing[0] || System.nanoTime() >= deadline) {
            return;
        }

        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        int visited = 0;
        int startBox = Math.min(boxIndex, activeBoxes.size() - 1);
        for (int b = startBox; b < activeBoxes.size(); b++) {
            ScanBox box = activeBoxes.get(b);
            int yStart = order == ScanOrder.BOTTOM_UP ? box.minY() : box.maxY();
            int yEnd = order == ScanOrder.BOTTOM_UP ? box.maxY() : box.minY();
            int yStep = order == ScanOrder.BOTTOM_UP ? 1 : -1;

            int y = (b == startBox && hasCursor) ? clamp(cursorY, box.minY(), box.maxY()) : yStart;
            int xStart = (b == startBox && hasCursor) ? clamp(cursorX, box.minX(), box.maxX()) : box.minX();
            int zStart = (b == startBox && hasCursor) ? clamp(cursorZ, box.minZ(), box.maxZ()) : box.minZ();
            hasCursor = false;

            while (order == ScanOrder.BOTTOM_UP ? (y <= yEnd) : (y >= yEnd)) {
                for (int x = xStart; x <= box.maxX(); x++) {
                    for (int z = zStart; z <= box.maxZ(); z++) {
                        mutable.set(x, y, z);
                        if (!visitor.test(mutable.immutable())) {
                            saveCursor(b, x, y, z);
                            return;
                        }
                        visited++;
                        if ((visited & 63) == 0 && System.nanoTime() >= deadline) {
                            saveCursor(b, x, y, z);
                            return;
                        }
                    }
                    zStart = box.minZ();
                }
                xStart = box.minX();
                y += yStep;
            }
        }
        reset();
    }

    private void saveCursor(int boxIdx, int x, int y, int z) {
        this.boxIndex = boxIdx;
        this.cursorX = x;
        this.cursorY = y;
        this.cursorZ = z;
        this.hasCursor = true;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
