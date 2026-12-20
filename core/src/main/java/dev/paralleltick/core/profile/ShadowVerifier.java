package dev.paralleltick.core.profile;

import dev.paralleltick.core.probe.DistanceProbe;
import dev.paralleltick.core.probe.Point;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A single read-only comparison window. The submitting thread supplies a complete
 * candidate list in original order and the game's observed permutation of it.
 * Workers never see game objects and never supply results to the simulation.
 */
public final class ShadowVerifier implements AutoCloseable {
    @FunctionalInterface
    interface Ranker {
        int[] rank(Point origin, List<Point> points);
    }

    private record Difference(long sequence, int tick, int slot, int expected, int actual) {}

    private final ThreadPoolExecutor pool;
    private final Ranker ranker;
    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong matched = new AtomicLong();
    private final AtomicLong mismatched = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicReference<Difference> first = new AtomicReference<>();

    public ShadowVerifier(int workers) {
        this(workers, DistanceProbe::rankCandidates);
    }

    ShadowVerifier(int workers, Ranker ranker) {
        if (workers < 1 || workers > 8) throw new IllegalArgumentException("workers must be in [1, 8]");
        this.ranker = Objects.requireNonNull(ranker);
        AtomicInteger ids = new AtomicInteger();
        pool = new ThreadPoolExecutor(workers, workers, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16), task -> {
                    Thread t = new Thread(null, task, "ParallelTick-shadow-" + ids.incrementAndGet(), 0, false);
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
    }

    /** Never wait for capacity or run the comparison on the caller. No partial samples. */
    public boolean submit(int tick, Point observer, List<Point> candidates, int[] expected) {
        if (pool.isShutdown() || pool.getQueue().remainingCapacity() == 0 || !finite(observer)
                || candidates == null || expected == null || expected.length > DistanceProbe.MAX_POINTS
                || candidates.size() != expected.length) return drop();

        int[] order = expected.clone();
        boolean[] seen = new boolean[order.length];
        for (int index : order) {
            if (index < 0 || index >= order.length || seen[index]) return drop();
            seen[index] = true;
        }
        for (Point point : candidates) if (!finite(point)) return drop();
        List<Point> points = List.copyOf(candidates);
        long sequence = submitted.incrementAndGet();
        try {
            pool.execute(() -> compare(sequence, tick, observer, points, order));
            return true;
        } catch (RejectedExecutionException rejected) {
            return drop(); // Shutdown may race with submission.
        }
    }

    private static boolean finite(Point point) {
        return point != null && Double.isFinite(point.x()) && Double.isFinite(point.y())
                && Double.isFinite(point.z());
    }

    private boolean drop() {
        dropped.incrementAndGet();
        return false;
    }

    private void compare(long sequence, int tick, Point observer, List<Point> points, int[] expected) {
        try {
            int[] actual = ranker.rank(observer, points);
            if (Thread.currentThread().isInterrupted()) {
                dropped.incrementAndGet();
                return;
            }
            if (actual == null || actual.length != expected.length) {
                errors.incrementAndGet();
                return;
            }
            int index = Arrays.mismatch(expected, actual);
            if (index < 0) {
                matched.incrementAndGet();
                return;
            }
            var difference = new Difference(sequence, tick, index, expected[index], actual[index]);
            // Preserve submission order even when workers finish in the opposite order.
            first.getAndUpdate(prev -> prev == null || sequence < prev.sequence() ? difference : prev);
            mismatched.incrementAndGet();
        } catch (RuntimeException | LinkageError failure) {
            errors.incrementAndGet();
        }
    }

    public String summary() {
        var d = first.get();
        return "matched=" + matched.get() + " mismatched=" + mismatched.get()
                + " dropped=" + dropped.get() + " errors=" + errors.get()
                + (d == null ? "" : " firstTick=" + d.tick() + " slot=" + d.slot()
                + " expected=" + d.expected() + " actual=" + d.actual());
    }

    /** Stop accepting input and drain the queue asynchronously. */
    public void finish() { pool.shutdown(); }

    public boolean done() { return pool.isTerminated(); }

    /** Abort a window on world shutdown. Queued work is never executed by the caller. */
    @Override public void close() { dropped.addAndGet(pool.shutdownNow().size()); }
}
