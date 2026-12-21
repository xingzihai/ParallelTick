package dev.paralleltick.core.profile;

final class WorkloadTest {
    private static void check(String report, String... expected) {
        for (String item : expected) {
            if (!report.contains(item)) throw new AssertionError(item + " missing in " + report);
        }
    }

    static void run() throws InterruptedException {
        for (int ticks : new int[]{19, 1201}) {
            try {
                new Workload(ticks, true);
                throw new AssertionError("Unbounded diagnostics");
            } catch (IllegalArgumentException expected) {
                // Only a bounded recording is allowed.
            }
        }
        var w = new Workload(20, true);
        Object a = new String("same"), b = new String("same");
        w.end(1, 120, 0, 0, 0, true); // Command in the middle of a tick.
        w.begin(130, 70, 90, 80);
        w.prepared(10_000_000);
        for (int i = 0; i < 8; i++) {
            w.fullReorder(a, 300, 1);
            w.fullReorder(b, 300, 1);
            w.fullReorder(a, 300, 20);
            w.fullReorder(a, 301, 1);
            w.fullReorder(a, 300, 0);
            w.fullReorder(a, 127, 1);
        }
        var wrongThread = new Thread(() -> {
            w.fullReorder(a, 300, 1);
            w.end(1, 0, 0, 0, 0, true);
        });
        wrongThread.start();
        wrongThread.join();
        check(w.report(), "ticks=0/20", "peakGroup=0 ", "calls=0 ");
        w.end(50_000_000, 178, 118, 90, 80, true);
        check(w.report(), "over50=0 ", "peakGroup=8 ", "groupTicks=0 ", "prepareShare=20.00%");
        w.begin(200, 120, 90, 80);
        for (int i = 0; i < 9; i++) w.fullReorder(a, 511, 20);
        for (int i = 0; i < 64; i++) w.fullReorder(b, 128 + i, 1);
        w.end(80_000_000, 273, 193, 98, 87, true);
        for (int i = 2; i < 20; i++) {
            w.begin(300, 193, 98, 87);
            w.end(1_000_000, 300, 193, 98, 87, true);
        }
        if (!w.done()) throw new AssertionError("Incomplete window");
        w.begin(0, 0, 0, 0);
        w.end(9, 999, 999, 999, 999, true);
        check(w.report(), "workload=done", "ticks=20/20", "p95=50.000ms p99=80.000ms", "over50=1 ",
                "calls=121 peakCalls=73 full=121 peakGroup=9 candidates=511 cadence=20 groupTicks=1",
                "ungrouped=1 submitted=8 adopted=7");
        var off = new Workload(20, false);
        off.begin(0, 0, 0, 0);
        off.fullReorder(a, 512, 1);
        off.end(-1, 1, 1, 1, 0, true);
        check(off.report(), "missingTimes=1 sensors=off");
        if (off.report().contains("calls=")) throw new AssertionError("Unavailable counts shown");
        System.out.println("PT_WORKLOAD_TEST windows=2 identity=true cadence=true saturation=true");
    }
}
