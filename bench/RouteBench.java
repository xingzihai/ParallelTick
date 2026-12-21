package dev.paralleltick.bench;

import dev.paralleltick.core.navigation.FlatRoutes;
import dev.paralleltick.core.navigation.FlatRoutes.Profile;
import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.FlatRoutes.Workspace;
import dev.paralleltick.core.navigation.RoutePredictions;
import dev.paralleltick.core.navigation.RoutePredictions.Verdict;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/** Synthetic flat-grid service times. Only this offline harness spins to measure completion. */
public final class RouteBench {
    private static final int WARM = 48, ROUNDS = 120;
    private static final String[] MODES = {"serial", "worker1", "worker2"};
    private static final int[][] ORDER = {{0,1,2},{1,2,0},{2,0,1},{0,2,1},{2,1,0},{1,0,2}};
    private static final Profile PROFILE = new Profile(.9f, .9f, .6f, 8192, 0,
            false, false, true, false, FlatRoutes.MAX_NODES);
    private final Workspace local = new Workspace();
    private final RoutePredictions[] pools = {null, new RoutePredictions(1), new RoutePredictions(2)};

    private record Fixture(int side, byte[] cells, Query[] jobs, int[][] answers, int nodes) {
        Surface capture() { return new Surface(13, 0, 80, 0, side, side, cells); }
    }

    private static Fixture fixture(int side, int count, boolean detour) {
        byte[] cells = new byte[side*side];
        Arrays.fill(cells, (byte) 1);
        if (detour) {
            for (int x = 4; x < side - 2; x += 8) {
                int gap = ((x / 8) & 1) == 0 ? 1 : side - 2;
                for (int z = 0; z < side; z++) if (z != gap) cells[z*side+x] = 0;
            }
        }

        var rng = new Random(20261221);
        var check = new Workspace();
        Surface map = new Surface(13, 0, 80, 0, side, side, cells);
        Query[] jobs = new Query[count];
        int[][] answers = new int[count][];
        int nodes = 0;
        for (int i = 0; i < count; i++) {
            int start = rng.nextInt(side)*side+rng.nextInt(3);
            int target = rng.nextInt(side)*side+side-1-rng.nextInt(3);
            jobs[i] = new Query(0, i, start, target, PROFILE);
            answers[i] = check.plan(map, jobs[i]);
            if (answers[i].length == 0) throw new AssertionError("Unreachable target");
            nodes += answers[i].length;
        }
        return new Fixture(side, cells, jobs, answers, nodes);
    }

    private record Sample(long capture, long submit, long search, long verify, long wall) {}

    private Sample measure(Fixture f, int mode, int tick) {
        long start = System.nanoTime();
        var map = f.capture();
        long prepared = System.nanoTime();
        if (mode == 0) {
            int[][] paths = new int[f.jobs.length][];
            for (int i = 0; i < f.jobs.length; i++) paths[i] = local.plan(map, f.jobs[i]);
            long searched = System.nanoTime();
            if (!Arrays.deepEquals(f.answers, paths)) throw new AssertionError("Changed route");
            long end = System.nanoTime();
            return new Sample(prepared-start, 0, searched-prepared, end-searched, end-start);
        }

        var batch = pools[mode].submit(tick, 1, map, f.jobs);
        long submitted = System.nanoTime();
        if (batch == null) throw new AssertionError("Lane busy");
        for (int polls = 0; !batch.finished(); polls++) {
            if ((polls & 16383) == 0 && System.nanoTime()-start > TimeUnit.SECONDS.toNanos(10))
                throw new AssertionError("Timed out");
            Thread.onSpinWait();
        }
        long searched = System.nanoTime();
        if (batch.contributors() != mode) throw new AssertionError("Missing lane");
        Surface current = f.capture();
        for (int i = 0; i < f.jobs.length; i++) {
            if (batch.compare(tick+1, current, i, f.jobs[i], f.answers[i]) != Verdict.MATCH)
                throw new AssertionError("Changed prediction");
        }
        long end = System.nanoTime();
        return new Sample(prepared-start, submitted-prepared, searched-submitted, end-searched, end-start);
    }

    private static double quantile(long[] values, int p) {
        return values[(values.length*p+99)/100-1] / 1000.0;
    }

    private void run(PrintWriter raw, int side, int count, boolean detour) {
        Fixture f = fixture(side, count, detour);
        Sample[][] results = new Sample[3][ROUNDS];
        for (int tick = 0; tick < WARM+ROUNDS; tick++) {
            for (int mode : ORDER[tick % ORDER.length]) {
                Sample s = measure(f, mode, tick);
                if (tick >= WARM) results[mode][tick-WARM] = s;
            }
        }
        for (int mode = 0; mode < 3; mode++) {
            String key = side+","+count+","+detour+","+MODES[mode]+",";
            long[] times = new long[ROUNDS];
            long prep = 0, submit = 0, verify = 0;
            for (int n = 0; n < ROUNDS; n++) {
                Sample s = results[mode][n];
                times[n] = s.wall;
                prep += s.capture;
                submit += s.submit;
                verify += s.verify;
                if (raw != null) raw.println(key+n+","+f.nodes+","+s.capture+","+s.submit+","+s.search+","+s.verify+","+s.wall);
            }
            Arrays.sort(times);
            System.out.printf(Locale.ROOT, "%s%d,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f%n",
                    key, ROUNDS, f.nodes, quantile(times, 50), quantile(times, 95), quantile(times, 99),
                    prep / (ROUNDS*1000.0), submit / (ROUNDS*1000.0), verify / (ROUNDS*1000.0));
        }
    }

    public static void main(String[] args) throws IOException {
        var bench = new RouteBench();
        System.out.println("side,queries,detour,mode,rounds,nodes,p50_us,p95_us,p99_us,capture_mean_us,submit_mean_us,verify_mean_us");
        try (var raw = args.length == 0 ? null : new PrintWriter(Files.newBufferedWriter(
                Path.of(args[0]), StandardOpenOption.CREATE_NEW))) {
            if (raw != null) raw.println("side,queries,detour,mode,round,nodes,capture_ns,submit_ns,search_ns,verify_ns,ns");
            bench.run(raw, 16, 2, false);
            bench.run(raw, 16, 8, false);
            bench.run(raw, 16, 8, true);
            bench.run(raw, 32, 32, true);
            bench.run(raw, 64, 32, false);
            bench.run(raw, 64, 32, true);
            if (raw != null && raw.checkError()) throw new IOException("Cannot write measurements");
        } finally {
            bench.pools[1].close();
            bench.pools[2].close();
        }
    }
}
