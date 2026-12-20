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
        private long repairs;
        public long repairs() { return repairs; }

        public Prediction rank(double[] keys, int n) { return rank(keys, n, null); }

        public Prediction rank(double[] keys, int n, Prediction previous) {
            if (n < 2 || n > LIMIT || n > keys.length) throw new IllegalArgumentException("Candidate count");
            short[] result = new short[n];
            if (previous != null && previous.slots.length == n && repair(keys, previous.slots, result)) {
                repairs++;
                return new Prediction(result, seen);
            }
            // Always restart a failed repair in raw input order. Stable merges preserve ties.
            int passes = 32 - Integer.numberOfLeadingZeros(n - 1);
            short[] src = (passes & 1) == 0 ? result : buffer;
            short[] dest = src == result ? buffer : result;
            for (short i = 0; i < n; i++) src[i] = i;
            for (int width = 1; width < n; width <<= 1) {
                for (int start = 0; start < n; start += width * 2) {
                    int a = start, mid = Math.min(n, start + width), b = mid, end = Math.min(n, mid + width);
                    int k = start;
                    while (a < mid && b < end) {
                        dest[k++] = Double.compare(keys[src[a]], keys[src[b]]) <= 0 ? src[a++] : src[b++];
                    }
                    while (a < mid) dest[k++] = src[a++];
                    while (b < end) dest[k++] = src[b++];
                }
                short[] swap = src;
                src = dest;
                dest = swap;
            }
            return new Prediction(result, seen);
        }

        // Bounded insertion from a previous order, with the CURRENT raw index as tie-breaker.
        // At most n comparisons ending a run and 2n moves even for reversed inputs.
        private static boolean repair(double[] keys, short[] prior, short[] out) {
            int budget = 2 * out.length;
            out[0] = prior[0];
            for (int i = 1; i < out.length; i++) {
                short next = prior[i];
                int j = i;
                while (j > 0 && after(keys, out[j - 1], next)) {
                    if (budget-- == 0) return false;
                    out[j] = out[j - 1];
                    j--;
                }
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

    public int index(int rank) { return slots[rank]; }
}
