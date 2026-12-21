package dev.paralleltick.core.profile;

import dev.paralleltick.core.profile.TickAnalysis.Orders;
import dev.paralleltick.core.profile.TickAnalysis.Sample;
import static dev.paralleltick.core.profile.Timings.Scope.*;

public final class TickAnalysisTest {
    private TickAnalysisTest() {}
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    public static void main(String[] args) {
        long[] now = {0};
        Timings t = new Timings(10, () -> now[0]);
        TickAnalysis a = new TickAnalysis(t, true);
        for (int i = 0; i < 10; i++) {
            t.beginTick();
            t.enter(BRAIN);
            now[0] += 2;
            t.enter(START_TASKS);
            now[0] += 10;
            t.enter(START_TASKS);
            now[0] += 30;
            t.exit(START_TASKS);
            now[0] += 5;
            t.exit(START_TASKS);
            now[0] += 2;
            t.exit(i == 0 ? MOVE : BRAIN);
            t.endTick((i == 9 ? 58 : 49L + i) * 1_000_000L);
            a.record(i + 20, new Sample(100, 1, 10, new Orders(i, i, 0, 0, 0)),
                    new Sample(500, 1, i == 5 ? -1 : 12, new Orders(i + 1, i, 1, 0, 0)));
        }
        check(t.ownNanos(BRAIN) == 36 && t.ownNanos(START_TASKS) == 405, "double counting");
        String b = a.bottleneck(), s = a.slowTicks(), e = a.efficiency();
        check(b.contains("discarded=1") && b.contains("worstTick=29") && b.contains("over50=8"), b);
        check(s.contains("over50=8 top=[#29=58.000ms") && s.contains("#25=")
                && !s.contains("#24=") && s.contains("top=START_TASKS"), s);
        check(e.contains("submitted=10 adopted=9 invalid=1 late=0 faults=0")
                && e.contains("gcMs=0 jitMs=n/a"), e);

        Timings bare = new Timings(2, () -> 0);
        TickAnalysis off = new TickAnalysis(bare, false);
        var absent = new Sample(-1, -1, -1, null);
        for (int i=0; i<2; i++) {
            bare.beginTick();
            bare.endTick(51_000_000);
            off.record(i, absent, absent);
        }
        check(off.slowTicks().contains("top=[#0=") && off.bottleneck().contains("scopes=off")
                && off.efficiency().contains("mainCpuMs=n/a gcMs=n/a jitMs=n/a orders=off"), off.efficiency());
        System.out.println("TickAnalysisTest passed (recursive, corrupt, slowest five, ties, unavailable)");
    }
}
