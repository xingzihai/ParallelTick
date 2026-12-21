package dev.paralleltick.core.profile;

import static dev.paralleltick.core.profile.Timings.Scope.*;

public final class TimingsTest {
    private static long now;

    public static void main(String[] args) throws InterruptedException {
        WorkloadTest.run();
        for (int invalid : new int[]{0, -1, Timings.MAX_TICKS + 1}) {
            try {
                new Timings(invalid);
                throw new AssertionError("Unbounded profiling window");
            } catch (IllegalArgumentException expected) {
                // Rejected before allocating the window.
            }
        }
        var external = new Timings(2, () -> 999);
        external.beginTick();
        external.endTick(5_000_000);
        external.beginTick();
        external.endTick(9_000_000);
        if (!external.tickSummary().equals("ticks=2/2 avg=7.000ms p50=5.000ms p95=9.000ms p99=9.000ms"))
            throw new AssertionError("Bad external tick durations: " + external.tickSummary());
        nestedAndPercentiles();
        malformedTicks();
        topTypesAndBounds();
        threadIsolation();
        System.out.println("TimingsTest passed");
    }

    private static void nestedAndPercentiles() {
        var timer = new Timings(100, () -> now);
        contains(timer, "ticks=0/100 avg=0.000ms");
        for (int i = 1; i <= 100; i++) {
            timer.beginTick();
            timer.enterEntity("minecraft:villager");
            timer.enter(AI);
            timer.enter(AI);
            now += 250_000;
            timer.exit(AI);
            now += 250_000;
            timer.exit(AI);
            timer.enter(SENSOR_SORT);
            now += 500_000;
            timer.exit(SENSOR_SORT);
            timer.exit(ENTITY);
            now += (i - 1L) * 1_000_000;
            timer.endTick();
        }
        if (!timer.complete() || timer.ticks() != 100) throw new AssertionError("Window not closed");
        String original = timer.summary();
        timer.beginTick();
        timer.exit(ENTITY);
        timer.endTick();
        if (!original.equals(timer.summary())) throw new AssertionError("Finished window changed");
        contains(timer, "avg=50.500ms p50=50.000ms p95=95.000ms p99=99.000ms",
                "ENTITY=100/100.000ms", "AI=200/75.000ms", "SENSOR_SORT=100/50.000ms",
                "top5=[minecraft:villager=100/100.000ms]", "unbalancedTicks=0");
    }

    private static void malformedTicks() {
        var timer = new Timings(4, () -> now);
        timer.endTick();
        timer.beginTick();
        timer.enter(PATH);
        now += 1_000_000;
        timer.exit(PATH);
        timer.beginTick(); // Previous tick never finished.
        timer.enterEntity("test:discard");
        timer.exit(ENTITY);
        timer.exit(AI); // Failed nesting discards even already balanced calls.
        timer.endTick();
        timer.beginTick();
        timer.enter(AI);
        timer.exit(PUSH);
        timer.endTick();
        timer.beginTick();
        for (int i = 0; i < 200; i++) timer.enter(AI);
        timer.endTick();
        timer.beginTick();
        timer.enter(PUSH);
        now += 1_000_000;
        timer.exit(PUSH);
        contains(timer, "PUSH=0/");
        timer.endTick();
        contains(timer, "ticks=4/4", "unbalancedTicks=3", "missingTickEdges=2",
                "ENTITY=0/", "PATH=0/", "PUSH=1/1.000ms", "top5=[]");
    }

    private static void topTypesAndBounds() {
        var timer = new Timings(1, () -> now);
        timer.beginTick();
        for (int i = 0; i < 257; i++) {
            timer.enterEntity("test:e" + i);
            now += (i + 1L) * 1_000_000;
            timer.exit(ENTITY);
        }
        timer.enterEntity("invalid entity\nname");
        timer.exit(ENTITY);
        timer.endTick();
        contains(timer, "ENTITY=258/", "otherTypes=2/257.000ms",
                "top5=[test:e255=1/256.000ms,test:e254=1/255.000ms,test:e253=1/254.000ms,"
                        + "test:e252=1/253.000ms,test:e251=1/252.000ms]");
    }

    private static void threadIsolation() throws InterruptedException {
        var timer = new Timings(1);
        timer.beginTick();
        var worker = new Thread(() -> {
            timer.beginTick();
            timer.enter(PATH);
            timer.exit(PATH);
            timer.endTick();
        });
        worker.start();
        worker.join();
        if (timer.ticks() != 0) throw new AssertionError("Worker closed server tick");
        timer.endTick();
        contains(timer, "ticks=1/1", "PATH=0/", "unbalancedTicks=0", "missingTickEdges=0");
    }

    private static void contains(Timings timer, String... parts) {
        String report = timer.summary();
        for (String part : parts) {
            if (!report.contains(part)) throw new AssertionError("Expected " + part + " in " + report);
        }
    }
}
