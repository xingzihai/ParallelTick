package dev.paralleltick.gametest;

import dev.paralleltick.gametest.BoxBatch.Box;
import dev.paralleltick.gametest.BoxBatch.Input;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

/** Numeric-only cost model. No Minecraft tick, Forge, spatial index or gameplay predicate. */
public final class BoxBench {
    private static final int WARM = 72, COUNT = 240;
    private static final String[] MODES = {"direct", "serial_copy", "two_workers"};
    private static final int[][] ORDER = {{0,1,2},{1,2,0},{2,0,1},{2,1,0},{1,0,2},{0,2,1}};
    private final ExecutorService a = Executors.newSingleThreadExecutor();
    private final ExecutorService b = Executors.newSingleThreadExecutor();

    private static List<Box> boxes(Random r, int count, double side, boolean overlap) {
        return IntStream.range(0, count).mapToObj(i -> {
            double x = overlap ? 8 : 14*r.nextDouble(), z = overlap ? 8 : 14*r.nextDouble();
            return new Box(x, 0, z, x + side, 2, z + side);
        }).toList();
    }

    private static List<Box> copy(List<Box> boxes) {
        return boxes.stream().map(x -> new Box(x.x0(), x.y0(), x.z0(), x.x1(), x.y1(), x.z1())).toList();
    }

    private BitSet[] measure(Input source, int mode) {
        if (mode == 0) return BoxBatch.serial(source);
        var snapshot = new Input(copy(source.bodies()), copy(source.queries()));
        // Join is only for measuring end-to-end latency in this JDK benchmark.
        var hits = mode == 1 ? BoxBatch.serial(snapshot) : BoxBatch.submit(snapshot, a, b).join();
        if (!snapshot.equals(source)) throw new AssertionError("Snapshot drift");
        return hits;
    }

    private void run(int n, int q, boolean overlap) {
        Random r = new Random(20261220);
        Input source = new Input(boxes(r, n, 0.5, overlap), boxes(r, q, 1.5, overlap));
        BitSet[] reference = BoxBatch.serial(source);
        long[][] times = new long[3][COUNT];
        for (int k = -WARM; k < COUNT; ++k) {
            for (int mode : ORDER[(k + WARM) % ORDER.length]) {
                long t = System.nanoTime();
                BitSet[] answer = measure(source, mode);
                long elapsed = System.nanoTime() - t;
                if (!Arrays.equals(reference, answer)) throw new AssertionError("Ordered hits changed");
                if (k >= 0) times[mode][k] = elapsed;
            }
        }
        for (int i = 0; i < 3; i++) {
            long[] values = times[i];
            Arrays.sort(values);
            System.out.printf(Locale.ROOT,"%d,%d,%s,%s,%d,%.3f,%.3f,%.3f%n",
                    n,q,overlap,MODES[i],COUNT,quantile(values,50),quantile(values,95),quantile(values,99));
        }
    }

    private static double quantile(long[] values, int p) {
        return values[(p*values.length+99)/100 - 1]/1000.0;
    }

    public static void main(String[] args) {
        var bench = new BoxBench();
        System.out.println("bodies,queries,overlap,mode,samples,p50_us,p95_us,p99_us");
        try {
            bench.run(128, 16, false);
            bench.run(256, 128, false);
            bench.run(512, 128, false);
            bench.run(2048, 256, false);
            bench.run(512, 128, true);
            bench.run(128, 16, true);
        } finally {
            bench.a.shutdownNow();
            bench.b.shutdownNow();
        }
    }
}
