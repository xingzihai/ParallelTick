package dev.paralleltick.core.collision;

import dev.paralleltick.core.live.SharedWorkers;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One outstanding batch per owner, no worker access to the owner or game. A set
 * bit is an index into the original ordered list, never a persistent entity ID.
 * The caller must separately verify world, object identities and encounter order.
 */
public final class OverlapBatch implements AutoCloseable {
    public static final int MAX_BODIES = 4096;
    public static final int MAX_QUERIES = 512;
    private static final int BINS = 16;

    public record Box(double x0, double y0, double z0, double x1, double y1, double z1) {
        public Box {
            if (!(x0 <= x1 && y0 <= y1 && z0 <= z1)
                    || !Double.isFinite(x0) || !Double.isFinite(y0) || !Double.isFinite(z0)
                    || !Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(z1)) {
                throw new IllegalArgumentException("Invalid bounds");
            }
        }

        public boolean intersects(Box b) {
            return x0 < b.x1 && x1 > b.x0 && z0 < b.z1 && z1 > b.z0 && y0 < b.y1 && y1 > b.y0;
        }
    }

    public static final class Hits {
        private final long[][] masks;
        private final int contributors;

        private Hits(long[][] masks, int contributors) {
            this.masks = masks;
            this.contributors = contributors;
        }

        public int contributors() { return contributors; }
        public int size() { return masks.length; }
        public BitSet row(int query) { return BitSet.valueOf(masks[query]); }

        public int next(int query, int from) {
            if (from < 0) throw new IndexOutOfBoundsException(from);
            long[] row = masks[query];
            int w = from >>> 6;
            if (w >= row.length) return -1;
            long remaining = row[w] & (-1L << (from & 63));
            while (remaining == 0) {
                if (++w == row.length) return -1;
                remaining = row[w];
            }
            return 64 * w + Long.numberOfTrailingZeros(remaining);
        }
    }

    private final Thread owner = Thread.currentThread();
    private final SharedWorkers workers;
    private final int maxLanes;
    private final boolean ownsWorkers;
    private Ticket current;
    private OverlapIndex previous;
    private boolean closed;

    public OverlapBatch(int workers) { this(SharedWorkers.standalone(Math.min(16, workers)), workers, true); }

    public OverlapBatch(SharedWorkers workers) { this(workers, workers.size()); }

    public OverlapBatch(SharedWorkers workers, int maxLanes) { this(workers, maxLanes, false); }

    private OverlapBatch(SharedWorkers workers, int maxLanes, boolean owned) {
        if (maxLanes < 1 || maxLanes > 16) throw new IllegalArgumentException("Lane count");
        this.workers = workers;
        this.maxLanes = Math.min(maxLanes, workers.size());
        ownsWorkers = owned;
    }

    /** Null means unavailable. All work is speculative. Never wait for a ticket. */
    public Ticket submit(Box[] bodies, Box[] queries, int tick) {
        return submit(bodies, queries, tick, false, maxLanes);
    }

    /** Reuse the last accepted numeric index. No change to the take contract. */
    public Ticket submitIndexed(Box[] bodies, Box[] queries, int tick) {
        return submitIndexed(bodies, queries, tick, maxLanes);
    }

    public Ticket submitIndexed(Box[] bodies, Box[] queries, int tick, int limit) {
        return submit(bodies, queries, tick, true, limit);
    }

    private Ticket submit(Box[] bodies, Box[] queries, int tick, boolean indexed, int limit) {
        checkOwner();
        if (closed || current != null || bodies.length == 0 || bodies.length > MAX_BODIES
                || queries.length == 0 || queries.length > MAX_QUERIES) return null;
        int words = (bodies.length + 63) >>> 6;
        if (limit < 1) return null;
        int count = Math.min(Math.min(limit, words), Math.min(maxLanes, workers.availableBackground()));
        if (count == 0) return null;
        Ticket t = new Ticket(bodies, queries, tick, words, count, indexed, previous);
        current = t;
        if (!workers.submitBackground(count, i -> t.filter(i * words / count, (i + 1) * words / count))) {
            discard(t);
            return null;
        }
        return t;
    }

    /** One-shot. Tick subtraction also handles the signed tick counter wrapping. */
    public Hits take(Ticket ticket, Box[] currentBodies, Box[] currentQueries, int now) {
        checkOwner();
        if (ticket == null || ticket != current) return null;
        current = null;
        if (!ticket.ready() || ticket.failed || Integer.compareUnsigned(now - ticket.tick, 1) > 0
                || !Arrays.equals(ticket.bodies, currentBodies) || !Arrays.equals(ticket.queries, currentQueries)) {
            ticket.cancelled = true;
            return null;
        }
        previous = ticket.index;
        return ticket.hits;
    }

    public void discard(Ticket ticket) {
        checkOwner();
        if (ticket != null && current == ticket) {
            current = null;
            ticket.cancelled = true;
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Not the owner");
    }

    @Override public void close() {
        checkOwner();
        closed = true;
        previous = null;
        discard(current);
        if (ownsWorkers) workers.close();
    }

    public static final class Ticket {
        private final Box[] bodies, queries;
        private final int tick;
        private final Hits hits;
        private final OverlapIndex index, base;
        private final AtomicInteger left;
        private volatile boolean failed, cancelled;

        private Ticket(Box[] bodies, Box[] queries, int tick, int words, int count,
                       boolean indexed, OverlapIndex previous) {
            this.bodies = bodies.clone();
            this.queries = queries.clone();
            for (Box b : this.bodies) Objects.requireNonNull(b);
            for (Box q : this.queries) Objects.requireNonNull(q);
            this.tick = tick;
            this.hits = new Hits(new long[queries.length][words], count);
            this.index = indexed ? new OverlapIndex(this.bodies, this.queries, hits.masks) : null;
            this.base = indexed ? previous : null;
            this.left = new AtomicInteger(count);
        }

        public boolean ready() { return left.get() == 0; }

        /** Diagnostic only. Consumers must still validate the ticket with take. */
        public int reusedBodies() {
            return ready() && !failed && !cancelled && index != null ? index.reusedBodies() : 0;
        }

        private void filter(int first, int end) {
            boolean finished = false;
            try {
                if (!cancelled && (index == null || !index.patch(base, first, end))) scan(first, end);
                finished = true;
            } finally {
                if (!finished) failed = true;
                left.decrementAndGet();
            }
        }

        // Bucket numbers are monotone. If the width overflows or is too
        // small, all positions go into one bucket. Exact tests still decide.
        private static int bin(double value, double low, double scale) {
            if (!(scale > 0) || !Double.isFinite(scale)) return 0;
            return Math.min(BINS - 1, Math.max(0, (int)((value - low) * scale)));
        }

        private void scan(int first, int end) {
            double x0 = Double.POSITIVE_INFINITY, z0 = x0, x1 = -x0, z1 = -x0;
            int limit = Math.min(end << 6, bodies.length);
            for (int i = first << 6; i < limit; i++) {
                Box b = bodies[i];
                x0 = Math.min(x0, b.x0); z0 = Math.min(z0, b.z0);
                x1 = Math.max(x1, b.x1); z1 = Math.max(z1, b.z1);
            }
            double dx = BINS / (x1 - x0), dz = BINS / (z1 - z0);
            int[] bins = new int[queries.length * 4];
            for (int i = 0; i < queries.length; i++) {
                Box q = queries[i];
                bins[4*i] = bin(q.x1, x0, dx); bins[4*i+1] = bin(q.x0, x0, dx);
                bins[4*i+2] = bin(q.z1, z0, dz); bins[4*i+3] = bin(q.z0, z0, dz);
            }
            long[] minX = new long[BINS], maxX = new long[BINS], minZ = new long[BINS], maxZ = new long[BINS];
            // Every lane owns whole words, including a possibly short last one.
            for (int w = first; w < end && !cancelled; w++) {
                Arrays.fill(minX, 0); Arrays.fill(maxX, 0); Arrays.fill(minZ, 0); Arrays.fill(maxZ, 0);
                int start = w << 6, stop = Math.min(start + 64, limit);
                double maxLeft = Double.NEGATIVE_INFINITY, maxBottom = maxLeft, maxNear = maxLeft;
                double minRight = -maxLeft, minTop = minRight, minFar = minRight;
                for (int i = start; i < stop; i++) {
                    Box b = bodies[i];
                    long bit = 1L << (i - start);
                    minX[bin(b.x0, x0, dx)] |= bit; maxX[bin(b.x1, x0, dx)] |= bit;
                    minZ[bin(b.z0, z0, dz)] |= bit; maxZ[bin(b.z1, z0, dz)] |= bit;
                    maxLeft = Math.max(maxLeft, b.x0); maxBottom = Math.max(maxBottom, b.y0);
                    maxNear = Math.max(maxNear, b.z0); minRight = Math.min(minRight, b.x1);
                    minTop = Math.min(minTop, b.y1); minFar = Math.min(minFar, b.z1);
                }
                // Prefixes of lower bounds and suffixes of upper bounds
                // retain every possible intersection, even at bin edges.
                for (int k = 1; k < BINS; k++) {
                    minX[k] |= minX[k-1]; minZ[k] |= minZ[k-1];
                    maxX[BINS-1-k] |= maxX[BINS-k]; maxZ[BINS-1-k] |= maxZ[BINS-k];
                }
                for (int i = 0; i < queries.length; i++) {
                    Box q = queries[i];
                    if (q.x1 > maxLeft && q.x0 < minRight && q.y1 > maxBottom && q.y0 < minTop
                            && q.z1 > maxNear && q.z0 < minFar) {
                        hits.masks[i][w] = -1L >>> (64 - (stop - start));
                        continue;
                    }
                    long candidates = minX[bins[4*i]] & maxX[bins[4*i+1]]
                            & minZ[bins[4*i+2]] & maxZ[bins[4*i+3]];
                    long mask = 0;
                    while (candidates != 0) {
                        int bit = Long.numberOfTrailingZeros(candidates);
                        if (q.intersects(bodies[start + bit])) mask |= 1L << bit;
                        candidates &= candidates - 1;
                    }
                    hits.masks[i][w] = mask;
                }
            }
        }
    }
}
