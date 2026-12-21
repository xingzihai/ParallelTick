package dev.paralleltick.core.profile;

import java.util.Arrays;
import java.util.Locale;

/**
 * Fixed-size diagnostic for a single owner, with no callbacks into the game.
 * One group is a dimension identity, exact candidate count and cadence.
 * Coincident expensive calls do not imply that the peers see one another.
 */
public final class Workload {
    private final Thread owner = Thread.currentThread();
    private final Timings times;
    private final Object[] dimensions = new Object[64];
    private final int[] sizes = new int[64], periods = new int[64], counts = new int[64];
    private int groups, busy, unavailable, peakGroup, peakSize, peakPeriod, currentPeak;
    private long calls, full, sent, used, peakCalls, skipped, slow, totalNs, preparationNs;
    private int currentSize, currentPeriod;
    private long currentSkipped, currentNs;
    private long callsAtStart, fullAtStart, sentAtStart, usedAtStart;
    private boolean active, sensors;

    public Workload(int ticks, boolean sensors) {
        if (ticks < 20 || ticks > 1200) throw new IllegalArgumentException("Expected 20..1200 ticks");
        this.sensors = sensors;
        times = new Timings(ticks);
    }

    public boolean done() { return times.complete(); }

    public void begin(long calls, long full, long sent, long used) {
        if (Thread.currentThread() != owner || done() || active) return;
        times.beginTick();
        callsAtStart = calls;
        fullAtStart = full;
        sentAtStart = sent;
        usedAtStart = used;
        active = true;
    }

    public boolean recording() { return active && sensors && Thread.currentThread() == owner; }

    public void prepared(long elapsedNs) {
        if (recording() && elapsedNs > 0) currentNs += elapsedNs;
    }

    /** Called only for full reorders with a previous equal-length order. */
    public void fullReorder(Object dimension, int size, int cadence) {
        if (!recording() || dimension == null || size < 128 || size > 512 || (cadence != 1 && cadence != 20)) return;
        int i = 0;
        while (i < groups && (dimensions[i] != dimension || sizes[i] != size || periods[i] != cadence)) i++;
        if (i == groups) {
            if (groups == counts.length) {
                currentSkipped++;
                return;
            }
            groups++;
            dimensions[i] = dimension;
            sizes[i] = size;
            periods[i] = cadence;
            counts[i] = 0;
        }
        if (++counts[i] > currentPeak) {
            currentPeak = counts[i];
            currentSize = size;
            currentPeriod = cadence;
        }
    }

    public void end(long serverNs, long calls, long full, long sent, long used, boolean enabled) {
        if (Thread.currentThread() != owner || !active) return;
        active = false;
        times.endTick(serverNs > 0 ? serverNs : -1);
        if (serverNs <= 0) unavailable++;
        else {
            if (serverNs > 50_000_000L) slow++;
            totalNs += serverNs;
        }
        sensors &= enabled;
        if (sensors) {
            long count = calls - callsAtStart;
            this.calls += count;
            this.full += full - fullAtStart;
            this.sent += sent - sentAtStart;
            this.used += used - usedAtStart;
            peakCalls = Math.max(peakCalls, count);
            preparationNs += currentNs;
            skipped += currentSkipped;
            if (currentPeak > peakGroup) {
                peakGroup = currentPeak;
                peakSize = currentSize;
                peakPeriod = currentPeriod;
            }
            if (currentPeak >= 9) busy++; // trigger plus eight possible peers
        }
        Arrays.fill(dimensions, 0, groups, null);
        groups = currentPeak = 0;
        currentNs = currentSkipped = 0;
    }

    public String report() {
        if (Thread.currentThread() != owner) return "off_thread";
        String summary = "workload=" + (done() ? "done" : "running") + " " + times.tickSummary()
                + " over50=" + slow + " missingTimes=" + unavailable;
        if (!sensors) return summary + " sensors=off";
        String share = totalNs > 0 && unavailable == 0
                ? String.format(Locale.ROOT, "%.2f%%", 100.0 * preparationNs / totalNs) : "n/a";
        return summary + " sensors=on calls=" + calls + " peakCalls=" + peakCalls + " full=" + full
                + " peakGroup=" + peakGroup + " candidates=" + peakSize + " cadence=" + peakPeriod
                + " groupTicks=" + busy + " ungrouped=" + skipped + " submitted=" + sent
                + " adopted=" + used + " prepareShare=" + share;
    }
}
