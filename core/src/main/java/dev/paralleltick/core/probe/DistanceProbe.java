package dev.paralleltick.core.probe;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import dev.paralleltick.core.live.SharedWorkers;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/**
 * One session, one bounded sample at a time. No result is ever applied to gameplay.
 * Both algorithms use the captured input order, not entity IDs, to break ties.
 */
public final class DistanceProbe implements AutoCloseable {
    public static final int MAX_POINTS = 128;

    @FunctionalInterface
    interface Ranker {
        int[] rank(List<Point> points, int observer);
    }

    private final SharedWorkers pool;
    private final boolean ownsWorkers;
    private volatile boolean closed;
    private final Ranker candidate;
    private boolean busy;
    private String state = "idle";

    public DistanceProbe(int workers) {
        this(workers, DistanceProbe::rank);
    }

    public DistanceProbe(SharedWorkers workers) {
        pool = Objects.requireNonNull(workers);
        candidate = DistanceProbe::rank;
        ownsWorkers = false;
    }

    // Package-private so tests can inject delayed, failing, and incorrect rankers.
    DistanceProbe(int workers, Ranker candidate) {
        if (workers < 1 || workers > MAX_POINTS) throw new IllegalArgumentException("Worker count");
        this.candidate = Objects.requireNonNull(candidate);
        pool = SharedWorkers.standalone(workers);
        ownsWorkers = true;
    }

    /** Caller owns the list during this call. A rejected request leaves the previous status intact. */
    public synchronized boolean submit(List<Point> snapshot) {
        if (busy || closed || snapshot == null
                || snapshot.size() < 2 || snapshot.size() > MAX_POINTS) return false;
        for (Point point : snapshot) {
            if (point == null || !point.finite()) return false;
        }
        List<Point> points = List.copyOf(snapshot);
        int n = points.size();
        int partitions = Math.min(n, pool.availableBackground());
        if (partitions == 0) return false;
        boolean[] differences = new boolean[n];
        AtomicInteger remaining = new AtomicInteger(partitions);
        AtomicBoolean failed = new AtomicBoolean();
        if (!pool.submitBackground(partitions, part -> {
            int start = part * n / partitions;
            int end = (part + 1) * n / partitions;
            boolean complete = false;
            try {
                Integer[] reference = new Integer[n - 1];
                for (int i = start; i < end; i++) {
                    if (closed || Thread.currentThread().isInterrupted()) return;
                    int[] order = candidate.rank(points, i);
                    differences[i] = differs(points, i, order, reference);
                }
                complete = true;
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                // Diagnostics fail closed. Keep the shared lane usable for later work.
            } finally {
                if (!complete) failed.set(true);
                // The last lane observes all preceding writes before ordered reduction.
                if (remaining.decrementAndGet() == 0 && !closed)
                    finish(failed.get() ? "error n=" + n : report(differences));
            }
        })) return false;
        busy = true;
        state = "running n=" + n;
        return true;
    }

    private synchronized void finish(String report) {
        if (closed) return;
        state = report;
        busy = false;
    }

    public synchronized boolean isBusy() {
        return busy && !closed;
    }

    public synchronized String status() {
        return state + " workers=" + pool.size();
    }

    @Override
    public synchronized void close() {
        state = "closed";
        closed = true;
        if (ownsWorkers) pool.close();
    }

    static int[] rank(List<Point> points, int observer) {
        return rank(points.get(observer), points, observer);
    }

    /**
     * Returns indices into the complete candidate list in stable distance order.
     * The observer is separate. A candidate at the observer's position is retained.
     */
    public static int[] rankCandidates(Point observer, List<Point> candidates) {
        return rank(Objects.requireNonNull(observer), candidates, -1);
    }

    private static int[] rank(Point origin, List<Point> points, int skip) {
        int size = points.size();
        int[] order = new int[skip < 0 ? size : size - 1];
        int count = 0;

        // Crowded or already ordered samples often need no extra allocation.
        if (size >= 16) {
            double previous = 0;
            for (int i = 0; i < size; i++) {
                if (i == skip) continue;
                double key = origin.squaredDistance(points.get(i));
                if (!(key >= previous)) break;  // Includes NaN.
                previous = key;
                order[count++] = i;
            }
            if (count == order.length) return order;
            count = 0;
        }

        // Squared distances are nonnegative (including +0 and overflow to +infinity).
        // Use a strict comparison so equal keys are never moved before earlier entries.
        if (size <= MAX_POINTS) {
            double[] keys = new double[size];
            for (int i = 0; i < size; i++) {
                if (i == skip) continue;
                double key = keys[i] = origin.squaredDistance(points.get(i));
                if (Double.isNaN(key)) break;
                int slot = count++;
                while (slot > 0 && keys[order[slot - 1]] > key) {
                    order[slot] = order[slot - 1];
                    slot--;
                }
                order[slot] = i;
            }
            if (count == order.length) return order;
        }

        // Bound quadratic work and preserve Double.compare semantics on unusual input.
        return IntStream.range(0, size).filter(i -> i != skip).boxed()
                .sorted(Comparator.comparingDouble(i -> origin.squaredDistance(points.get(i))))
                .mapToInt(Integer::intValue).toArray();
    }

    // Independent, sequential reference. Compare the full permutation, including equal distances.
    private static boolean differs(List<Point> points, int observer, int[] order, Integer[] reference) {
        if (!StableOrder.valid(points, observer, order)) return true;
        Point origin = points.get(observer);
        for (int slot = 0; slot < reference.length; slot++) {
            reference[slot] = slot < observer ? slot : slot + 1;
        }
        Arrays.sort(reference, Comparator.comparingDouble(i -> origin.squaredDistance(points.get(i))));
        for (int i = 0; i < order.length; i++) if (order[i] != reference[i]) return true;
        return false;
    }

    private static String report(boolean[] differences) {
        int first = -1;
        int mismatches = 0;
        for (int i = 0; i < differences.length; i++) {
            if (differences[i]) {
                if (first < 0) first = i;
                mismatches++;
            }
        }
        return (mismatches == 0 ? "ok" : "mismatch") + " n=" + differences.length
                + " mismatches=" + mismatches + (first < 0 ? "" : " first=" + first);
    }
}
