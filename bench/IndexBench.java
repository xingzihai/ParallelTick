package dev.paralleltick.benchmark;

import dev.paralleltick.core.collision.OverlapBatch;
import dev.paralleltick.core.collision.OverlapBatch.Box;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/** Numeric round-trip latency. No polling or spin loops run on a game tick. */
public final class IndexBench {
    private static final String[] MODES = {"direct", "alpha11", "alpha12"};
    private static final int[][] ORDER = {{0,1,2}, {1,2,0}, {2,0,1}, {0,2,1}, {2,1,0}, {1,0,2}};

    private record Scene(String name, int bodies, int side, int moved) {
        boolean dense() { return name.equals("dense"); }
    }
    private static final Scene[] SCENES = {
        new Scene("survey", 192, 8, 3),
        new Scene("static", 2048, 16, 0),
        new Scene("sparse", 2048, 16, 64),
        new Scene("busy", 2048, 16, 512),
        new Scene("all", 2048, 16, 2048),
        new Scene("dense", 2048, 16, 16)
    };
    private record Answer(BitSet[] rows, int reused) {}

    private static Box[] queries(Scene scene) {
        int side = scene.side();
        Box[] boxes = new Box[side * side];
        double width = 16.0 / side;
        for (int i = 0; i < boxes.length; i++) {
            double x = scene.dense() ? 7.5 : (i / side) * width;
            double z = scene.dense() ? 7.5 : (i % side) * width;
            boxes[i] = new Box(x, -8, z, x + width, 8, z + width);
        }
        return boxes;
    }

    private static Box body(Random r, Scene scene) {
        double x = scene.dense() ? 7.5 + .5 * r.nextDouble() : 15.5 * r.nextDouble();
        double z = scene.dense() ? 7.5 + .5 * r.nextDouble() : 15.5 * r.nextDouble();
        return new Box(x, 0, z, x + .5, 2, z + .5);
    }

    private static Box[] copy(Box[] source) {
        Box[] out = new Box[source.length];
        for (int i = 0; i < out.length; i++) {
            Box b = source[i];
            out[i] = new Box(b.x0(), b.y0(), b.z0(), b.x1(), b.y1(), b.z1());
        }
        return out;
    }

    private static Answer direct(Box[] bodies, Box[] queries) {
        BitSet[] rows = new BitSet[queries.length];
        for (int i = 0; i < queries.length; i++) {
            BitSet row = new BitSet(bodies.length);
            Box q = queries[i];
            for (int j = 0; j < bodies.length; j++) {
                Box b = bodies[j];
                if (q.x0() < b.x1() && q.x1() > b.x0() && q.z0() < b.z1() && q.z1() > b.z0()
                        && q.y0() < b.y1() && q.y1() > b.y0()) row.set(j);
            }
            rows[i] = row;
        }
        return new Answer(rows, 0);
    }

    private static Answer measure(OverlapBatch pool, boolean indexed, Box[] bodies, Box[] queries, int tick) {
        var t = indexed ? pool.submitIndexed(copy(bodies), copy(queries), tick)
                : pool.submit(copy(bodies), copy(queries), tick);
        if (t == null) throw new AssertionError("Busy lane");
        long start = System.nanoTime();
        for (int poll = 0; !t.ready(); poll++) {
            if ((poll & 2047) == 2047 && System.nanoTime() - start > TimeUnit.SECONDS.toNanos(5))
                throw new AssertionError("Deadline");
            Thread.onSpinWait();
        }
        var hits = pool.take(t, bodies, queries, tick);
        if (hits == null || hits.contributors() != 2) throw new AssertionError("Invalid ticket");
        BitSet[] rows = new BitSet[queries.length];
        for (int i = 0; i < rows.length; i++) rows[i] = hits.row(i);
        return new Answer(rows, t.reusedBodies());
    }

    private static double quantile(long[] values, int p) {
        return values[(values.length * p + 99) / 100 - 1] / 1000.0;
    }

    private static void run(Scene scene, int warm, int count, PrintWriter raw) {
        Random r = new Random(20261221);
        Box[] bodies = new Box[scene.bodies()], queries = queries(scene);
        Arrays.setAll(bodies, i -> body(r, scene));
        long[][] times = new long[3][count];
        int[][] reused = new int[3][count];
        int[] order = new int[bodies.length];
        Arrays.setAll(order, i -> i);
        Answer[] answers = new Answer[3];
        try (var full = new OverlapBatch(2); var indexed = new OverlapBatch(2)) {
            for (int i = -warm; i < count; i++) {
                // Partial shuffle picks distinct slots, even when every body moves.
                for (int j = 0; j < scene.moved(); j++) {
                    int k = j + r.nextInt(order.length - j);
                    int tmp = order[j]; order[j] = order[k]; order[k] = tmp;
                    bodies[order[j]] = body(r, scene);
                }
                for (int mode : ORDER[(i + warm) % ORDER.length]) {
                    long start = System.nanoTime();
                    Answer answer = switch (mode) {
                        case 0 -> direct(bodies, queries);
                        case 1 -> measure(full, false, bodies, queries, i);
                        case 2 -> measure(indexed, true, bodies, queries, i);
                        default -> throw new AssertionError("Unknown mode");
                    };
                    long elapsed = System.nanoTime() - start;
                    answers[mode] = answer;
                    if (i >= 0) {
                        times[mode][i] = elapsed;
                        reused[mode][i] = answer.reused();
                    }
                }
                if (!Arrays.equals(answers[0].rows(), answers[1].rows())
                        || !Arrays.equals(answers[0].rows(), answers[2].rows()))
                    throw new AssertionError("Ordered rows changed " + scene + " tick " + i);
            }
        }
        for (int mode = 0; mode < MODES.length; mode++) {
            String key = scene.name() + "," + bodies.length + "," + queries.length + "," + scene.moved()
                    + "," + MODES[mode] + ",";
            long[] values = times[mode];
            if (raw != null) for (int i = 0; i < count; i++)
                raw.println(key + i + "," + values[i] + "," + reused[mode][i]);
            Arrays.sort(values);
            System.out.printf(Locale.ROOT, "%s%d,%.3f,%.3f,%.3f,%d%n", key, count, quantile(values, 50),
                    quantile(values, 95), quantile(values, 99), Arrays.stream(reused[mode]).sum());
        }
    }

    public static void main(String[] args) throws Exception {
        int warm = Integer.getInteger("index.warm", 72);
        int count = Integer.getInteger("index.samples", 240);
        if (warm < 6 || count < 6 || count % 6 != 0 || warm % 6 != 0) throw new IllegalArgumentException();
        System.out.println("scene,bodies,queries,moved,mode,samples,p50_us,p95_us,p99_us,reused_total");
        try (PrintWriter raw = args.length == 0 ? null : new PrintWriter(
                Files.newBufferedWriter(Path.of(args[0]), StandardOpenOption.CREATE_NEW))) {
            if (raw != null) raw.println("scene,bodies,queries,moved,mode,round,ns,reused");
            for (Scene scene : SCENES) run(scene, warm, count, raw);
            if (raw != null && raw.checkError()) throw new java.io.IOException("Writing samples");
        }
    }
}
