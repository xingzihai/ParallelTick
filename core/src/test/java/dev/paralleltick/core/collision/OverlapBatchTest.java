package dev.paralleltick.core.collision;

import dev.paralleltick.core.collision.OverlapBatch.Box;
import dev.paralleltick.core.collision.OverlapBatch.Ticket;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

public final class OverlapBatchTest {
    private static final Box ORIGIN = new Box(-1, -1, -1, 1, 1, 1);

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Ordered collision check");
    }

    private static void await(Ticket ticket) {
        long start = System.nanoTime();
        while (!ticket.ready()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) throw new AssertionError("Deadline");
            LockSupport.parkNanos(10_000);
        }
    }

    private static Box random(Random random) {
        int x = random.nextInt(48) - 16, y = random.nextInt(8), z = random.nextInt(48) - 16;
        return new Box(x, y, z, x + random.nextInt(16), y + random.nextInt(4), z + random.nextInt(16));
    }

    private static void compare(OverlapBatch work, int lanes, Box[] bodies, Box[] queries) {
        Ticket ticket = work.submit(bodies, queries, Integer.MAX_VALUE);
        check(ticket != null && work.submit(bodies, queries, 1) == null);
        await(ticket);
        var result = work.take(ticket, bodies.clone(), queries.clone(), Integer.MIN_VALUE);
        check(result != null && result.contributors() == Math.min(lanes, (bodies.length + 63) / 64));
        check(work.take(ticket, bodies, queries, Integer.MIN_VALUE) == null);
        check(result.size() == queries.length);
        for (int i = 0; i < queries.length; i++) {
            BitSet reference = new BitSet();
            int next = 0;
            for (int j = 0; j < bodies.length; j++) {
                Box a = bodies[j], b = queries[i];
                if (a.x0() < b.x1() && a.x1() > b.x0() && a.y0() < b.y1() && a.y1() > b.y0()
                        && a.z0() < b.z1() && a.z1() > b.z0()) {
                    check(result.next(i, next) == j);
                    next = j + 1;
                    reference.set(j);
                }
            }
            check(result.next(i, next) == -1);
            result.row(i).flip(0, bodies.length);
            check(result.row(i).equals(reference));
        }
    }

    private static void reject() {
        var work = new OverlapBatch(1);
        Box touch = new Box(1, -1, -1, 3, 1, 1);
        Box[] bodies = {ORIGIN, touch}, queries = {ORIGIN};
        check(work.submit(new Box[4097], queries, 1) == null);
        check(work.submit(bodies, new Box[513], 1) == null);
        check(work.submit(bodies, new Box[0], 1) == null);
        Ticket t = work.submit(bodies, queries, 6);
        await(t);
        check(work.take(t, bodies, queries, 8) == null);
        t = work.submit(bodies, queries, 6);
        bodies[0] = touch;
        await(t);
        check(work.take(t, bodies, queries, 6) == null);
        t = work.submit(bodies, queries, 6);
        queries[0] = touch;
        await(t);
        check(work.take(t, bodies, queries, 7) == null);
        Ticket stale = work.submit(bodies, queries, 6);
        await(stale);
        work.discard(stale);
        t = work.submit(bodies, queries, 7);
        check(work.take(stale, bodies, queries, 7) == null);
        await(t);
        check(work.take(t, bodies, queries, 7) != null);
        t = work.submit(bodies, queries, 7);
        work.close();
        work.close();
        check(work.submit(bodies, queries, 7) == null && work.take(t, bodies, queries, 7) == null);
        for (double x : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1}) {
            try {
                new Box(0, 0, 0, x, 1, 1);
                throw new AssertionError("Invalid coordinate");
            } catch (IllegalArgumentException expected) {
                // Non-finite or reversed.
            }
        }
    }

    public static void main(String[] args) {
        Random r = new Random(47_04_10L);
        int tested = 0;
        for (int count : new int[]{1, 2, 4, 8}) {
            try (OverlapBatch work = new OverlapBatch(count)) {
                for (int size : new int[]{1, 63, 64, 65, 127, 128, 129, 255, 257, 511, 2048, 4096}) {
                    Box[] bodies = new Box[size], queries = new Box[65];
                    Arrays.setAll(bodies, i -> random(r));
                    Arrays.setAll(queries, i -> random(r));
                    compare(work, count, bodies, queries);
                    double huge = Double.MAX_VALUE;
                    bodies[0] = new Box(-huge, 0, 0, huge, 5, 5);
                    queries[1] = new Box(0, -huge, -huge, 0, huge, huge);
                    compare(work, count, bodies, queries);
                    Arrays.fill(bodies, ORIGIN);
                    queries[0] = new Box(1, -1, -1, 3, 1, 1);
                    queries[1] = new Box(Math.nextDown(1.0), -1, -1, 3, 1, 1);
                    queries[2] = new Box(-0.0, -1, -1, 0.0, 1, 1);
                    queries[3] = ORIGIN;
                    compare(work, count, bodies, queries);
                    tested += queries.length * 3;
                }
            }
        }
        reject();
        System.out.println("OverlapBatchTest passed (queries=" + tested + ", 1/2/4/8 workers)");
    }
}
