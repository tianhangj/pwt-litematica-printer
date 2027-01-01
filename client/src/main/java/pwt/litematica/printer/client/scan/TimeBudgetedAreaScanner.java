package pwt.litematica.printer.client.scan;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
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

    public static @Nullable ScanBox buildReachBox(LocalPlayer player, double reachDistance) {
        Vec3 eye = player.getEyePosition();
        return ScanBox.reachBox(
                eye.x,
                eye.y,
                eye.z,
                reachDistance,
                player.level().getMinY(),
                player.level().getMaxY()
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

    public static double computeEffectiveReach(LocalPlayer player, double reachDistance) {
        if (player == null || !Double.isFinite(reachDistance) || reachDistance <= 0.0) {
            return 0.0;
        }
        double serverRange = player.blockInteractionRange() + 1.0;
        if (!Double.isFinite(serverRange) || serverRange <= 0.0) {
            return 0.0;
        }
        return Math.min(reachDistance, serverRange);
    }

    public static boolean isWithinReach(LocalPlayer player, BlockPos pos, double reachDistance) {
        if (player == null || pos == null) {
            return false;
        }
        double effectiveReach = computeEffectiveReach(player, reachDistance);
        if (effectiveReach <= 0.0) {
            return false;
        }
        Vec3 eye = player.getEyePosition();
        return ScanBox.isBlockWithinSphere(
                eye.x, eye.y, eye.z,
                pos.getX(), pos.getY(), pos.getZ(),
                effectiveReach
        );
    }

    public static long computeDeadlineNanos(double budgetMs) {
        long budgetNs = Math.max(200_000L, (long) (budgetMs * 1_000_000.0));
        return System.nanoTime() + budgetNs;
    }

    /**
     * Visits dirty positions inside {@code activeBoxes} and within spherical {@code reachDistance}
     * of {@code player}'s eye position first, then resumes the sweep cursor until {@code budgetMs}
     * elapses or {@code visitor} returns {@code false}.
     * Note: the {@link BlockPos} passed to {@code visitor} during the cursor sweep may be mutable;
     * callers that retain coordinates must call {@link BlockPos#immutable()}.
     */
    public void scan(
            LocalPlayer player,
            double reachDistance,
            List<ScanBox> activeBoxes,
            double budgetMs,
            ScanOrder order,
            Predicate<BlockPos> visitor
    ) {
        scanWithDeadline(player, reachDistance, activeBoxes, computeDeadlineNanos(budgetMs), order, visitor);
    }

    public void scanWithDeadline(
            LocalPlayer player,
            double reachDistance,
            List<ScanBox> activeBoxes,
            long deadline,
            ScanOrder order,
            Predicate<BlockPos> visitor
    ) {
        if (player == null || activeBoxes.isEmpty() || !Double.isFinite(reachDistance) || reachDistance <= 0.0) {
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

        double effectiveReach = computeEffectiveReach(player, reachDistance);
        if (effectiveReach <= 0.0) {
            reset();
            return;
        }
        Vec3 eye = player.getEyePosition();
        double eyeX = eye.x;
        double eyeY = eye.y;
        double eyeZ = eye.z;
        double effectiveReachSq = effectiveReach * effectiveReach;

        if (System.nanoTime() >= deadline) {
            return;
        }

        final boolean[] keepGoing = {true};
        final int[] dirtyVisited = {0};
        DirtyRegionTracker.get().drainDirtyWithin(
                activeBoxes,
                256,
                eyeX,
                eyeY,
                eyeZ,
                effectiveReachSq,
                pos -> {
                    if (!visitor.test(pos)) {
                        keepGoing[0] = false;
                        return false;
                    }
                    dirtyVisited[0]++;
                    if ((dirtyVisited[0] & 15) == 0 && System.nanoTime() >= deadline) {
                        keepGoing[0] = false;
                        return false;
                    }
                    return true;
                }
        );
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
                double dy = Math.max(Math.max(y - eyeY, eyeY - (y + 1.0)), 0.0);
                double dySq = dy * dy;
                if (dySq < effectiveReachSq) {
                    for (int x = xStart; x <= box.maxX(); x++) {
                        double dx = Math.max(Math.max(x - eyeX, eyeX - (x + 1.0)), 0.0);
                        double dxDySq = dx * dx + dySq;
                        if (dxDySq < effectiveReachSq) {
                            for (int z = zStart; z <= box.maxZ(); z++) {
                                double dz = Math.max(Math.max(z - eyeZ, eyeZ - (z + 1.0)), 0.0);
                                if (dxDySq + dz * dz >= effectiveReachSq) {
                                    continue;
                                }
                                mutable.set(x, y, z);
                                if (!visitor.test(mutable)) {
                                    saveCursor(b, x, y, z);
                                    return;
                                }
                                visited++;
                                if ((visited & 63) == 0 && System.nanoTime() >= deadline) {
                                    saveCursor(b, x, y, z);
                                    return;
                                }
                            }
                        }
                        zStart = box.minZ();
                    }
                }
                xStart = box.minX();
                zStart = box.minZ();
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
