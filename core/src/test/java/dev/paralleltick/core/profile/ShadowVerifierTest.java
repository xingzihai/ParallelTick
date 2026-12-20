package dev.paralleltick.core.profile;

import dev.paralleltick.core.probe.DistanceProbe;
import dev.paralleltick.core.probe.Point;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

public final class ShadowVerifierTest {
    private static final Point ORIGIN = new Point(0, 0, 0);
    private static final List<Point> POINTS = List.of(
            new Point(1, 0, 0), new Point(-1, 0, 0), ORIGIN, ORIGIN);
    private static final int[] CORRECT = {2, 3, 0, 1};
    private static final int[] SWAPPED_TIE = {2, 3, 1, 0};

    public static void main(String[] args) throws InterruptedException {
        validation();
        comparison();
        firstBySubmission();
        snapshotsAndBackpressure();
        abort();
        errors();
        System.out.println("ShadowVerifierTest passed");
    }

    private static void validation() throws InterruptedException {
        for (int workers : new int[]{0, 9}) {
            try {
                new ShadowVerifier(workers).close();
                throw new AssertionError("Accepted invalid worker count");
            } catch (IllegalArgumentException expected) {
                // Pool size is bounded.
            }
        }
        try (var v = new ShadowVerifier(8)) {
            check(!v.submit(1, null, POINTS, CORRECT));
            check(!v.submit(1, ORIGIN, null, CORRECT));
            check(!v.submit(1, ORIGIN, POINTS, null));
            check(!v.submit(1, new Point(Double.NaN, 0, 0), POINTS, CORRECT));
            check(!v.submit(1, ORIGIN, List.of(new Point(0, Double.POSITIVE_INFINITY, 0)), new int[]{0}));
            check(!v.submit(1, ORIGIN, Collections.singletonList(null), new int[]{0}));
            check(!v.submit(1, ORIGIN, POINTS, new int[]{0, 1, 2}));
            check(!v.submit(1, ORIGIN, POINTS, new int[]{0, 1, 2, 2}));
            check(!v.submit(1, ORIGIN, POINTS, new int[]{0, 1, 2, -1}));
            check(!v.submit(1, ORIGIN, POINTS, new int[]{0, 1, 2, 4}));
            int[] indices = new int[129];
            Arrays.setAll(indices, i -> i);
            check(!v.submit(1, ORIGIN, Collections.nCopies(129, ORIGIN), indices));
            check(v.submit(1, ORIGIN, Collections.nCopies(128, ORIGIN), Arrays.copyOf(indices, 128)));
            v.finish();
            expect(v, "matched=1 mismatched=0 dropped=11 errors=0");
        }
    }

    private static void comparison() throws InterruptedException {
        try (var v = new ShadowVerifier(2)) {
            check(v.submit(1, ORIGIN, List.of(), new int[0]));
            check(v.submit(2, ORIGIN, POINTS, CORRECT));
            check(v.submit(3, ORIGIN, POINTS, SWAPPED_TIE));
            v.finish();
            check(!v.submit(4, ORIGIN, POINTS, CORRECT));
            expect(v, "matched=2 mismatched=1 dropped=1 errors=0 firstTick=3 slot=2 expected=1 actual=0");
        }
    }

    private static void firstBySubmission() throws InterruptedException {
        var release = new CountDownLatch(1);
        try (var v = new ShadowVerifier(2, (observer, points) -> {
            if (observer == ORIGIN) hold(release);
            return DistanceProbe.rankCandidates(observer, points);
        })) {
            check(v.submit(10, ORIGIN, POINTS, SWAPPED_TIE));
            check(v.submit(11, new Point(0, 1, 0), POINTS, SWAPPED_TIE));
            await(() -> v.summary().contains("firstTick=11"));
            release.countDown();
            v.finish();
            expect(v, "matched=0 mismatched=2 dropped=0 errors=0 firstTick=10 slot=2 expected=1 actual=0");
        }
    }

    private static void snapshotsAndBackpressure() throws InterruptedException {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var v = stalled(entered, release)) {
            var points = new ArrayList<>(POINTS);
            int[] order = CORRECT.clone();
            check(v.submit(0, ORIGIN, points, order));
            check(entered.await(5, TimeUnit.SECONDS));
            points.clear();
            Arrays.fill(order, -1);
            for (int i = 1; i <= 16; i++) check(v.submit(i, ORIGIN, POINTS, CORRECT));
            check(!v.submit(17, ORIGIN, POINTS, CORRECT));
            v.finish();
            check(!v.done());
            release.countDown();
            expect(v, "matched=17 mismatched=0 dropped=1 errors=0");
        }
    }

    private static void abort() throws InterruptedException {
        var entered = new CountDownLatch(1);
        var v = stalled(entered, new CountDownLatch(1));
        try {
            check(v.submit(1, ORIGIN, POINTS, CORRECT));
            check(entered.await(5, TimeUnit.SECONDS));
            check(v.submit(2, ORIGIN, POINTS, CORRECT));
        } finally {
            v.close();
        }
        v.close();
        check(!v.submit(3, ORIGIN, POINTS, CORRECT));
        expect(v, "matched=0 mismatched=0 dropped=3 errors=0");
    }

    private static void errors() throws InterruptedException {
        try (var v = new ShadowVerifier(1, (observer, points) -> {
            if (points.isEmpty()) throw new IllegalStateException("Injected worker failure");
            return new int[0];
        })) {
            check(v.submit(1, ORIGIN, List.of(), new int[0]));
            check(v.submit(2, ORIGIN, POINTS, CORRECT));
            v.finish();
            expect(v, "matched=0 mismatched=0 dropped=0 errors=2");
        }
    }

    private static ShadowVerifier stalled(CountDownLatch entered, CountDownLatch release) {
        return new ShadowVerifier(1, (observer, points) -> {
            entered.countDown();
            hold(release);
            return DistanceProbe.rankCandidates(observer, points);
        });
    }

    private static void hold(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Stalled worker");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void expect(ShadowVerifier v, String expected) throws InterruptedException {
        await(v::done);
        if (!v.summary().equals(expected)) throw new AssertionError(v.summary());
    }

    private static void await(BooleanSupplier ready) throws InterruptedException {
        long start = System.nanoTime();
        while (!ready.getAsBoolean()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) throw new AssertionError("Timeout");
            Thread.sleep(1);
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
