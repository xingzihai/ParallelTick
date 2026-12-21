package dev.paralleltick.core.live;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-session elapsed times in nanoseconds. Only the numeric Workers sink can
 * reach a pool lane. All other counters have a single owner (the server).
 * Neither sampling nor formatting changes the decision to accept a result.
 */
public final class SortCosts {
    private static final int CALL_PERIOD = 127, WAVE_PERIOD = 17;
    private final boolean enabled;
    private final Workers workers = new Workers();
    private int callsLeft, wavesLeft;
    private long calls, waves, keys, validation, ranks, local, retryCount, retries;
    private long snapshot, submit, accepted, acceptedNs;

    public SortCosts(boolean enabled) { this.enabled = enabled; }

    // The periods are coprime to both 32-observer groups and 16-frame motion.
    public boolean call() {
        if (!enabled || callsLeft-- != 0) return false;
        callsLeft = CALL_PERIOD - 1;
        calls++;
        return true;
    }

    public void keys(long ns) { keys += ns; }
    public void validation(long ns) { validation += ns; }
    public void rank(long ns, boolean retry) {
        local += ns;
        ranks++;
        if (retry) {
            retries += ns;
            retryCount++;
        }
    }

    /** Count successful submissions, never failed or undersized attempts. */
    public boolean sampleWave() { return enabled && wavesLeft == 0; }
    public Workers sink() { return workers; }
    public void submitted(long snapshotNs, long submitNs) {
        if (!enabled || wavesLeft-- != 0) return;
        wavesLeft = WAVE_PERIOD - 1;
        waves++;
        snapshot += snapshotNs;
        submit += submitNs;
    }

    public void adopted(long ns) {
        accepted++;
        acceptedNs += ns;
    }

    /** A lane reports once per sampled batch, including any work discarded in flight. */
    public static final class Workers {
        private final AtomicLong lanes = new AtomicLong(), queue = new AtomicLong();
        private final AtomicLong jobs = new AtomicLong(), compute = new AtomicLong();
        void record(long dispatchDelay, int count, long duration) {
            queue.addAndGet(dispatchDelay);
            compute.addAndGet(duration);
            jobs.addAndGet(count);
            lanes.incrementAndGet();
        }
    }

    public String stats() {
        return "costSampling=" + enabled + " costSamples=" + calls + " waveSamples=" + waves
                + " keysNs=" + keys + " verifyNs=" + validation + " rankSamples=" + ranks
                + " rankNs=" + local + " retrySamples=" + retryCount + " retryNs=" + retries
                + " snapshotNs=" + snapshot + " submitNs=" + submit
                + " laneSamples=" + workers.lanes.get() + " queueNs=" + workers.queue.get()
                + " workSamples=" + workers.jobs.get() + " workNs=" + workers.compute.get()
                + " adoptedSamples=" + accepted + " adoptedNs=" + acceptedNs;
    }
}
