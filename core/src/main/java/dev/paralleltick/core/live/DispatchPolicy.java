package dev.paralleltick.core.live;

/**
 * Owner-thread-only scheduling feedback. Each level owns an independent table.
 * A refusal never bypasses validation or changes which entities are processed.
 */
public final class DispatchPolicy {
    private final Bucket[] groups = new Bucket[8];

    public Bucket group(int size, int interval) {
        if (size < 128 || size > 512 || (interval != 1 && interval != 20)) {
            throw new IllegalArgumentException("Unsupported cohort");
        }
        int index = (size >>> 7) - 1 + (interval == 20 ? 4 : 0);
        Bucket g = groups[index];
        if (g == null) groups[index] = g = new Bucket(interval);
        return g;
    }

    public enum Event { CONTINUE, BACKOFF, RESUME, STALE }

    public static final class Bucket {
        // In Alpha 15 even ~5-12x aggregate local rank time per launch
        // did not reliably buy wall time. This is a conservative heuristic,
        // not a claim that all of the trigger's elapsed time can be saved.
        private static final int HEADROOM = 12;
        private final int cadence;
        private int strikes, delay, pausedAt, observations;
        private long launch, local;
        private int sampleIn, lastSkip;
        private boolean hasSkipped, stale;

        private Bucket(int cadence) { this.cadence = cadence; }

        // An independent phase per bucket prevents alternating dimensions
        // from capturing every sample. Failed submissions do not advance it.
        public boolean sampleNext() { return sampleIn == 0; }

        public void submitted() {
            if (sampleIn == 0) sampleIn = 7;
            else sampleIn--;
        }

        public boolean firstSkip(int tick) {
            if (hasSkipped && lastSkip == tick) return false;
            hasSkipped = true;
            lastSkip = tick;
            return true;
        }

        public boolean probing() { return delay != 0; }

        public boolean cautious() { return probing() || strikes != 0; }

        /** Reserve capacity only after repeated measurements of a useful wave. */
        public int valuableCadence(int sent, int full) {
            return !probing() && observations >= 3 && 2 * full >= sent && local * full >= HEADROOM * launch
                    ? cadence : 0;
        }

        /** Unsigned difference handles an int tick counter crossing its sign bit. */
        public int allowance(int now) {
            if (delay == 0) return PredictionPool.MAX_JOBS;
            return Integer.compareUnsigned(now - pausedAt, delay * cadence) < 0 ? 0 : (stale ? 8 : 12);
        }

        // If the first consumer keeps getting ahead of the worker, leave
        // one or two early peers on the caller. Recheck regularly. This never
        // suppresses a small cohort or changes the size of a recovery probe.
        private int localPrefix, misses, hits;
        public int prefix(int peers) {
            return peers >= 16 && !probing() ? localPrefix : 0;
        }
        public void firstResult(boolean ready) {
            if (probing()) return;
            if (ready) {
                misses = 0;
                if (++hits >= 12) {
                    localPrefix = Math.max(0, localPrefix - 1);
                    hits = 0;
                }
            } else {
                hits = 0;
                if (++misses >= 2) {
                    localPrefix = Math.min(2, localPrefix + 1);
                    misses = 0;
                }
            }
        }

        // An estimate for the one synchronous trigger, not a measurement of CPU saved.
        // Reject outliers such as JVM pauses. At most one observation per sampled wave.
        public void timing(long dispatchNs, long rankNs) {
            if (dispatchNs <= 0 || rankNs <= 0 || dispatchNs > 2_000_000 || rankNs > 2_000_000) return;
            if (observations == 0) {
                launch = dispatchNs;
                local = rankNs;
            } else {
                launch += (dispatchNs - launch) / 4;
                local += (rankNs - local) / 4;
            }
            if (observations < 3) observations++;
        }

        /** Count only accepted full sorts. Cheap repairs cannot justify expensive speculation. */
        public Event finish(int tick, int sent, int full) {
            return finish(tick, sent, full, 0);
        }

        /**
         * A completed permutation rejected against current keys proves a stale prediction.
         * A late, missing, abandoned or cheap result is not evidence of a changing world.
         * Shorten the first trial only when at least half the wave failed validation and
         * no full sort paid off. Keep the ordinary three-strike policy for all other waves.
         */
        public Event finish(int tick, int sent, int full, int invalid) {
            if (sent <= 0 || sent > PredictionPool.MAX_JOBS || full < 0 || full > sent
                    || invalid < 0 || invalid > sent - full)
                throw new IllegalArgumentException("Invalid cohort feedback");
            boolean churn = sent >= 8 && full == 0 && 2 * invalid >= sent;
            // Require headroom over snapshot + submission. A probe has a smaller population,
            // so use it to retest adoption, then learn fresh costs on the next full waves.
            boolean weak = full * 2 < sent || (delay == 0 && observations >= 3 && local * full < HEADROOM * launch);
            if (weak) {
                if (churn || delay != 0 || ++strikes >= 3) {
                    stale |= churn;
                    delay = delay == 0 ? 4 : Math.min(64, delay * 2);
                    if (stale) delay = Math.max(8, delay);
                    pausedAt = tick;
                    hits = misses = localPrefix = 0;
                    strikes = observations = 0;
                    return churn ? Event.STALE : Event.BACKOFF;
                }
            } else {
                strikes = 0;
                if (delay != 0) {
                    delay = observations = 0;
                    stale = false;
                    return Event.RESUME;
                }
            }
            return Event.CONTINUE;
        }
    }
}
