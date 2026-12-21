package dev.paralleltick.core.live;

import dev.paralleltick.core.collision.OverlapBatch;
import dev.paralleltick.core.collision.OverlapBatch.Box;
import dev.paralleltick.core.live.WorkBudget.Survey;
import dev.paralleltick.core.navigation.FlatRoutes;
import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.RoutePredictions;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Deterministic admission checks and small end-to-end numerical batches. */
public final class WorkBudgetTest {
    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Incorrect work budget or result");
    }

    private static long count(WorkBudget budget, String name) {
        var match = Pattern.compile("\\bbudget" + name + "=(\\d+)\\b").matcher(budget.stats());
        check(match.find());
        return Long.parseLong(match.group(1));
    }

    private static void gates() {
        var off = new WorkBudget(0);
        check(!off.ready(1, false));
        check(off.boxLanes(1, 1, 1, 1) == 0 && off.routeLanes(1, 1, 8) == 0);
        check(off.orderLanes(1, 1, 512, 64, false) == 0);
        var b = new WorkBudget(8);
        check(!b.ready(0, false) && !b.ready(1, true) && b.ready(1, false));
        check(count(b, "Pressure") == 1 && count(b, "Yield") == 1);
        check(b.orderLanes(0, 8, 128, 7, false) == 0 && b.orderLanes(0, 8, 127, 8, false) == 0);
        check(b.orderLanes(0, 8, 128, 8, false) == 2 && b.orderLanes(0, 8, 384, 8, false) == 4);
        check(b.orderLanes(0, 8, 256, 24, false) == 8 && b.orderLanes(0, 8, 512, 64, true) == 2);
        check(b.orderLanes(0, 1, 512, 64, false) == 1);
        check(b.boxLanes(0, 8, 0, 64) == 0 && b.boxLanes(0, 8, 4097, 64) == 0);
        check(b.boxLanes(0, 8, 16, 64) == WorkBudget.DIRECT && count(b, "Light") == 1);
        check(b.boxLanes(0, 8, 17, 64) == WorkBudget.DIRECT && b.boxLanes(0, 8, 192, 64) == WorkBudget.DIRECT);
        check(b.boxLanes(0, 8, 193, 64) == 2 && b.boxLanes(0, 8, 64, 512) == 1);
        check(b.routeLanes(0, 8, 1) == 0 && b.routeLanes(0, 8, 3) == 1 && b.routeLanes(0, 8, 4) == 2);
        check(count(b, "Lanes") == 0);
        check(count(b, "Scale") == 2 && count(b, "Caution") == 1);
        b.valuedOrder(0, 1);
        check(b.routeLanes(1, 2, 8) == 1 && b.routeLanes(1, 1, 8) == 1);
        check(b.routeLanes(1, 8, 8) == 2 && count(b, "Reserve") == 1);
    }

    private static void feedback() {
        int now = Integer.MAX_VALUE - 9;
        var policy = new DispatchPolicy().group(256, 20);
        check(!policy.cautious());
        for (int i = 0; i < 3; i++) {
            check(policy.valuableCadence(16, 16) == 0);
            policy.timing(1000, 1200);
        }
        check(policy.valuableCadence(16, 9) == 0);
        check(policy.valuableCadence(16, 10) == 20);
        // With perfect adoption, ten times launch cost still backs off.
        var marginal = new DispatchPolicy().group(384, 1);
        for (int i=0;i<3;i++) marginal.timing(3_100,1_000);
        for (int tick=0;tick<3;tick++) marginal.finish(tick,31,31);
        check(marginal.probing() && marginal.allowance(5)==0 && marginal.allowance(6)==12);
        check(marginal.finish(6,12,12)==DispatchPolicy.Event.RESUME);
        var b = new WorkBudget(2);
        b.valuedOrder(now, policy.valuableCadence(16, 10));
        check(b.routeLanes(now + 1, 2, 8) == 2);
        check(b.routeLanes(now + 20, 2, 8) == 1);
        check(b.boxLanes(now + 40, 2, 256, 64) == 1);
        check(b.routeLanes(now + 60, 2, 8) == 2 && count(b, "Reserve") == 2);
        check(new WorkBudget(2).routeLanes(now + 20, 2, 8) == 2);
        policy.finish(now, 16, 1);
        check(policy.cautious());
        policy.finish(now + 20, 16, 16);
        check(!policy.cautious());

        for (var type : Survey.values()) {
            for (int i = 0; i < 3; i++) {
                int tick = 100 + 20 * i;
                int boxes = b.boxLanes(tick, 2, 256, 64), routes = b.routeLanes(tick, 2, 8);
                check((type == Survey.BOXES ? boxes : routes) == (i == 2 ? 1 : 2));
                check((type == Survey.BOXES ? routes : boxes) == 2);
                b.surveyed(type, tick, i == 2 ? 1 : 2);
                b.resolved(type, i == 2);
            }
            check(b.boxLanes(200, 2, 256, 64) == 2 && b.routeLanes(200, 2, 8) == 2);
        }
        check(count(b, "Discard") == 4 && count(b, "Backoff") == 2 && count(b, "Probe") == 2);
    }

    private static void capacity() {
        for (int workers = 1; workers <= 16; workers++) {
            for (int idle = 1; idle <= workers; idle++) {
                for (boolean orderFirst : new boolean[]{false, true}) {
                    var b = new WorkBudget(workers);
                    int now = Integer.MAX_VALUE;
                    int first = orderFirst ? b.orderLanes(now, idle, 512, 64, false)
                            : b.boxLanes(now, idle, 512, 64);
                    check(first > 0 && first <= idle);
                    if (orderFirst) b.ordered(now, first);
                    else b.surveyed(Survey.BOXES, now, first);
                    // Simulate all workers becoming free again within the same tick.
                    int next = orderFirst ? b.routeLanes(now, workers, 8)
                            : b.orderLanes(now, workers, 512, 64, false);
                    check(next > 0 && next <= workers && next + first <= workers + 1);
                    if (orderFirst) b.surveyed(Survey.ROUTES, now, next);
                    else b.ordered(now, next);
                    check(count(b, "Lanes") == first + next && count(b, "Order") == 1);
                    check(b.orderLanes(now + 1, workers, 512, 64, false) == workers);
                }
            }
        }
    }

    // Only the test harness polls. There is no result wait on a live path.
    private static void drain(SharedWorkers workers) throws InterruptedException {
        long start = System.nanoTime();
        while (workers.availableBackground() != workers.size()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5)) throw new AssertionError("Pool timeout");
            Thread.sleep(1);
        }
    }

    private static void batches() throws InterruptedException {
        try (var workers = new SharedWorkers(2); var order = new PredictionPool(workers);
             var boxes = new OverlapBatch(workers); var routes = new RoutePredictions(workers)) {
            var b = new WorkBudget(workers.size());
            b.valuedOrder(0, 1);
            Box[] bodies = new Box[193], probes = new Box[64];
            Arrays.fill(bodies, new Box(0, 0, 0, 1, 1, 1));
            Arrays.fill(probes, new Box(0, 0, 0, 1, 1, 1));
            int limit = b.boxLanes(1, workers.availableBackground(), bodies.length, probes.length);
            check(limit == 1 && boxes.submitIndexed(bodies, probes, 1, 0) == null);
            var ticket = boxes.submitIndexed(bodies, probes, 1, limit);
            check(ticket != null);
            b.surveyed(Survey.BOXES, 1, limit);
            drain(workers);
            var hits = boxes.take(ticket, bodies, probes, 1);
            check(hits != null && hits.contributors() == 1);
            for (int i = 0; i < probes.length; i++) check(hits.row(i).cardinality() == bodies.length);
            b.resolved(Survey.BOXES, true);

            var map = new FlatRoutes.Surface(1, 0, 1, 0, 2, 2, new byte[]{1, 1, 1, 1});
            var profile = new FlatRoutes.Profile(.9f, .9f, .6f, 48, 0, false, false, true, false, 256);
            Query[] jobs = new Query[8];
            Arrays.fill(jobs, new Query(1, 1, 0, 3, profile));
            check(routes.submit(2, 1, map, jobs, 0) == null);
            for (int tick = 2; tick <= 3; tick++) {
                limit = b.routeLanes(tick, workers.availableBackground(), jobs.length);
                check(limit == tick - 1);
                var batch = routes.submit(tick, 1, map, jobs, limit);
                check(batch != null);
                b.surveyed(Survey.ROUTES, tick, limit);
                drain(workers);
                check(batch.contributors() == limit);
                for (int i = 0; i < jobs.length; i++) check(batch.length(tick, map, i, jobs[i]) == 2);
                b.resolved(Survey.ROUTES, true);
            }

            var frame = new PredictionPool.Frame(129);
            frame.add(129, 0, 0, 0);
            int[] ids = new int[128];
            for (int i = 0; i < ids.length; i++) frame.add(ids[i] = i + 1, 128 - i, 0, 0);
            var layout = new PredictionPool.Layout(ids, ids.length);
            var orders = new PredictionPool.Job[8];
            Arrays.setAll(orders, i -> new PredictionPool.Job(129, layout));
            limit = b.orderLanes(3, workers.availableBackground(), ids.length, orders.length, false);
            check(limit == 1 && !order.submit(frame, orders, orders.length, 0));
            check(order.submit(frame, orders, orders.length, limit));
            b.ordered(3, limit);
            drain(workers);
            for (var job : orders) {
                check(job.workerId() == orders[0].workerId());
                for (int i = 0; i < ids.length; i++) check(job.poll().index(i) == 127 - i);
            }
            check(count(b, "Lanes") == 5 && count(b, "Limit") == 3 && workers.backgroundLanes() == 4);
        }
    }

    public static void main(String[] args) throws InterruptedException {
        gates();
        feedback();
        capacity();
        batches();
        System.out.println("WorkBudgetTest passed (272 mixed admissions, 4 numerical batches, wrap, feedback, veto)");
    }
}
