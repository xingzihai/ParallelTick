package dev.paralleltick.core.collision;

import dev.paralleltick.core.collision.OverlapBatch.Box;
import dev.paralleltick.core.collision.OverlapBatch.Ticket;
import dev.paralleltick.core.live.SharedWorkers;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

public final class OverlapIndexTest {
    private static final Box CENTER = new Box(-1, -1, -1, 1, 1, 1);
    private static final Box TOUCH = new Box(1, -1, -1, 3, 1, 1);
    private static final Box CROSS = new Box(Math.nextDown(1.0), -1, -1, 3, 1, 1);
    private static int verified;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Index invariant");
    }

    private static void await(Ticket ticket) {
        long start = System.nanoTime();
        while (!ticket.ready()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) throw new AssertionError("Deadline");
            LockSupport.parkNanos(10_000);
        }
    }

    private static Box random(Random r) {
        double x = r.nextInt(96) - 48, y = r.nextInt(8) - 4, z = r.nextInt(96) - 48;
        return new Box(x, y, z, x + r.nextInt(16), y + r.nextInt(4), z + r.nextInt(16));
    }

    private static Box[] random(Random r, int n) {
        Box[] a = new Box[n];
        Arrays.setAll(a, i -> random(r));
        return a;
    }

    private static int verify(OverlapBatch work, Box[] bodies, Box[] queries) {
        Ticket t = work.submitIndexed(bodies, queries, Integer.MAX_VALUE);
        check(t != null && work.submitIndexed(bodies, queries, 0) == null);
        await(t);
        var hits = work.take(t, bodies.clone(), queries.clone(), Integer.MIN_VALUE);
        check(hits != null && hits.size() == queries.length);
        check(work.take(t, bodies, queries, Integer.MIN_VALUE) == null);
        for (int i = 0; i < queries.length; i++) {
            Box q = queries[i];
            int from = 0;
            for (int j = 0; j < bodies.length; j++) {
                Box b = bodies[j];
                if (q.x0() < b.x1() && q.x1() > b.x0() && q.y0() < b.y1() && q.y1() > b.y0()
                        && q.z0() < b.z1() && q.z1() > b.z0()) {
                    check(hits.next(i, from) == j);
                    from = j + 1;
                }
            }
            check(hits.next(i, from) == -1);
            hits.row(i).flip(0, bodies.length); // Must not mutate the retained index.
            verified++;
        }
        return t.reusedBodies();
    }

    private static void shift(Random r) {
        try (var work = new OverlapBatch(2)) {
            Box[] base = random(r, 2048), q = random(r, 67);
            check(verify(work, base, q) == 0);
            for (int delta : new int[]{1, 2, 63, 64, 65, 127, 128, 129}) {
                for (int offset : new int[]{0, 1, 63, 64, 1023, 2048}) {
                    Box[] grown = random(r, base.length + delta);
                    System.arraycopy(base, 0, grown, 0, offset);
                    System.arraycopy(base, offset, grown, offset + delta, base.length - offset);
                    check(verify(work, grown, q) > 0);
                    check(verify(work, base, q) == base.length);
                }
            }
        }
    }

    private static void rejection(Random r) {
        try (var work = new OverlapBatch(2)) {
            Box[] b = random(r, 257), q = random(r, 65);
            check(verify(work, b, q) == 0);
            check(verify(work, b, q) == b.length);
            for (int i = 0; i < 4; i++) {
                Box[] other = random(r, 257);
                Ticket t = work.submitIndexed(other, q, 1);
                await(t);
                if (i == 0) work.discard(t);
                if (i == 1) other[0] = CENTER;
                check(work.take(t, other, i == 2 ? random(r, 65) : q, i == 3 ? 3 : 1) == null);
                check(verify(work, b, q) == b.length);
            }
            q[64] = CENTER;
            check(verify(work, b, q) == 0);
            check(verify(work, b, q) == b.length);
            check(verify(work, random(r, b.length), q) == 0);
        }
    }

    private static void waitForPool(SharedWorkers workers) {
        long start = System.nanoTime();
        while (workers.availableBackground() != workers.size()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) throw new AssertionError("Worker release");
            LockSupport.parkNanos(10_000);
        }
    }

    private static void shared() {
        Random r = new Random(12);
        try (var workers = new SharedWorkers(2); var work = new OverlapBatch(workers)) {
            Box[] b = random(r, 1024), q = random(r, 65);
            check(verify(work, b, q) == 0);
            waitForPool(workers);
            for (int busy : new int[]{2, 1}) {
                var release = new CountDownLatch(1);
                try {
                    check(workers.submitBackground(busy, ignored -> {
                        try { release.await(); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }));
                    if (busy == 2) {
                        check(work.submitIndexed(b, q, 0) == null);
                    } else {
                        // An insertion and an unrelated move as the active lane count drops.
                        Box[] expanded = new Box[b.length + 1];
                        System.arraycopy(b, 0, expanded, 0, 63);
                        expanded[63] = CROSS;
                        System.arraycopy(b, 63, expanded, 64, b.length - 63);
                        expanded[600] = TOUCH;
                        check(verify(work, expanded, q) == b.length - 1);
                    }
                } finally {
                    release.countDown();
                }
                waitForPool(workers);
            }
            check(verify(work, b, q) == b.length - 1);
        }
    }

    private static void edges() {
        try (var work = new OverlapBatch(1)) {
            Box[] b = new Box[65], q = new Box[65];
            Arrays.fill(b, CENTER);
            Arrays.fill(q, TOUCH);
            q[0] = CROSS;
            q[63] = new Box(-0.0, 0, 0, 0, 0, 0);
            q[64] = CENTER;
            verify(work, b, q);
            b[64] = TOUCH;
            check(verify(work, b, q) == 64);
            b[64] = CROSS;
            b[0] = new Box(-0.0, -0.0, -0.0, 0, 0, 0);
            check(verify(work, b, q) == 63);
            Arrays.fill(q, new Box(-Double.MAX_VALUE, -1, -1, Double.MAX_VALUE, 1, 1));
            verify(work, b, q);
            b[1] = TOUCH;
            check(verify(work, b, q) == 64);
            Arrays.fill(q, new Box(0, 0, 0, Double.MIN_VALUE, Double.MIN_VALUE, Double.MIN_VALUE));
            verify(work, b, q);
            b[2] = TOUCH;
            check(verify(work, b, q) == 64);
            Arrays.fill(q, CENTER);
            Arrays.fill(b, CENTER);
            verify(work, b, q);
            // Dense candidate budget exceeded after some writes. The fallback
            // must also overwrite those words, without retaining old hit bits.
            Arrays.fill(b, 0, 8, TOUCH);
            check(verify(work, b, q) == 0);
        }
    }

    public static void main(String[] args) {
        Random r = new Random(12_47_04_10L);
        shift(r);
        rejection(r);
        edges();
        shared();
        for (int lanes : new int[]{1, 2, 4, 8}) {
            try (var work = new OverlapBatch(lanes)) {
                for (int size : new int[]{1, 63, 64, 65, 127, 128, 129, 259, 511, 2049, 4096}) {
                    Box[] b = random(r, size), q = random(r, size == 4096 ? 512 : 69);
                    verify(work, b, q);
                    check(verify(work, b, q) == size);
                    for (int k = 0; k < 6; k++) {
                        for (int j = 0; j < 1 + size / 32; j++) b[r.nextInt(size)] = random(r);
                        Box tmp = b[0];
                        b[0] = b[size - 1]; b[size - 1] = tmp;
                        verify(work, b, q);
                    }
                }
            }
        }
        System.out.println("OverlapIndexTest passed (queries=" + verified + ", 1/2/4/8 workers)");
    }
}
