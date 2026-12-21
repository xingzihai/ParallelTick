package dev.paralleltick.core.navigation;

import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.FlatRoutes.Workspace;

/**
 * Single-producer, single-flight prediction session. A lane touches only flat
 * snapshots, never game objects. Publication exposes diagnostics, not a path
 * that a caller might accidentally install in the live navigation system.
 */
public final class RoutePredictions implements AutoCloseable {
    public enum Verdict { WAITING, STALE, NO_ROUTE, DIFFERENT, MATCH }

    private static final int MAX_JOBS = 256;
    private static final int MAX_AGE = 40;
    private final ThreadPoolExecutor[] lanes;
    private final Workspace[] scratch;
    private final Thread owner = Thread.currentThread();
    private Batch current;
    private boolean closed;

    public RoutePredictions(int workers) {
        if (workers < 1 || workers > 16) throw new IllegalArgumentException("Worker count");
        lanes = new ThreadPoolExecutor[workers];
        scratch = new Workspace[workers];
        for (int i = 0; i < workers; i++) {
            String name = "ParallelTick-route-" + i;
            lanes[i] = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1), task -> {
                        var thread = new Thread(null, task, name, 0, false);
                        thread.setDaemon(true);
                        return thread;
                    });
            lanes[i].allowCoreThreadTimeOut(true);
            scratch[i] = new Workspace();
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong route owner");
    }

    /** Reject instead of queueing if a preceding batch is still running. */
    public Batch submit(int tick, int maxAge, Surface map, Query[] queries) {
        checkOwner();
        if (closed || (current != null && current.remaining.get() != 0)) return null;
        if (map == null || queries == null || queries.length == 0 || queries.length > MAX_JOBS
                || maxAge < 0 || maxAge > MAX_AGE) return null;
        Query[] copy = queries.clone();
        for (Query q : copy) if (q == null || !map.open(q.start()) || !map.open(q.target())) return null;
        if (current != null) current.canceled = true;
        int active = Math.min(lanes.length, copy.length);
        Batch b = new Batch(tick, maxAge, map, copy, active);
        current = b;
        try {
            for (int lane = 0; lane < active; lane++) {
                int i = lane;
                Workspace space = scratch[i];
                lanes[i].execute(() -> b.run(i, space));
            }
            return b;
        } catch (RejectedExecutionException failure) {
            close();
            return null;
        }
    }

    @Override public void close() {
        checkOwner();
        if (closed) return;
        closed = true;
        if (current != null) current.canceled = true;
        current = null;
        for (var lane : lanes) lane.shutdownNow();
    }

    public static final class Batch {
        private final int tick, maxAge, lanes;
        private final Query[] queries;
        private final Surface map;
        private final int[][] results;
        private final long[] searchTimes;
        private final AtomicInteger remaining;
        private volatile boolean canceled;

        private Batch(int tick, int maxAge, Surface map, Query[] queries, int lanes) {
            this.tick = tick;
            this.maxAge = maxAge;
            this.map = map;
            this.queries = queries;
            this.lanes = lanes;
            results = new int[queries.length][];
            searchTimes = new long[lanes];
            remaining = new AtomicInteger(lanes);
        }

        private void run(int lane, Workspace space) {
            long begin = System.nanoTime();
            boolean complete = false;
            try {
                for (int i = lane; i < queries.length; i += lanes) {
                    if (canceled || Thread.currentThread().isInterrupted()) return;
                    results[i] = space.plan(map, queries[i]);
                }
                complete = true;
            } finally {
                if (!complete) canceled = true;
                searchTimes[lane] = System.nanoTime() - begin;
                // One atomic completion per lane publishes every preceding array write.
                remaining.decrementAndGet();
            }
        }

        public boolean finished() { return remaining.get() == 0 || canceled; }
        public int contributors() { return finished() && !canceled ? lanes : 0; }

        /** Longest lane elapsed time, not wall time of the whole batch and not CPU time. */
        public long longestSearchNanos() {
            if (contributors() == 0) return 0;
            long max = 0;
            for (long n : searchTimes) max = Math.max(n, max);
            return max;
        }

        private boolean fresh(int now, Surface current, int index, Query key) {
            return !canceled && Integer.compareUnsigned(now - tick, maxAge) <= 0
                    && index >= 0 && index < queries.length && queries[index].equals(key)
                    && map.same(current);
        }

        /** A diagnostic length only. Pending, missing and stale results all give zero. */
        public int length(int now, Surface current, int index, Query key) {
            return finished() && fresh(now, current, index, key) ? results[index].length : 0;
        }

        /** Compare every cell in order. A null reference represents an incomplete game path. */
        public Verdict compare(int now, Surface current, int index, Query key, int[] reference) {
            if (!fresh(now, current, index, key)) return Verdict.STALE;
            if (!finished()) return Verdict.WAITING;
            if (canceled) return Verdict.STALE;
            int[] path = results[index];
            if (path.length == 0) return Verdict.NO_ROUTE;
            return Arrays.equals(path, reference) ? Verdict.MATCH : Verdict.DIFFERENT;
        }
    }
}
