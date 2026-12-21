package dev.paralleltick.core.probe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ProbeTest {
    private static final Point ORIGIN = new Point(0, 0, 0);
    private static final List<Point> TIES = List.of(
            ORIGIN, new Point(-1, 0, 0), new Point(0, 0, 3), ORIGIN,
            new Point(0, 1, 0), new Point(0, -1, 0), new Point(2, 0, 0));

    public static void main(String[] args) throws Exception {
        check(Arrays.equals(DistanceProbe.rank(TIES, 0), new int[]{3, 1, 4, 5, 6, 2}),
                "self excluded by index, duplicate retained and ties stable");
        testCandidateOrder();
        runSamples();
        testIsolation();
        testFailureAndMismatch();
        testIncompleteSample();
        testReduction();
        testStop();
        System.out.println("ProbeTest passed");
    }

    private static void testCandidateOrder() {
        check(Arrays.equals(DistanceProbe.rankCandidates(ORIGIN, TIES), new int[]{0, 3, 1, 4, 5, 6, 2}),
                "observer separate from candidates, including duplicates at the origin");
        var extremes = List.of(new Point(Double.MAX_VALUE, 0, 0), new Point(-0.0, 0, 0),
                new Point(-Double.MAX_VALUE, 0, 0), new Point(-1, 0, 0), new Point(Double.MIN_VALUE, 0, 0));
        check(Arrays.equals(DistanceProbe.rankCandidates(ORIGIN, extremes), new int[]{1, 4, 3, 0, 2}),
                "overflow and underflow ties preserve input order");
        Random random = new Random(477);
        for (int n : new int[]{0, 1, 8, 15, 16, 17, 32, 64, 127, 128, 129, 256}) {
            for (int scenario = 0; scenario < 5; scenario++) {
                var candidates = new ArrayList<Point>();
                for (int i = 0; i < n; i++) {
                    candidates.add(switch (scenario) {
                        case 0 -> new Point(i, 0, 0);
                        case 1 -> new Point(n - i, 0, 0);
                        case 2 -> new Point(1, -1, 0);
                        case 3 -> new Point(random.nextInt(16) - 8, random.nextInt(16) - 8, random.nextInt(16) - 8);
                        default -> new Point(i == n / 2 ? Double.NaN : i, 0, 0);
                    });
                }
                var input = List.copyOf(candidates);
                var expected = new ArrayList<Integer>();
                for (int i = 0; i < n; i++) expected.add(i);
                expected.sort(java.util.Comparator.comparingDouble(i -> ORIGIN.squaredDistance(input.get(i))));
                int[] wanted = expected.stream().mapToInt(Integer::intValue).toArray();
                check(Arrays.equals(DistanceProbe.rankCandidates(ORIGIN, input), wanted),
                        "candidate ordering for n=" + n + ", scenario=" + scenario);
            }
        }
    }

    private static void runSamples() throws Exception {
        Random random = new Random(117);
        List<Point> dense = new ArrayList<>();
        for (int i = 0; i < DistanceProbe.MAX_POINTS; i++) {
            dense.add(new Point(random.nextInt(16), random.nextInt(16), random.nextInt(16)));
        }
        for (int workers : new int[]{1, 2, 3, 8}) {
            try (DistanceProbe probe = new DistanceProbe(workers)) {
                check(!probe.submit(List.of()), "empty");
                check(!probe.submit(List.of(ORIGIN)), "too few");
                check(!probe.submit(Arrays.asList(ORIGIN, null)), "null");
                check(!probe.submit(List.of(ORIGIN, new Point(Double.NaN, 0, 0))), "nonfinite");
                check(!probe.submit(java.util.Collections.nCopies(129, ORIGIN)), "too many");
                for (List<Point> sample : List.of(TIES, dense, TIES.subList(0, 2))) {
                    check(probe.submit(sample), "accepted");
                    await(probe, "ok n=" + sample.size() + " mismatches=0");
                }
            }
        }
    }

    private static void testIsolation() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch resume = new CountDownLatch(1);
        Set<Thread> workers = ConcurrentHashMap.newKeySet();
        try (DistanceProbe probe = new DistanceProbe(2, (points, observer) -> {
            workers.add(Thread.currentThread());
            started.countDown();
            try {
                check(resume.await(5, TimeUnit.SECONDS), "nonblocking submission");
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            return DistanceProbe.rank(points, observer);
        })) {
            List<Point> mutable = new ArrayList<>(TIES);
            check(probe.submit(mutable), "initial submission");
            check(started.await(5, TimeUnit.SECONDS), "both partitions started");
            check(workers.size() == 2 && !workers.contains(Thread.currentThread()), "two workers");
            check(probe.isBusy() && !probe.submit(mutable), "overlap rejected");
            mutable.clear();
            resume.countDown();
            await(probe, "ok n=7 mismatches=0");
            check(!probe.isBusy(), "ready for next sample");
        } finally {
            resume.countDown();
        }
    }

    private static void testFailureAndMismatch() throws Exception {
        AtomicBoolean fail = new AtomicBoolean(true);
        try (DistanceProbe probe = new DistanceProbe(2, (points, observer) -> {
            if (fail.getAndSet(false)) throw new IllegalStateException("test");
            int[] order = DistanceProbe.rank(points, observer);
            if (observer == 0) {
                // Same ranks by distance, wrong input order among ties.
                order[1] = 4;
                order[2] = 1;
            }
            return order;
        })) {
            check(probe.submit(TIES), "error sample");
            await(probe, "error n=7");
            check(probe.submit(TIES), "recovery after failure");
            await(probe, "mismatch n=7 mismatches=1 first=0");
        }
    }

    private static void testIncompleteSample() throws Exception {
        for (boolean interrupt : new boolean[]{false, true}) {
            AtomicBoolean first = new AtomicBoolean(true);
            try (DistanceProbe probe = new DistanceProbe(1, (points, observer) -> {
                if (first.getAndSet(false)) {
                    if (!interrupt) throw new AssertionError("injected ranker failure");
                    Thread.currentThread().interrupt();
                }
                return DistanceProbe.rank(points, observer);
            })) {
                check(probe.submit(TIES), "accepted incomplete sample");
                await(probe, "error n=7");
                check(probe.submit(TIES), "retry complete sample");
                await(probe, "ok n=7 mismatches=0");
            }
        }
        System.out.println("PT_PROBE interrupted=true assertion=true recovered=true");
    }

    private static void testReduction() throws Exception {
        CountDownLatch later = new CountDownLatch(1);
        try (DistanceProbe probe = new DistanceProbe(2, (points, observer) -> {
            if (observer == 1) {
                try {
                    check(later.await(5, TimeUnit.SECONDS), "second partition delayed");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return new int[0];
            }
            if (observer == 4) {
                later.countDown();
                return new int[0];
            }
            return DistanceProbe.rank(points, observer);
        })) {
            check(probe.submit(TIES), "reduction");
            await(probe, "mismatch n=7 mismatches=2 first=1");
        }
    }

    private static void testStop() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        DistanceProbe probe = new DistanceProbe(1, (points, observer) -> {
            started.countDown();
            try {
                if (!interrupted.await(5, TimeUnit.SECONDS)) throw new AssertionError("not interrupted");
            } catch (InterruptedException e) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
            return DistanceProbe.rank(points, observer);
        });
        try {
            check(probe.submit(TIES) && started.await(5, TimeUnit.SECONDS), "running before close");
        } finally {
            probe.close();
        }
        check(interrupted.await(5, TimeUnit.SECONDS), "close interrupts pending work");
        probe.close();
        check(!probe.submit(TIES) && probe.status().startsWith("closed"), "closed remains closed");
    }

    private static void await(DistanceProbe probe, String expected) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (probe.status().startsWith("running") && System.nanoTime() < end) Thread.sleep(1);
        check(probe.status().startsWith(expected), "expected " + expected + ", saw " + probe.status());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
