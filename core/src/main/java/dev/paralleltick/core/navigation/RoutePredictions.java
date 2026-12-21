package dev.paralleltick.core.navigation;

import dev.paralleltick.core.live.SharedWorkers;
import java.util.Arrays;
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
    private final SharedWorkers workers;
    private final int maxLanes;
    private final boolean ownsWorkers;
    private final Workspace[] scratch;
    private final Thread owner = Thread.currentThread();
    private Batch current;
    private boolean closed;

    public RoutePredictions(int workers) { this(SharedWorkers.standalone(Math.min(16, workers)), workers, true); }

    public RoutePredictions(SharedWorkers workers) { this(workers, workers.size()); }

    public RoutePredictions(SharedWorkers workers, int maxLanes) { this(workers, maxLanes, false); }

    private RoutePredictions(SharedWorkers workers, int maxLanes, boolean owned) {
        if (maxLanes < 1 || maxLanes > 16) throw new IllegalArgumentException("Lane count");
        this.workers = workers;
        this.maxLanes = Math.min(maxLanes, workers.size());
        ownsWorkers = owned;
        scratch = new Workspace[this.maxLanes];
        Arrays.setAll(scratch, i -> new Workspace());
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong route owner");
    }

    /** Reject instead of queueing if a preceding batch is still running. */
    public Batch submit(int tick, int maxAge, Surface map, Query[] queries) {
        return submit(tick, maxAge, map, queries, maxLanes);
    }

    public Batch submit(int tick, int maxAge, Surface map, Query[] queries, int limit) {
        checkOwner();
        if (closed || (current != null && current.remaining.get() != 0)) return null;
        if (map == null || queries == null || queries.length == 0 || queries.length > MAX_JOBS
                || maxAge < 0 || maxAge > MAX_AGE) return null;
        Query[] copy = queries.clone();
        for (Query q : copy) if (q == null || !map.open(q.start()) || !map.open(q.target())) return null;
        if (limit < 1) return null;
        int active = Math.min(Math.min(limit, copy.length), Math.min(maxLanes, workers.availableBackground()));
        if (active == 0) return null;
        Batch b = new Batch(tick, maxAge, map, copy, active);
        Workspace[] spaces = scratch;
        if (!workers.submitBackground(active, i -> b.run(i, spaces[i]))) {
            b.canceled = true;
            return null;
        }
        if (current != null) current.canceled = true;
        current = b;
        return b;
    }

    @Override public void close() {
        checkOwner();
        if (closed) return;
        closed = true;
        if (current != null) current.canceled = true;
        current = null;
        if (ownsWorkers) workers.close();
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
