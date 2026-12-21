package dev.paralleltick.gametest;

import dev.paralleltick.core.collision.OverlapBatch;
import dev.paralleltick.core.collision.OverlapBatch.Box;
import dev.paralleltick.gametest.BoxBatch.Input;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Numeric latency only. Polling is confined to this harness, never a game tick. */
public final class OverlapBench {
    private static final String[] MODES = {"direct", "alpha7", "alpha8"};
    private static final int[][] ORDER = {{0,1,2},{1,2,0},{2,0,1},{0,2,1},{2,1,0},{1,0,2}};
    private final ExecutorService first = Executors.newSingleThreadExecutor();
    private final ExecutorService second = Executors.newSingleThreadExecutor();
    private final OverlapBatch pool = new OverlapBatch(2);

    private static Box[] boxes(Random random, int count, double side, boolean overlap) {
        Box[] out = new Box[count];
        for (int i = 0; i < count; i++) {
            double x = overlap ? 8 : 14 * random.nextDouble(), z = overlap ? 8 : 14 * random.nextDouble();
            out[i] = new Box(x, 0, z, x + side, 2, z + side);
        }
        return out;
    }

    private static List<BoxBatch.Box> legacy(Box[] source) {
        return Arrays.stream(source).map(b -> new BoxBatch.Box(b.x0(), b.y0(), b.z0(),
                b.x1(), b.y1(), b.z1())).toList();
    }

    private static Box[] copy(Box[] source) {
        Box[] out = new Box[source.length];
        for (int i = 0; i < source.length; i++) {
            Box b = source[i];
            out[i] = new Box(b.x0(), b.y0(), b.z0(), b.x1(), b.y1(), b.z1());
        }
        return out;
    }

    private BitSet[] measure(int mode, Box[] bodies, Box[] queries, Input legacy) {
        if (mode == 0) return BoxBatch.serial(legacy);
        if (mode == 1) {
            Input frame = new Input(legacy(bodies), legacy(queries));
            var t = BoxBatch.submit(frame, first, second);
            while (!t.isDone()) Thread.onSpinWait();
            if (!frame.equals(legacy)) throw new AssertionError("Legacy snapshot");
            return t.getNow(null);
        }
        var ticket = pool.submit(copy(bodies), copy(queries), 0);
        if (ticket == null) throw new AssertionError("Busy lane");
        while (!ticket.ready()) Thread.onSpinWait();
        var hits = pool.take(ticket, bodies, queries, 0);
        if (hits == null || hits.contributors() != 2) throw new AssertionError("Missing result");
        BitSet[] out = new BitSet[queries.length];
        for (int i = 0; i < queries.length; i++) out[i] = hits.row(i);
        return out;
    }

    private static double quantile(long[] values, int p) {
        return values[(values.length * p + 99) / 100 - 1] / 1000.0;
    }

    private void run(int n, int m, boolean overlap, int warm, int count, PrintWriter raw) {
        Random random = new Random(20261220);
        Box[] bodies = boxes(random, n, .5, overlap), queries = boxes(random, m, 1.5, overlap);
        Input legacy = new Input(legacy(bodies), legacy(queries));
        BitSet[] reference = BoxBatch.serial(legacy);
        long[][] times = new long[3][count];
        for (int i = -warm; i < count; i++) {
            for (int mode : ORDER[(i + warm) % ORDER.length]) {
                long start = System.nanoTime();
                BitSet[] answer = measure(mode, bodies, queries, legacy);
                long elapsed = System.nanoTime() - start;
                if (!Arrays.equals(reference, answer)) throw new AssertionError("Result changed");
                if (i >= 0) times[mode][i] = elapsed;
            }
        }
        for (int i = 0; i < MODES.length; i++) {
            long[] values = times[i];
            if (raw != null) for (int j = 0; j < count; j++) {
                raw.println(n + "," + m + "," + overlap + "," + MODES[i] + "," + j + "," + values[j]);
            }
            Arrays.sort(values);
            System.out.printf(Locale.ROOT, "%d,%d,%s,%s,%d,%.3f,%.3f,%.3f%n", n, m, overlap,
                    MODES[i], count, quantile(values, 50), quantile(values, 95), quantile(values, 99));
        }
    }

    public static void main(String[] args) throws Exception {
        int warm = Integer.getInteger("overlap.warm", 72);
        int count = Integer.getInteger("overlap.samples", 240);
        if (warm < 0 || count < 1 || count % 6 != 0 || warm % 6 != 0) throw new IllegalArgumentException();
        OverlapBench bench = new OverlapBench();
        System.out.println("bodies,queries,overlap,mode,samples,p50_us,p95_us,p99_us");
        try (PrintWriter raw = args.length == 0 ? null : new PrintWriter(
                Files.newBufferedWriter(Path.of(args[0]), StandardOpenOption.CREATE_NEW))) {
            if (raw != null) raw.println("bodies,queries,overlap,mode,round,ns");
            bench.run(128, 16, false, warm, count, raw);
            bench.run(256, 128, false, warm, count, raw);
            bench.run(512, 128, false, warm, count, raw);
            bench.run(2048, 256, false, warm, count, raw);
            bench.run(512, 128, true, warm, count, raw);
            bench.run(128, 16, true, warm, count, raw);
            if (raw != null && raw.checkError()) throw new java.io.IOException("Writing samples");
        } finally {
            bench.pool.close();
            bench.first.shutdownNow();
            bench.second.shutdownNow();
        }
    }
}
