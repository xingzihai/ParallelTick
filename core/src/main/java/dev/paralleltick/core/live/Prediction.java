package dev.paralleltick.core.live;

import java.util.Arrays;

/** Immutable permutation. A hint never saves world state, coordinates or a distance. */
public final class Prediction {
    public static final int LIMIT = 512;
    private final short[] slots;

    private Prediction(short[] order, boolean[] seen) {
        Arrays.fill(seen, 0, order.length, false);
        for (int i : order) {
            if (i < 0 || i >= order.length || seen[i]) throw new IllegalArgumentException("Not a permutation");
            seen[i] = true;
        }
        slots = order;
    }

    public static Prediction rank(double[] keys) {
        return new Workspace().rank(keys, keys.length);
    }

    private static boolean after(double[] keys, int a, int b) {
        int cmp = Double.compare(keys[a], keys[b]);
        return cmp > 0 || (cmp == 0 && a > b);
    }

    /** Owned by one thread. Fresh results never alias scratch or a previous publication. */
    public static final class Workspace {
        private final short[] buffer = new short[LIMIT];
        private final boolean[] seen = new boolean[LIMIT];
        private final int[] offsets = new int[LIMIT + 1];
        private long partitions, repairs;
        public long partitions() { return partitions; }
        public long repairs() { return repairs; }

        public Prediction rank(double[] keys, int n) { return rank(keys, n, null); }

        /**
         * For a prior that required full ranking, first try to prove the insertion
         * budget will fail. The normal path remains authoritative when inconclusive.
         */
        public Prediction rankAfterFull(double[] keys, int n, Prediction previous) {
            if (n >= 128 && n <= keys.length && previous != null && previous.size() == n
                    && exceedsBudget(keys, previous.slots)) {
                return rank(keys, n, null);
            }
            return rank(keys, n, previous);
        }

        static boolean exceedsBudget(double[] keys, short[] prior) {
            // Each inverted pair (i,j) witnesses at least j-i inversions: each
            // interior element is inverted with one or both endpoints. Pairs
            // have disjoint endpoints, so any inversion is counted at most twice.
            int gap = prior.length >>> 1;
            if (gap < 32) return false;
            int bound = 0;
            for (int k = 0; k < 32; k++) {
                int i = k * gap >>> 5;
                if (after(keys, prior[i], prior[i+gap])) {
                    bound += gap;
                    if (bound > 4 * prior.length) return true;
                }
            }
            return false;
        }

        public Prediction rank(double[] keys, int n, Prediction previous) {
            if (n < 2 || n > LIMIT || n > keys.length) throw new IllegalArgumentException("Candidate count");
            short[] result = new short[n];
            if (previous != null && previous.slots.length == n && repair(keys, previous.slots, result)) {
                repairs++;
                return new Prediction(result, seen);
            }
            return full(keys, n, result);
        }

        // Keep the common incremental path independent of full-sort compilation and profiling.
        private Prediction full(double[] keys, int n, short[] result) {
            if (n >= 128 && distribute(keys, n, result)) {
                partitions++;
                return new Prediction(result, seen);
            }
            // Always restart failed repairs from raw indices. Sort small runs
            // by insertion before merging, avoiding three full passes over singleton runs.
            final int run = 8;
            int passes = Math.max(0, 32 - Integer.numberOfLeadingZeros(n - 1) - 3);
            short[] src = (passes & 1) == 0 ? result : buffer;
            short[] dest = src == result ? buffer : result;
            for (int start = 0; start < n; start += run) {
                int end = Math.min(n, start + run);
                for (int i = start; i < end; i++) {
                    int j = i;
                    // Original indices are inserted in increasing order, so ties stay stable.
                    while (j > start && Double.compare(keys[src[j - 1]], keys[i]) > 0) {
                        src[j] = src[j - 1];
                        j--;
                    }
                    src[j] = (short) i;
                }
            }
            for (int width = run; width < n; width <<= 1) {
                for (int start = 0; start < n; start += width * 2) {
                    int a = start, mid = Math.min(n, start + width), b = mid, end = Math.min(n, mid + width);
                    if (mid == end || Double.compare(keys[src[mid - 1]], keys[src[mid]]) <= 0) {
                        System.arraycopy(src, start, dest, start, end - start);
                        continue;
                    }
                    int k = start;
                    while (a < mid && b < end) {
                        dest[k++] = Double.compare(keys[src[a]], keys[src[b]]) <= 0 ? src[a++] : src[b++];
                    }
                    if (a < mid) System.arraycopy(src, a, dest, k, mid - a);
                    else if (b < end) System.arraycopy(src, b, dest, k, end - b);
                }
                short[] swap = src;
                src = dest;
                dest = swap;
            }
            return new Prediction(result, seen);
        }

        /**
         * Stable monotone partition for squared distances. Rounding may put distinct
         * distances in one bin but can never reverse the order of two bins. Resolve
         * every bin using full Double.compare, including signed zero. The source
         * index is the implicit tie breaker because we scatter in input order.
         * Scratch stays with this workspace. Skewed bins have a global move cap.
         */
        private boolean distribute(double[] keys, int n, short[] result) {
            double max = 0.0;
            for (int i = 0; i < n; i++) {
                double d = keys[i];
                if (!(d >= 0.0)) return false; // negative keys and NaNs
                if (d > max) max = d;
            }
            double scale = (n - 1) / max;
            if (!(scale > 0.0) || !Double.isFinite(scale)) return false;
            Arrays.fill(offsets, 0, n + 1, 0);
            for (int i = 0; i < n; i++) {
                int bin = Math.min(n - 1, (int) (keys[i] * scale));
                buffer[i] = (short) bin;
                offsets[bin + 1]++;
            }
            for (int i = 1; i < n; i++) offsets[i] += offsets[i - 1];
            for (int i = 0; i < n; i++) result[offsets[buffer[i]]++] = (short) i;
            int budget = n * 2;
            int start = 0;
            for (int bin = 0; bin < n; bin++) {
                int end = offsets[bin];
                for (int i = start + 1; i < end; i++) {
                    int j = i;
                    short next = result[i];
                    while (j > start && Double.compare(keys[result[j - 1]], keys[next]) > 0) {
                        if (--budget < 0) return false;
                        result[j] = result[j - 1];
                        j--;
                    }
                    result[j] = next;
                }
                start = end;
            }
            return true;
        }

        // Bounded insertion from a previous order, with the CURRENT raw index as tie-breaker.
        // Budget counts displaced indices, including a whole arraycopy. Switch to
        // binary search only on long shifts, without changing the 2n cutoff.
        private static boolean repair(double[] keys, short[] prior, short[] out) {
            int budget = 2 * out.length;
            short highest = prior[0];
            double highKey = keys[highest];
            out[0] = highest;
            for (int i = 1; i < out.length; i++) {
                short next = prior[i];
                double nextKey = keys[next];
                int compare = Double.compare(highKey, nextKey);
                if (compare < 0 || (compare == 0 && highest < next)) {
                    out[i] = highest = next;
                    highKey = nextKey;
                    continue;
                }
                // This element belongs before the end. The old maximum remains
                // the end of the sorted prefix, even after a long arraycopy.
                int j = i;
                do {
                    if (budget-- == 0) return false;
                    out[j] = out[j - 1];
                    j--;
                    if (i - j == 8 && j > 0 && after(keys, out[j - 1], next)) {
                        int lo = 0, hi = j - 1;
                        while (lo < hi) {
                            int mid = (lo + hi) >>> 1;
                            if (after(keys, out[mid], next)) hi = mid;
                            else lo = mid + 1;
                        }
                        int shift = j - lo;
                        if (shift > budget) return false;
                        budget -= shift;
                        System.arraycopy(out, lo, out, lo + 1, shift);
                        j = lo;
                        break;
                    }
                } while (j > 0 && after(keys, out[j - 1], next));
                out[j] = next;
            }
            return true;
        }
    }

    /** Bijection + increasing (current key, current input index) proves stable order. */
    public boolean validFor(double[] current, int size) {
        if (size != slots.length || size > current.length) return false;
        for (int k = 1; k < size; ++k)
            if (after(current, slots[k - 1], slots[k])) return false;
        return true;
    }

    public int size() { return slots.length; }
    public int index(int rank) { return slots[rank]; }
}
