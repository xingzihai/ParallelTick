package dev.paralleltick.core.live;

import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Bounded, nonblocking speculation for a group of observers. The only objects
 * published to workers are private arrays of numbers and single-use requests.
 */
public final class PredictionPool implements AutoCloseable {
    public static final int MAX_JOBS = 64;
    private static final AtomicInteger IDS = new AtomicInteger();
    private final ThreadPoolExecutor executor;
    private final int workers;
    private final LongAdder failures = new LongAdder();
    private final LongAdder completed = new LongAdder();

    public PredictionPool(int workers) {
        if (workers < 1 || workers > 8) throw new IllegalArgumentException("Worker count");
        this.workers = workers;
        executor = new ThreadPoolExecutor(workers, workers, 15, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(workers), task -> {
                    Thread t = new Thread(null, task, "ParallelTick-order-" + IDS.incrementAndGet(), 0, false);
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
    }

    /** IDs only describe an earlier candidate order. IDs never authorize a result. */
    public static final class Layout {
        private final int[] ids;
        public Layout(int[] source, int n) {
            if (n < 2 || n > source.length || n > Prediction.LIMIT) throw new IllegalArgumentException("Size");
            ids = Arrays.copyOf(source, n);
        }
        public int size() { return ids.length; }
    }

    /** One owner's position snapshot, built before submission, sealed on first publish. */
    public static final class Frame {
        private final int[] ids;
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
            if (capacity < 3 || capacity > Prediction.LIMIT + 1) throw new IllegalArgumentException("Size");
            ids = new int[capacity];
            xyz = new double[3 * capacity];
            table = new short[Integer.highestOneBit(capacity) << 2];
        }
        public void add(int id, double x, double y, double z) {
            if (sealed || count == ids.length) throw new IllegalStateException("Frame closed or full");
            int slot = id & (table.length - 1);
            while (table[slot] != 0) {
                if (ids[table[slot]-1] == id) throw new IllegalArgumentException("Duplicate entity ID");
                slot = (slot + 1) & (table.length - 1);
            }
            ids[count] = id;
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
        private Prediction estimate(Job job, double[] keys, Prediction.Workspace work) {
            int p = position(job.observer);
            if (p < 0) return null;
            int[] order = job.layout.ids;
            double x = xyz[p], y = xyz[p+1], z = xyz[p+2];
            for (int i = 0; i < order.length; i++) {
                int q = position(order[i]);
                if (q < 0) return null;
                double dx = x - xyz[q], dy = y - xyz[q+1], dz = z - xyz[q+2];
                keys[i] = dx * dx + dy * dy + dz * dz;
            }
            return work.rankAfterFull(keys, order.length, job.prior);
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
        if (frame.sealed || frame.count != frame.ids.length || n < 1 || n > source.length || n > MAX_JOBS)
            throw new IllegalArgumentException("Frame or job count");
        Job[] jobs = Arrays.copyOf(source, n);
        for (Job job : jobs) if (job == null) throw new IllegalArgumentException("Missing job");
        frame.sealed = true;
        int lanes = Math.min(workers,n);
        if (executor.isShutdown() || executor.getQueue().remainingCapacity() < lanes) return false;
        if (frame.sample != null) frame.dispatch = System.nanoTime();
        try {
            for (int lane = 0; lane < lanes; lane++) {
                final int first = lane;
                executor.execute(() -> run(frame, jobs, first, lanes));
            }
            return true;
        } catch (RejectedExecutionException busy) {
            frame.cancel();
            return false;
        }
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
            for (int i = first; i < jobs.length && !frame.cancelled; i += stride) {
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
                if (job.abandoned || frame.cancelled) continue;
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
    public int activeWorkers() { return executor.getPoolSize(); }
    public long completed() { return completed.sum(); }
    public long failures() { return failures.sum(); }
    @Override public void close() { executor.shutdownNow(); }
}
