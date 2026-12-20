package dev.paralleltick.core.client;

import java.util.Arrays;
import java.util.Locale;

/** Bounded start-to-start wall-clock intervals. Owned only by the local render thread. */
public final class FrameWindow {
    public static final int MIN = 60;
    public static final int MAX = 3600;
    private final long[] intervals;
    private long last;
    private boolean started;
    private int count;
    private int breaks;

    public FrameWindow(int frames) {
        if (frames < MIN || frames > MAX) throw new IllegalArgumentException("frame count");
        intervals = new long[frames];
    }

    public void frame(long now) {
        if (done()) return;
        long elapsed = now - last;
        if (started && elapsed > 0) intervals[count++] = elapsed;
        last = now;
        started = true;
    }

    /** Do not count the interval across a pause, focus change or loading screen. */
    public void interrupt() {
        if (started && !done()) breaks++;
        started = false;
    }

    public boolean done() { return count == intervals.length; }

    public String summary() {
        String progress = "frames=" + count + "/" + intervals.length + " gaps=" + breaks;
        if (!done()) return progress;
        long[] sorted = intervals.clone();
        Arrays.sort(sorted);
        double total = 0;
        for (long span : sorted) total += span;
        return progress + String.format(Locale.ROOT,
                " fps=%.1f avg=%.3fms p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms",
                count * 1e9 / total, total / count / 1e6, ms(sorted, 50), ms(sorted, 95),
                ms(sorted, 99), ms(sorted, 100));
    }

    private static double ms(long[] sorted, int pct) {
        return sorted[(pct * sorted.length + 99) / 100 - 1] / 1e6;
    }
}
