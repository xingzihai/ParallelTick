package dev.paralleltick.core.navigation;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import dev.paralleltick.core.navigation.FlatRoutes.Profile;
import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.FlatRoutes.Workspace;
import dev.paralleltick.core.navigation.RoutePredictions.Batch;
import dev.paralleltick.core.navigation.RoutePredictions.Verdict;

public final class RoutePredictionsTest {
    private static final Profile PROFILE = new Profile(.9f, .9f, .6f, 512, 0,
            false, false, true, false, FlatRoutes.MAX_NODES);
    private static final int SIZE = 16;

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Invalid route or stale prediction");
    }

    private static Surface grid(byte[] cells) {
        return new Surface(13, -48, 100, 32, SIZE, SIZE, cells);
    }

    private static void finish(Batch b) throws InterruptedException {
        check(b != null);
        long begin = System.nanoTime();
        while (!b.finished()) {
            if (System.nanoTime() - begin > TimeUnit.SECONDS.toNanos(10)) throw new AssertionError("Timeout");
            Thread.sleep(1);
        }
    }

    // Four-way flooding has the same reachability as eight-way walking with no corner cutting.
    private static boolean flood(byte[] cells, int from, int target) {
        boolean[] visited = new boolean[cells.length];
        int[] queue = new int[cells.length];
        int i = 0, n = 0;
        queue[n++] = from;
        visited[from] = true;
        int[] offsets = {-1, 1, -SIZE, SIZE};
        while (i < n) {
            int at = queue[i++];
            if (at == target) return true;
            for (int step : offsets) {
                int to = at + step;
                if (to < 0 || to >= cells.length || Math.abs(to % SIZE - at % SIZE) > 1) continue;
                if (!visited[to] && cells[to] != 0) {
                    queue[n++] = to;
                    visited[to] = true;
                }
            }
        }
        return false;
    }

    private static void verify(Surface grid, byte[] cells, Query q, int[] path) {
        check((path.length != 0) == flood(cells, q.start(), q.target()));
        if (path.length == 0) return;
        check(path[0] == q.start() && path[path.length-1] == q.target());
        boolean[] seen = new boolean[cells.length];
        for (int i = 0; i < path.length; i++) {
            int p = path[i];
            check(grid.open(p) && !seen[p]);
            seen[p] = true;
            if (i != 0) {
                int a = path[i-1];
                check(Math.abs(a % SIZE - p % SIZE) <= 1 && Math.abs(a / SIZE - p / SIZE) <= 1);
                check(grid.open(a / SIZE * SIZE + p % SIZE) && grid.open(p / SIZE * SIZE + a % SIZE));
            }
        }
    }

    private static void batches() throws InterruptedException {
        var rng = new Random(4321);
        Workspace local = new Workspace();
        for (int count : new int[]{1,2,4,8}) {
            try (var pool = new RoutePredictions(count)) {
                for (int round = 0; round < 16; round++) {
                    byte[] input = new byte[SIZE * SIZE];
                    for (int i = 0; i < input.length; i++) input[i] = (byte) (rng.nextInt(3) == 0 ? 0 : 1);
                    Query[] jobs = new Query[32];
                    for (int j = 0; j < jobs.length; j++) {
                        int from = rng.nextInt(input.length), to = rng.nextInt(input.length);
                        input[from] = input[to] = 1;
                        jobs[j] = new Query(45, j, from, to, PROFILE);
                    }
                    var map = grid(input);
                    var submitted = jobs.clone();
                    var b = pool.submit(round, 1, map, submitted);
                    Arrays.fill(submitted, null);
                    int[][] serial = new int[jobs.length][];
                    for (int j = 0; j < jobs.length; j++) {
                        serial[j] = local.plan(map, jobs[j]);
                        verify(map, input, jobs[j], serial[j]);
                    }
                    finish(b);
                    check(b.contributors() == count);
                    for (int j = 0; j < jobs.length; j++) {
                        Verdict expected = serial[j].length > 0 ? Verdict.MATCH : Verdict.NO_ROUTE;
                        check(b.compare(round+1, map, j, jobs[j], serial[j]) == expected);
                    }
                }
            }
        }
    }

    private static void invalidation() throws InterruptedException {
        byte[] input = new byte[SIZE * SIZE];
        Arrays.fill(input, (byte) 1);
        int from = 131, to = 140, door = 136;
        input[door] = 0;
        var map = grid(input);
        check(map.cell(-45, 100, 40) == from && map.cell(-45, 101, 40) < 0);
        check(map.cell(Integer.MAX_VALUE, 100, 40) < 0);
        var key = new Query(5, 10, from, to, PROFILE);
        Workspace local = new Workspace();
        int[] reference = local.plan(map, key);
        check(reference.length > 0 && Arrays.stream(reference).noneMatch(p -> p == door));
        var pool = new RoutePredictions(2);
        int now = Integer.MAX_VALUE;
        Batch last;
        try (pool) {
            check(pool.submit(now, 0, map, new Query[0]) == null);
            check(pool.submit(now, 0, map, new Query[]{new Query(1, 2, from, door, PROFILE)}) == null);
            var b = pool.submit(now, 1, map, new Query[]{key});
            finish(b);
            input[door] = 1;
            check(!map.open(door));
            check(b.compare(now+1, map, 0, key, reference) == Verdict.MATCH);
            check(b.compare(now+2, map, 0, key, reference) == Verdict.STALE);
            check(b.compare(now-1, map, 0, key, reference) == Verdict.STALE);
            check(b.compare(now, grid(input), 0, key, reference) == Verdict.STALE);
            input[door] = 0;
            var other = new Surface(14, -48, 100, 32, SIZE, SIZE, input);
            check(b.compare(now, other, 0, key, reference) == Verdict.STALE);
            Profile changed = new Profile(.9f, .9f, .6f, 512, 0, true, false, true, false, 256);
            for (var mismatch : new Query[]{new Query(5, 10, from, to+1, PROFILE),
                    new Query(5, 10, from, to, changed), new Query(5, 12, from, to, PROFILE),
                    new Query(5, 10, from+1, to, PROFILE)}) {
                check(b.compare(now, map, 0, mismatch, reference) == Verdict.STALE);
            }
            check(b.compare(now, map, 0, key, null) == Verdict.DIFFERENT);
            reference[1] = reference[0];
            check(b.compare(now, map, 0, key, reference) == Verdict.DIFFERENT);
            last = pool.submit(now, 1, map, new Query[]{key});
            check(last != null && b.length(now, map, 0, key) == 0);
        }
        check(last.compare(now, map, 0, key, reference) == Verdict.STALE);
        check(pool.submit(now, 1, map, new Query[]{key}) == null);
    }

    public static void main(String[] args) throws InterruptedException {
        batches();
        invalidation();
        System.out.println("RoutePredictionsTest passed (2048 paths, 1/2/4/8 workers, epoch and input changes)");
    }
}
