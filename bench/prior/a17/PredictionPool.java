package dev.paralleltick.core.live;

import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;

/**
 * Bounded, nonblocking speculation for a group of observers. The only objects
 * published to workers are private arrays of numbers and single-use requests.
 */
public final class PredictionPool implements AutoCloseable {
    public static final int MAX_JOBS = 64;
    private final SharedWorkers executor;
    private final boolean ownsWorkers;
    private volatile boolean closed;
    private final LongAdder failures = new LongAdder();
    private final LongAdder completed = new LongAdder();

    public PredictionPool(int workers) { this(new SharedWorkers(workers), true); }

    public PredictionPool(SharedWorkers workers) { this(workers, false); }

    private PredictionPool(SharedWorkers workers, boolean owned) {
        executor = java.util.Objects.requireNonNull(workers);
        ownsWorkers = owned;
    }

    /** IDs only describe an earlier candidate order. IDs never authorize a result. */
    public static final class Layout {
        // Row zero is the first observer. A peer removes its own row and
        // inserts row zero at the exact position in its observed candidate list.
        private final int[] ids;
        private final int omitted, inserted;
        public Layout(int[] source, int n) {
            this(0, source, n);
        }
        private Layout(int observer, int[] source, int n) {
            if (n < 2 || n > source.length || n > Prediction.LIMIT) throw new IllegalArgumentException("Size");
            ids = new int[n+1];
            ids[0] = observer;
            System.arraycopy(source, 0, ids, 1, n);
            omitted = 0;
            inserted = -1;
        }
        private Layout(int[] ids, int omitted, int inserted) {
            this.ids = ids;
            this.omitted = omitted;
            this.inserted = inserted;
        }
        public int size() { return ids.length - 1; }

        private int row(int i) {
            if (omitted == 0) return i+1;
            if (i == inserted) return 0;
            int r = i < inserted ? i+1 : i;
            return r < omitted ? r : r+1;
        }

        /** Try just the last group. Never retain the caller's mutable buffer. */
        public static Layout remember(int observer, int[] source, int n, Layout recent) {
            if (recent != null && n == recent.size() && n <= source.length) {
                int[] rows = recent.ids;
                int omit = 0, insert = -1;
                for (int i = 0; i < n; i++) {
                    if (rows[i+1] == observer) omit = i+1;
                    if (source[i] == rows[0]) insert = i;
                }
                if (omit != 0 && insert != -1) {
                    Layout peer = new Layout(rows, omit, insert);
                    int i = 0;
                    while (i < n && rows[peer.row(i)] == source[i]) i++;
                    if (i == n) return peer;
                }
            }
            return new Layout(observer, source, n);
        }
    }

    /** One owner's position snapshot, built before submission, sealed on first publish. */
    public static final class Frame {
        private int[] ids;
        private boolean shared;
        private final short[] table;
        private final double[] xyz;
        private int count;
        private boolean sealed;
        private volatile boolean cancelled;
        private SortCosts.Workers sample;
        private long dispatch;

        public void sampleTo(SortCosts.Workers sink) {
            if (sealed) throw new IllegalStateException("Frame sealed");
            sample = sink;
        }

        public Frame(int capacity) {
            this(capacity, null);
        }
        public Frame(int capacity, Layout hint) {
            if (capacity < 3 || capacity > Prediction.LIMIT + 1) throw new IllegalArgumentException("Size");
            shared = hint != null && hint.ids.length == capacity;
            ids = shared ? hint.ids : new int[capacity];
            xyz = new double[3 * capacity];
            table = new short[Integer.highestOneBit(capacity) << 2];
        }
        public boolean sharedIds() { return shared && count == ids.length; }
        public void add(int id, double x, double y, double z) {
            if (sealed || count == ids.length) throw new IllegalStateException("Frame closed or full");
            int slot = id & (table.length - 1);
            while (table[slot] != 0) {
                if (ids[table[slot]-1] == id) throw new IllegalArgumentException("Duplicate entity ID");
                slot = (slot + 1) & (table.length - 1);
            }
            // Only IDs can be shared. A mismatch detaches before the first
            // write. Coordinates always come from this call, even within a tick.
            if (shared && ids[count] != id) {
                ids = ids.clone();
                shared = false;
            }
            if (!shared) ids[count] = id;
            int p = count * 3;
            xyz[p] = x;
            xyz[p+1] = y;
            xyz[p+2] = z;
            table[slot] = (short) ++count;
        }
        private int position(int id) {
            int slot = id & (table.length - 1);
            while (table[slot] != 0) {
                int i = table[slot]-1;
                if (ids[i] == id) return i * 3;
                slot = (slot + 1) & (table.length - 1);
            }
            return -1;
        }
        public boolean contains(int id) { return position(id) >= 0; }
        public void cancel() { cancelled = true; }
        private double distance(double x, double y, double z, int q) {
            double dx = x - xyz[q], dy = y - xyz[q+1], dz = z - xyz[q+2];
            return dx * dx + dy * dy + dz * dz;
        }
        private Prediction estimate(Job job, double[] keys, Prediction.Workspace work) {
            Layout layout = job.layout;
            boolean direct = layout.ids == ids && ids[layout.omitted] == job.observer;
            int p = direct ? layout.omitted * 3 : position(job.observer);
            if (p < 0) return null;
            int n = layout.size();
            double x = xyz[p], y = xyz[p+1], z = xyz[p+2];
            if (direct) {
                int i = 0;
                for (int row = 1; row <= n; row++) {
                    if (row == layout.omitted) continue;
                    if (i == layout.inserted) keys[i++] = distance(x, y, z, 0);
                    keys[i++] = distance(x, y, z, row * 3);
                }
                if (i == layout.inserted) keys[i] = distance(x, y, z, 0);
            } else {
                for (int i = 0; i < n; i++) {
                    int q = position(layout.ids[layout.row(i)]);
                    if (q < 0) return null;
                    keys[i] = distance(x, y, z, q);
                }
            }
            return work.rankAfterFull(keys, n, job.prior);
        }
    }

    public static final class Job {
        private final int observer;
        private final Layout layout;
        private final Prediction prior;
        private boolean repaired;
        private volatile Prediction result;
        private volatile boolean abandoned, missing;
        private long worker, elapsed;
        // Only read after acquiring the non-null volatile result.
        public long elapsedNs() { return result == null ? 0 : elapsed; }
        public Job(int observer, Layout layout) { this(observer, layout, null); }
        public Job(int observer, Layout layout, Prediction prior) {
            this.prior = prior;
            if (layout == null) throw new IllegalArgumentException("Missing layout");
            this.observer = observer;
            this.layout = layout;
        }
        public Prediction poll() { return result; }
        public boolean repaired() { return result != null && repaired; }
        public boolean missing() { return missing; }
        public void abandon() { abandoned = true; }
        public long workerId() { return result == null ? 0 : worker; }
    }

    /** Start multiple independent lanes. No future joins and no caller-runs policy. */
    public boolean submit(Frame frame, Job[] source, int n) {
        return submit(frame, source, n, executor.size());
    }

    public boolean submit(Frame frame, Job[] source, int n, int limit) {
        if (limit < 1) return false;
        if (frame.sealed || frame.count != frame.ids.length || n < 1 || n > source.length || n > MAX_JOBS)
            throw new IllegalArgumentException("Frame or job count");
        Job[] jobs = Arrays.copyOf(source, n);
        for (Job job : jobs) if (job == null) throw new IllegalArgumentException("Missing job");
        frame.sealed = true;
        int lanes = Math.min(limit, Math.min(executor.size(), n));
        if (closed) return false;
        if (frame.sample != null) frame.dispatch = System.nanoTime();
        if (executor.submitOrder(lanes, first -> run(frame, jobs, first, lanes))) return true;
        frame.cancel();
        return false;
    }

    // Scratch space belongs only to the daemon thread, never to a server or a job.
    private static final class Scratch {
        final Prediction.Workspace work = new Prediction.Workspace();
        final double[] keys = new double[Prediction.LIMIT];
    }
    private static final ThreadLocal<Scratch> LOCAL = ThreadLocal.withInitial(Scratch::new);

    private void run(Frame frame, Job[] jobs, int first, int stride) {
        SortCosts.Workers sample = frame.sample;
        long delay = sample == null ? 0 : System.nanoTime() - frame.dispatch;
        long compute = 0;
        int measured = 0, published = 0;
        try {
            Scratch local = LOCAL.get();
            for (int i = first; i < jobs.length && !frame.cancelled && !closed; i += stride) {
                Job job = jobs[i];
                if (job.abandoned) continue;
                long before = local.work.repairs();
                long start = sample == null ? 0 : System.nanoTime();
                Prediction answer = frame.estimate(job, local.keys, local.work);
                if (sample != null) {
                    job.elapsed = System.nanoTime() - start;
                    compute += job.elapsed;
                    measured++;
                }
                if (answer == null) {
                    job.missing = true;
                    continue;
                }
                if (job.abandoned || frame.cancelled || closed) continue;
                job.repaired = local.work.repairs() != before;
                job.worker = Thread.currentThread().getId();
                job.result = answer;
                published++;
            }
        } catch (RuntimeException | LinkageError failure) {
            failures.increment();
            frame.cancel();
        } finally {
            if (published != 0) completed.add(published);
            if (sample != null) sample.record(delay, measured, compute);
        }
    }
    public int activeWorkers() { return executor.activeWorkers(); }
    public long completed() { return completed.sum(); }
    public long failures() { return failures.sum(); }
    @Override public void close() {
        closed = true;
        if (ownsWorkers) executor.close();
    }
}
