package dev.paralleltick.core.profile;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Bounded, owner-thread-only tick window. Durations are inclusive, including nested
 * calls of the same scope. Never add scope times to estimate wall time.
 */
public final class Timings {
    public enum Scope { ENTITY, AI, PUSH, PATH, SENSOR_SORT, BRAIN, MEMORY, SENSORS, START_TASKS, RUN_TASKS, MOVE, COLLIDE, POI_READ }

    public static final int MAX_TICKS = 72_000;
    private static final int MAX_DEPTH = 128;
    private static final int MAX_TYPES = 256;

    private final Thread owner = Thread.currentThread();
    private final LongSupplier clock;
    private final long[] durations;
    private final Scope[] stack = new Scope[MAX_DEPTH];
    private final long[] starts = new long[MAX_DEPTH];
    // Subtract direct children once, including recursion. Commit only balanced ticks.
    private final long[] children = new long[MAX_DEPTH];
    private final long[] pending = new long[Scope.values().length];
    private final long[] own = new long[pending.length];
    private Scope lastLeader;
    private final Counts[] entityTypes = new Counts[MAX_DEPTH];
    private final Counts[] scopes = new Counts[Scope.values().length];
    private final Map<String, Counts> types = new HashMap<>();
    private final Counts other = new Counts();

    private long tickStart;
    private int depth;
    private int finished;
    private int invalidScopes;
    private int missingTickEdges;
    private boolean active;
    private boolean broken;

    public Timings(int targetTicks) {
        this(targetTicks, System::nanoTime);
    }

    Timings(int targetTicks, LongSupplier clock) {
        if (targetTicks < 1 || targetTicks > MAX_TICKS) {
            throw new IllegalArgumentException("targetTicks must be between 1 and " + MAX_TICKS);
        }
        this.clock = Objects.requireNonNull(clock);
        durations = new long[targetTicks];
        Arrays.setAll(scopes, i -> new Counts());
    }

    public int ticks() { return finished; }

    public boolean complete() { return finished == durations.length; }

    public void beginTick() {
        if (Thread.currentThread() != owner || complete()) return;
        if (active) {
            missingTickEdges++;
            flush(false);
        }
        Arrays.fill(pending, 0L);
        active = true;
        broken = false;
        depth = 0;
        tickStart = clock.getAsLong();
    }

    public void endTick() { endTick(-1); }

    /** Use a complete, already measured server tick when the adapter supplies one. */
    public void endTick(long serverNanos) {
        if (Thread.currentThread() != owner || complete()) return;
        if (!active) {
            missingTickEdges++;
            return;
        }
        durations[finished++] = serverNanos >= 0 ? serverNanos : clock.getAsLong() - tickStart;
        // The outer tick is still measured even if its inner instrumentation failed.
        boolean valid = !broken && depth == 0;
        lastLeader = null;
        if (!valid) invalidScopes++;
        else {
            long largest = 0;
            for (int i = 0; i < own.length; i++) {
                own[i] += pending[i];
                if (pending[i] > largest) {
                    largest = pending[i];
                    lastLeader = SCOPES[i];
                }
            }
        }
        flush(valid);
        depth = 0;
        active = false;
    }

    private static final Scope[] SCOPES = Scope.values();
    public long lastNanos() { return finished == 0 ? 0 : durations[finished - 1]; }
    public Scope lastLeader() { return lastLeader; }
    public long ownNanos(Scope scope) { return own[scope.ordinal()]; }
    public int discarded() { return invalidScopes; }

    public void enter(Scope scope) { push(scope, null); }

    public void enterEntity(String type) { push(Scope.ENTITY, type); }

    private void push(Scope scope, String type) {
        if (Thread.currentThread() != owner || !active || broken) return;
        if (scope == null || depth == MAX_DEPTH) {
            broken = true;
            return;
        }
        stack[depth] = scope;
        if (scope == Scope.ENTITY) entityTypes[depth] = typeCounts(type);
        children[depth] = 0;
        starts[depth++] = clock.getAsLong();
    }

    public void exit(Scope scope) {
        if (Thread.currentThread() != owner || !active || broken) return;
        if (depth == 0 || stack[depth - 1] != scope) {
            broken = true;
            return;
        }
        long elapsed = clock.getAsLong() - starts[--depth];
        pending[scope.ordinal()] += elapsed - children[depth];
        if (depth > 0) children[depth - 1] += elapsed;
        scopes[scope.ordinal()].add(elapsed);
        if (scope == Scope.ENTITY) entityTypes[depth].add(elapsed);
    }

    private Counts typeCounts(String type) {
        if (type == null || type.isEmpty() || type.length() > 128) return other;
        Counts found = types.get(type);
        if (found != null) return found;
        if (types.size() >= MAX_TYPES || !type.matches("[a-zA-Z0-9_./:-]+")) return other;
        Counts created = new Counts();
        types.put(type, created);
        return created;
    }

    private void flush(boolean commit) {
        for (Counts counts : scopes) counts.flush(commit);
        for (Counts counts : types.values()) counts.flush(commit);
        other.flush(commit);
    }

    /** Report completed ticks only, using nearest-rank percentiles in milliseconds. */
    public String tickSummary() {
        if (Thread.currentThread() != owner) return "off_thread";
        long[] sorted = Arrays.copyOf(durations, finished);
        Arrays.sort(sorted);
        double mean = Arrays.stream(sorted).average().orElse(0.0);
        return String.format(Locale.ROOT,
                "ticks=%d/%d avg=%.3fms p50=%.3fms p95=%.3fms p99=%.3fms",
                finished, durations.length, mean / 1e6, percentile(sorted, 50),
                percentile(sorted, 95), percentile(sorted, 99));
    }

    public String summary() {
        if (Thread.currentThread() != owner) return "off_thread";
        StringBuilder out = new StringBuilder(tickSummary());
        for (Scope scope : Scope.values()) {
            out.append(' ').append(scope).append('=').append(scopes[scope.ordinal()]);
        }
        out.append(" unbalancedTicks=").append(invalidScopes)
                .append(" missingTickEdges=").append(missingTickEdges)
                .append(" otherTypes=").append(other).append(" top5=[");
        types.entrySet().stream().filter(e -> e.getValue().calls != 0)
                .sorted(Comparator.<Map.Entry<String, Counts>>comparingLong(e -> e.getValue().nanos)
                        .reversed().thenComparing(Map.Entry::getKey))
                .limit(5).forEach(entry -> {
                    if (out.charAt(out.length() - 1) != '[') out.append(',');
                    out.append(entry.getKey()).append('=').append(entry.getValue());
                });
        return out.append(']').toString();
    }

    private static double percentile(long[] sorted, int percent) {
        if (sorted.length == 0) return 0.0;
        return sorted[(sorted.length * percent - 1) / 100] / 1e6;
    }

    private static final class Counts {
        private long calls;
        private long nanos;
        private long pendingCalls;
        private long pendingNanos;

        void add(long elapsed) {
            pendingCalls++;
            pendingNanos += elapsed;
        }

        void flush(boolean commit) {
            if (commit) {
                calls += pendingCalls;
                nanos += pendingNanos;
            }
            pendingCalls = 0;
            pendingNanos = 0;
        }

        @Override public String toString() {
            return String.format(Locale.ROOT, "%d/%.3fms", calls, nanos / 1e6);
        }
    }
}
