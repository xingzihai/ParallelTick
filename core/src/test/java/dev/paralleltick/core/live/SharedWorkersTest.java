package dev.paralleltick.core.live;

import dev.paralleltick.core.collision.OverlapBatch;
import dev.paralleltick.core.collision.OverlapBatch.Box;
import dev.paralleltick.core.navigation.FlatRoutes.Profile;
import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.RoutePredictions;
import dev.paralleltick.core.probe.DistanceProbe;
import dev.paralleltick.core.probe.Point;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class SharedWorkersTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Worker admission, ownership or result");
    }

    private static void until(BooleanSupplier predicate) throws InterruptedException {
        long start = System.nanoTime();
        while (!predicate.getAsBoolean()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) throw new AssertionError("Timeout");
            Thread.sleep(1);
        }
    }

    private static PredictionPool.Job order(PredictionPool sort) {
        var f = new PredictionPool.Frame(3);
        f.add(1, 0, 0, 0);
        f.add(2, 2, 0, 0);
        f.add(3, 1, 0, 0);
        var job = new PredictionPool.Job(1, new PredictionPool.Layout(new int[]{2, 3}, 2));
        return sort.submit(f, new PredictionPool.Job[]{job}, 1) ? job : null;
    }

    private static void priority(int n) throws InterruptedException {
        var entered = new CountDownLatch(n);
        var release = new CountDownLatch(1);
        Set<Thread> threads = ConcurrentHashMap.newKeySet();
        AtomicBoolean failed = new AtomicBoolean();
        try (var workers = new SharedWorkers(n); var sort = new PredictionPool(workers)) {
            check(workers.activeWorkers() == 0);
            check(workers.submitBackground(n, i -> {
                threads.add(Thread.currentThread());
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) failed.set(true);
                } catch (InterruptedException interrupted) {
                    failed.set(true);
                }
            }));
            check(entered.await(5, TimeUnit.SECONDS));
            check(threads.size() == n && workers.activeWorkers() == n && !threads.contains(Thread.currentThread()));
            for (Thread thread : threads)
                check(thread.isDaemon() && thread.getName().startsWith("ParallelTick-order-"));
            check(workers.availableBackground() == 0);
            check(!workers.submitBackground(1, i -> failed.set(true)));
            var queued = order(sort);
            check(queued != null && queued.poll() == null);
            for (int i = 1; i < n; i++) check(order(sort) != null);
            check(order(sort) == null);
            release.countDown();
            until(() -> workers.availableBackground() == n);
            check(!failed.get() && queued.poll() != null && sort.completed() == n);
            check(threads.stream().anyMatch(t -> t.getId() == queued.workerId()));
        } finally {
            release.countDown();
        }
        until(() -> threads.stream().noneMatch(Thread::isAlive));
    }

    private static void shared() throws InterruptedException {
        var workers = new SharedWorkers(1);
        try (workers) {
            var box = new Box[]{new Box(0, 0, 0, 1, 1, 1)};
            try (var batch = new OverlapBatch(workers)) {
                var t = batch.submit(box, box, 1);
                check(t != null);
                until(() -> workers.availableBackground() == 1);
                check(batch.take(t, box, box, 1).next(0, 0) == 0);
            }
            try (var routes = new RoutePredictions(workers)) {
                var surface = new Surface(1, 0, 1, 0, 2, 2, new byte[]{1, 1, 1, 1});
                var profile = new Profile(.9f, .9f, .6f, 48, 0, false, false, true, false, 256);
                var key = new Query(1, 1, 0, 3, profile);
                var batch = routes.submit(1, 1, surface, new Query[]{key});
                check(batch != null);
                until(() -> workers.availableBackground() == 1);
                check(batch.length(1, surface, 0, key) > 0);
            }
            try (var probe = new DistanceProbe(workers)) {
                check(probe.submit(List.of(new Point(1, 0, 0), new Point(2, 1, 0))));
                until(() -> workers.availableBackground() == 1);
                check(probe.status().startsWith("ok n=2 mismatches=0"));
            }
            check(workers.backgroundLanes() == 3 && workers.activeWorkers() == 1);
            try (var sort = new PredictionPool(workers)) {
                var job = order(sort);
                check(job != null);
                until(() -> job.poll() != null && workers.availableBackground() == 1);
            }
            check(workers.submitBackground(1, i -> {}));
        }
        workers.close();
        check(!workers.submitBackground(1, i -> {}));
        until(() -> workers.activeWorkers() == 0);
    }

    public static void main(String[] args) throws InterruptedException {
        priority(1);
        priority(9);
        shared();
        System.out.println("SharedWorkersTest passed (priority, 1/9 workers, 4 shared clients, shutdown)");
    }
}
