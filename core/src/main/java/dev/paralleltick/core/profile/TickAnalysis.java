package dev.paralleltick.core.profile;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Collectors;

/** Confined to the server thread. Reports only completed ticks in the current window. */
public final class TickAnalysis {
    public static final long SLOW_NS = 50_000_000L;
    private static final int LIMIT = 5;
    private final Slow[] top = new Slow[LIMIT];
    private final Timings timings;
    private final boolean deep;
    private long cpu, wall, gc, jit, max;
    private int slow, worstTick, finished;
    private Orders first, last;

    public record Orders(long sent, long used, long invalid, long late, long faults) {}
    public record Sample(long cpuNs, long gcMs, long jitMs, Orders orders) {}
    private record Slow(int tick, long nanos, long cpu, long gc, long jit, Timings.Scope scope) {
        String describe() {
            return "#" + tick + "=" + ms(nanos) + "ms(cpu=" + ms(cpu) + ",gc=" + count(gc)
                    + ",jit=" + count(jit) + ",top=" + (scope == null ? "-" : scope) + ")";
        }
    }

    public TickAnalysis(Timings timings, boolean deep) {
        this.timings = timings;
        this.deep = deep;
    }

    public void record(int tick, Sample start, Sample end) {
        if (timings.ticks() != finished + 1) throw new IllegalStateException("Expected one completed tick");
        long dt = timings.lastNanos();
        long processor = delta(start.cpuNs, end.cpuNs);
        long collections = delta(start.gcMs, end.gcMs);
        long compiler = delta(start.jitMs, end.jitMs);
        if (finished++ == 0) first = start.orders;
        last = end.orders;
        wall += dt;
        cpu = sum(cpu, processor);
        gc = sum(gc, collections);
        jit = sum(jit, compiler);
        if (dt > max) { max = dt; worstTick = tick; }
        if (dt <= SLOW_NS) return;
        slow++;
        for (int i = 0; i < LIMIT; i++) {
            if (top[i] != null && top[i].nanos >= dt) continue;
            System.arraycopy(top, i, top, i + 1, LIMIT - 1 - i);
            top[i] = new Slow(tick, dt, processor, collections, compiler, timings.lastLeader());
            break;
        }
    }

    private static long delta(long a, long b) { return a < 0 || b < a ? -1 : b - a; }
    private static long sum(long a, long b) { return a < 0 || b < 0 ? -1 : a + b; }
    private static String count(long n) { return n < 0 ? "n/a" : Long.toString(n); }
    private static String ms(long ns) {
        return ns < 0 ? "n/a" : String.format(Locale.ROOT, "%.3f", ns / 1e6);
    }

    public String bottleneck() {
        String detail = deep ? " ownMs=[" + Arrays.stream(Timings.Scope.values())
                .filter(s -> timings.ownNanos(s) > 0)
                .sorted(Comparator.comparingLong(timings::ownNanos).reversed())
                .map(s -> s + "=" + ms(timings.ownNanos(s))).collect(Collectors.joining(",")) + "]"
                + " discarded=" + timings.discarded() : " scopes=off";
        return timings.tickSummary() + " maxMs=" + ms(max) + " worstTick=" + (finished == 0 ? "-" : worstTick)
                + " over50=" + slow + detail;
    }

    public String slowTicks() {
        StringBuilder result = new StringBuilder("over50=" + slow + " top=[");
        for (int i = 0; i < LIMIT && top[i] != null; i++) {
            if (i > 0) result.append(' ');
            result.append(top[i].describe());
        }
        return result.append(']').toString();
    }

    public String efficiency() {
        String result = "wallMs=" + ms(wall) + " mainCpuMs=" + ms(cpu) + " gcMs=" + count(gc)
                + " jitMs=" + count(jit);
        if (first == null || last == null) return result + " orders=off";
        return result + " submitted=" + count(delta(first.sent, last.sent))
                + " adopted=" + count(delta(first.used, last.used))
                + " invalid=" + count(delta(first.invalid, last.invalid))
                + " late=" + count(delta(first.late, last.late))
                + " faults=" + count(delta(first.faults, last.faults));
    }
}
