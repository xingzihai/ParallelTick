package dev.paralleltick.core.live;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * Bounded lanes shared by one logical server. Each lane has one daemon and
 * one queue slot reserved for live order work. Diagnostic batches may use
 * idle lanes only. No waits for results, caller execution or task preemption.
 * Tasks must capture numeric snapshots only, never a world or server owner.
 */
public final class SharedWorkers implements AutoCloseable {
    private static final AtomicInteger IDS = new AtomicInteger();
    private final Lane[] lanes;
    private final boolean standalone;
    private final AtomicBoolean submitting = new AtomicBoolean();
    private final AtomicLong backgroundLanes = new AtomicLong();
    private volatile boolean closed;

    private static final class Lane {
        final AtomicInteger pending = new AtomicInteger();
        final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(2), task -> {
                    Thread thread = new Thread(null, task, "ParallelTick-order-" + IDS.incrementAndGet(), 0, false);
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());

        Lane() { executor.allowCoreThreadTimeOut(true); }

        void issue(IntConsumer task, int index) {
            pending.incrementAndGet();
            try {
                executor.execute(() -> {
                    try { task.accept(index); }
                    finally { pending.decrementAndGet(); }
                });
            } catch (RejectedExecutionException rejected) {
                pending.decrementAndGet();
                throw rejected;
            }
        }
    }

    public SharedWorkers(int workers) { this(workers, false); }

    /** Private diagnostic sessions have no live sort competing for a slot. */
    public static SharedWorkers standalone(int workers) { return new SharedWorkers(workers, true); }

    private SharedWorkers(int workers, boolean standalone) {
        if (workers < 1 || workers > (standalone ? 128 : 16)) throw new IllegalArgumentException("Worker count");
        this.standalone = standalone;
        lanes = new Lane[workers];
        for (int i = 0; i < workers; i++) lanes[i] = new Lane();
    }

    public int size() { return lanes.length; }

    public int activeWorkers() {
        int total = 0;
        for (Lane lane : lanes) total += lane.executor.getPoolSize();
        return total;
    }

    public int availableBackground() { return closed ? 0 : available(standalone ? 2 : 1); }

    private int available(int limit) {
        int total = 0;
        for (Lane lane : lanes) if (lane.pending.get() < limit) total++;
        return total;
    }

    public long backgroundLanes() { return backgroundLanes.get(); }

    public boolean submitBackground(int count, IntConsumer task) {
        if (!submit(count, task, standalone ? 2 : 1)) return false;
        backgroundLanes.addAndGet(count);
        return true;
    }

    boolean submitOrder(int count, IntConsumer task) { return submit(count, task, 2); }

    // Single producer. A competing submitter loses immediately. Pending counts
    // can only decrease between admission and issue, except for our own work.
    private boolean submit(int count, IntConsumer task, int limit) {
        if (count < 1 || count > size() || task == null || closed || !submitting.compareAndSet(false, true))
            return false;
        try {
            if (closed || available(limit) < count) return false;
            int issued = 0;
            // Prefer idle lanes. Track selected indices so a fast completion
            // cannot cause two partitions of one wave to run on the same lane.
            if (limit == 2 && !standalone && count < lanes.length) {
                int used = 0;
                for (int load = 0; load <= 1; load++) {
                    for (int i = 0; i < lanes.length; i++) {
                        if ((used & (1 << i)) != 0 || lanes[i].pending.get() > load) continue;
                        lanes[i].issue(task, issued++);
                        used |= 1 << i;
                        if (issued == count) return true;
                    }
                }
            } else {
                for (Lane lane : lanes) {
                    if (lane.pending.get() >= limit) continue;
                    lane.issue(task, issued++);
                    if (issued == count) return true;
                }
            }
            return false;
        } catch (RejectedExecutionException rejected) {
            // Shutdown can race with the handoff of a wave.
            // Callers invalidate the private ticket and ignore partial work.
            return false;
        } finally {
            submitting.set(false);
        }
    }

    @Override public void close() {
        closed = true;
        for (Lane lane : lanes) lane.executor.shutdownNow();
    }
}
