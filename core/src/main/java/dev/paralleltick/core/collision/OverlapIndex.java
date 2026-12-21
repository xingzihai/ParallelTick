package dev.paralleltick.core.collision;

import dev.paralleltick.core.collision.OverlapBatch.Box;
import java.util.Arrays;

/**
 * One numeric frame. Only a successful take publishes it to the owner. No link
 * to older frames, tickets, world objects, or entity IDs. Until publication,
 * each lane owns a disjoint range of words. The ticket's completion counter
 * publishes the writes, including the grid prepared by the first lane.
 */
final class OverlapIndex {
    private final Box[] bodies, queries;
    private final long[][] rows;
    private final int[] reused;
    private Grid grid;

    OverlapIndex(Box[] bodies, Box[] queries, long[][] rows) {
        this.bodies = bodies;
        this.queries = queries;
        this.rows = rows;
        this.reused = new int[rows[0].length];
    }

    int reusedBodies() {
        int sum = 0;
        for (int count : reused) sum += count;
        return sum;
    }

    // Project 64 consecutive old positions onto the new word. Positions
    // outside the old array contribute zero, even for negative displacements.
    private static long window(long[] row, int start) {
        int w = start >> 6, shift = start & 63;
        long lo = w >= 0 && w < row.length ? row[w] : 0;
        if (shift == 0) return lo;
        long hi = w + 1 >= 0 && w + 1 < row.length ? row[w + 1] : 0;
        return (lo >>> shift) | (hi << (64 - shift));
    }

    /** False asks this lane to overwrite all its words with the full scan. */
    boolean patch(OverlapIndex old, int first, int end) {
        if (old == null || !Arrays.equals(queries, old.queries)) {
            if (first == 0) grid = new Grid(queries);
            return false;
        }
        Grid lookup = old.grid;
        if (first == 0) grid = lookup;
        int limit = Math.min(end << 6, bodies.length);
        int count = limit - (first << 6), changed = 0;
        int delta = old.bodies.length - bodies.length;
        // After a full scan, avoid another long comparison pass if this
        // large range still churns. Sampling can only select a full scan.
        if (delta == 0 && count >= 256 && old.reused[first] == 0) {
            int step = (count + 31) / 32, different = 0;
            for (int i = first << 6; i < limit; i += step) {
                if (!bodies[i].equals(old.bodies[i]) && ++different >= 6) return false;
            }
        }
        long[] same = new long[end - first];
        long[] shifted = delta == 0 ? null : new long[end - first];
        // Try both the original position and a suffix shifted by insertions
        // or removals. Equal geometry suffices for a pure intersection test.
        // Never use an old identity to reconstruct a row.
        for (int i = first << 6; i < limit; i++) {
            int w = (i >>> 6) - first;
            if (i < old.bodies.length && bodies[i].equals(old.bodies[i])) {
                same[w] |= 1L << (i & 63);
            } else if (delta != 0 && i + delta >= 0 && bodies[i].equals(old.bodies[i + delta])) {
                shifted[w] |= 1L << (i & 63);
            } else if (++changed > count / 8) {
                return false;
            }
        }
        if (changed == 0 && delta == 0) {
            for (int q = 0; q < rows.length; q++) {
                System.arraycopy(old.rows[q], first, rows[q], first, end - first);
            }
            reused[first] = count;
            return true;
        }

        // Bound the exact comparisons for dense or oversized dirty boxes.
        // If the budget runs out, scan overwrites even already patched words.
        int budget = (end - first) * queries.length * 3;
        for (int w = first; w < end; w++) {
            int start = w << 6;
            long keep = same[w - first], move = delta == 0 ? 0 : shifted[w - first];
            long valid = -1L >>> (64 - Math.min(64, limit - start));
            long dirty = valid & ~(keep | move), all = 0;
            // If the moved box crosses every query, set that bit in bulk.
            for (long bits = dirty; bits != 0; bits &= bits - 1) {
                if (lookup.hitsAll(bodies[start + Long.numberOfTrailingZeros(bits)])) all |= bits & -bits;
            }
            for (int q = 0; q < rows.length; q++) {
                long[] previous = old.rows[q];
                long bits = keep == 0 ? 0 : previous[w] & keep;
                if (move != 0) bits |= window(previous, start + delta) & move;
                rows[q][w] = bits | all;
            }
            dirty &= ~all;
            while (dirty != 0) {
                int bit = Long.numberOfTrailingZeros(dirty);
                budget = lookup.insert(bodies[start + bit], queries, rows, w, 1L << bit, budget);
                if (budget < 0) return false;
                dirty &= dirty - 1;
            }
        }
        reused[first] = count - changed;
        return true;
    }

    // A transposed X/Z grid over queries. For a moved body this avoids
    // retesting every query. Prefix and suffix bins are conservative; exact
    // strict intersection on all three axes decides every new bit.
    private static final class Grid {
        private static final int BINS = 16;
        private final int stride;
        private final long[] minX, maxX, minZ, maxZ;
        private final double x0, z0, dx, dz;
        private final double maxLeft, maxBottom, maxNear, minRight, minTop, minFar;

        private Grid(Box[] queries) {
            stride = (queries.length + 63) >>> 6;
            minX = new long[BINS * stride];
            maxX = new long[BINS * stride];
            minZ = new long[BINS * stride];
            maxZ = new long[BINS * stride];
            double left = Double.POSITIVE_INFINITY, near = left, right = -left, far = -left;
            double highX = -left, highY = -left, highZ = -left;
            double lowX = left, lowY = left, lowZ = left;
            for (Box q : queries) {
                highX = Math.max(highX, q.x0()); highY = Math.max(highY, q.y0()); highZ = Math.max(highZ, q.z0());
                lowX = Math.min(lowX, q.x1()); lowY = Math.min(lowY, q.y1()); lowZ = Math.min(lowZ, q.z1());
                left = Math.min(left, q.x0()); near = Math.min(near, q.z0());
                right = Math.max(right, q.x1()); far = Math.max(far, q.z1());
            }
            maxLeft = highX; maxBottom = highY; maxNear = highZ;
            minRight = lowX; minTop = lowY; minFar = lowZ;
            x0 = left; z0 = near;
            dx = BINS / (right - left); dz = BINS / (far - near);
            for (int i = 0; i < queries.length; i++) {
                int w = i >>> 6;
                long bit = 1L << (i & 63);
                Box q = queries[i];
                minX[offset(q.x0(), x0, dx) + w] |= bit;
                maxX[offset(q.x1(), x0, dx) + w] |= bit;
                minZ[offset(q.z0(), z0, dz) + w] |= bit;
                maxZ[offset(q.z1(), z0, dz) + w] |= bit;
            }
            for (int i = stride; i < minX.length; i++) {
                int j = minX.length - 1 - i;
                minX[i] |= minX[i - stride]; minZ[i] |= minZ[i - stride];
                maxX[j] |= maxX[j + stride]; maxZ[j] |= maxZ[j + stride];
            }
        }

        private boolean hitsAll(Box body) {
            return body.x1() > maxLeft && body.x0() < minRight && body.z1() > maxNear && body.z0() < minFar
                    && body.y1() > maxBottom && body.y0() < minTop;
        }

        private int offset(double value, double low, double scale) {
            if (!(scale > 0) || !Double.isFinite(scale)) return 0;
            return stride * Math.min(BINS - 1, Math.max(0, (int)((value - low) * scale)));
        }

        private int insert(Box body, Box[] queries, long[][] rows, int w, long bit, int budget) {
            int left = offset(body.x1(), x0, dx), right = offset(body.x0(), x0, dx);
            int near = offset(body.z1(), z0, dz), far = offset(body.z0(), z0, dz);
            for (int i = 0; i < stride; i++) {
                long candidates = minX[left + i] & maxX[right + i] & minZ[near + i] & maxZ[far + i];
                budget -= Long.bitCount(candidates);
                if (budget < 0) return budget;
                while (candidates != 0) {
                    int q = (i << 6) + Long.numberOfTrailingZeros(candidates);
                    if (queries[q].intersects(body)) rows[q][w] |= bit;
                    candidates &= candidates - 1;
                }
            }
            return budget;
        }
    }
}
