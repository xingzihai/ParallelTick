import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.Stream;

/** Isolated distance-order kernel comparison. No game, workers or world state. */
public final class KernelBench {
    static final long SEED = 20261220L;
    static final int FRAMES = 16;
    static final int WARMUP = 24;
    static final int ROUNDS = 48;
    static final String[] LABELS = {"reference", "previous", "current"};
    static final int[][] POSITIONS = {{0,1,2}, {1,2,0}, {2,0,1}, {2,1,0}, {1,0,2}, {0,2,1}};
    static final MethodType RANK = MethodType.methodType(int[].class, List.class, int.class);
    static volatile int sink;

    private record Vec(int index, double x, double y, double z) {
        double distance(Vec other) {
            double dx = x - other.x, dy = y - other.y, dz = z - other.z;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    // Same distance comparator and stable list ordering as 1.20.1's sensor.
    // Pack an index array so all three methods have the same input/output contract.
    static int[] reference(List<Vec> points, int observer) {
        Vec origin = points.get(observer);
        var list = new ArrayList<Vec>(points.size() - 1);
        for (int i = 0; i < points.size(); i++) if (i != observer) list.add(points.get(i));
        list.sort(Comparator.comparingDouble(origin::distance));
        int[] result = new int[list.size()];
        for (int i = 0; i < list.size(); i++) result[i] = list.get(i).index();
        return result;
    }

    private record Kernel(MethodHandle rank, MethodHandle constructor) {
        static Kernel load(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> probe = loader.loadClass("dev.paralleltick.core.probe.DistanceProbe");
            Class<?> point = loader.loadClass("dev.paralleltick.core.probe.Point");
            var lookup = MethodHandles.privateLookupIn(probe, MethodHandles.lookup());
            var init = MethodType.methodType(void.class, double.class, double.class, double.class);
            return new Kernel(lookup.findStatic(probe, "rank", RANK),
                    lookup.findConstructor(point, init).asType(init.changeReturnType(Object.class)));
        }

        List<?> prepare(List<Vec> frame) throws Throwable {
            if (constructor == null) return frame;
            var result = new ArrayList<>();
            for (Vec p : frame) result.add((Object) constructor.invokeExact(p.x, p.y, p.z));
            return List.copyOf(result);
        }
    }

    enum Case {
        SPARSE(8), MEDIUM(48), DENSE(128), MOVING(128), TIES(128), COLOCATED(128);

        final int n;
        Case(int n) { this.n = n; }

        List<Vec> frame(int frame) {
            Random random = new Random(SEED + ordinal());
            var points = new ArrayList<Vec>(n);
            for (int i = 0; i < n; i++) {
                double x = 1 + random.nextDouble() * 14;
                double y = 64 + random.nextDouble() * 2;
                double z = 1 + random.nextDouble() * 14;
                if (this == MOVING) {
                    x += frame * (random.nextDouble() - 0.5) / 8;
                    z += frame * (random.nextDouble() - 0.5) / 8;
                } else if (this == TIES) {
                    x = i % 8; y = 64; z = i / 8;
                } else if (this == COLOCATED) {
                    x = z = 8; y = 64;
                }
                points.add(new Vec(i, x, y, z));
            }
            return List.copyOf(points);
        }
    }

    private record Job(MethodHandle rank, List<List<?>> frames) {
        int[] order(int frame, int observer) throws Throwable {
            return (int[]) rank.invokeExact(frames.get(frame), observer);
        }

        long measure(int n, int count, int start) throws Throwable {
            int hash = 1;
            long begin = System.nanoTime();
            for (int i = start; i < start + count; i++) {
                int[] result = order(i / n % FRAMES, i % n);
                hash = hash * 31 + result[i % (n - 1)];
            }
            long elapsed = System.nanoTime() - begin;
            sink = hash;
            return elapsed;
        }
    }

    private static void run(Case scene, Kernel[] kernels, StringBuilder raw, StringBuilder summary)
            throws Throwable {
        var jobs = new Job[kernels.length];
        for (int v = 0; v < jobs.length; v++) {
            List<List<?>> frames = new ArrayList<>();
            for (int f = 0; f < FRAMES; f++) frames.add(kernels[v].prepare(scene.frame(f)));
            jobs[v] = new Job(kernels[v].rank, List.copyOf(frames));
        }
        int n = scene.n;
        for (int f = 0; f < FRAMES; f++) {
            for (int observer = 0; observer < n; observer++) {
                int[] expected = jobs[0].order(f, observer);
                for (int v = 1; v < jobs.length; v++) {
                    if (!Arrays.equals(expected, jobs[v].order(f, observer))) {
                        throw new AssertionError(scene + " frame=" + f + " observer=" + observer + " " + LABELS[v]);
                    }
                }
            }
        }
        // Round to an integral number of full frames. Every implementation sees the same observations.
        int count = Math.max(1, 131072 / (n * n * FRAMES)) * n * FRAMES;
        long[][] measurements = new long[jobs.length][ROUNDS];
        for (int r = -WARMUP; r < ROUNDS; r++) {
            int[] permutation = POSITIONS[Math.floorMod(r, POSITIONS.length)];
            for (int v : permutation) {
                long elapsed = jobs[v].measure(n, count, Math.floorMod(r, FRAMES) * n);
                if (r >= 0) measurements[v][r] = elapsed;
            }
        }
        for (int r = 0; r < ROUNDS; r++) {
            int[] permutation = POSITIONS[r % POSITIONS.length];
            for (int pos = 0; pos < permutation.length; pos++) {
                int v = permutation[pos];
                raw.append(String.format(Locale.ROOT, "%s,%d,%d,%d,%s,%d,%d,%.3f%n",
                        scene, n, r + 1, pos + 1, LABELS[v], count,
                        measurements[v][r], measurements[v][r] / (double) count));
            }
        }
        for (long[] series : measurements) Arrays.sort(series);
        summary.append(scene).append(',').append(n).append(',').append(count);
        for (int percentile : new int[]{50, 95}) {
            int index = (percentile * ROUNDS + 99) / 100 - 1;
            double ref = measurements[0][index] / (double) count;
            double previous = measurements[1][index] / (double) count;
            double current = measurements[2][index] / (double) count;
            summary.append(String.format(Locale.ROOT, ",%.3f,%.3f,%.3f,%.3f,%.3f",
                    ref, previous, current, 100 * (current / ref - 1), 100 * (current / previous - 1)));
        }
        summary.append('\n');
    }

    private static URLClassLoader isolated(Path path) throws IOException {
        return new URLClassLoader(new URL[]{path.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
    }

    private static String identify(String label, Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        String name;
        if (Files.isDirectory(path)) {
            name = "compiled_core";
            try (Stream<Path> files = Files.walk(path)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".class")).sorted().toList()) {
                    digest.update(Files.readAllBytes(file));
                }
            }
        } else {
            name = path.getFileName().toString();
            digest.update(Files.readAllBytes(path));
        }
        return label + "=" + name + "\n" + label + "_artifact_sha256="
                + HexFormat.of().formatHex(digest.digest()) + "\n";
    }

    public static void main(String[] args) throws Throwable {
        Path old = Path.of(args[0]), current = Path.of(args[1]), out = Path.of(args[2]);
        StringBuilder raw = new StringBuilder("scenario,points,round,position,variant,queries,total_ns,ns_per_query\n");
        StringBuilder summary = new StringBuilder("scenario,points,queries_per_round");
        for (String p : List.of("p50", "p95")) {
            for (String v : LABELS) summary.append(',').append(v).append('_').append(p).append("_ns");
            summary.append(",current_vs_reference_").append(p).append("_pct,current_vs_previous_").append(p).append("_pct");
        }
        summary.append('\n');
        String metadata = "started_utc=" + Instant.now() + "\nseed=" + SEED + "\nframes=" + FRAMES
                + "\nwarmup_rounds=" + WARMUP + "\nmeasured_rounds=" + ROUNDS
                + "\njava=" + System.getProperty("java.runtime.version") + "\nos=" + System.getProperty("os.name")
                + "\narch=" + System.getProperty("os.arch") + "\navailable_processors=" + Runtime.getRuntime().availableProcessors()
                + "\nvm=" + System.getProperty("java.vm.name") + "\n"
                + identify("previous", old) + identify("current", current);
        try (var previousLoader = isolated(old); var currentLoader = isolated(current)) {
            Kernel[] kernels = {new Kernel(MethodHandles.lookup().findStatic(KernelBench.class, "reference", RANK), null),
                    Kernel.load(previousLoader), Kernel.load(currentLoader)};
            for (Case scene : Case.values()) run(scene, kernels, raw, summary);
        }
        Files.writeString(out.resolve("samples.csv"), raw);
        Files.writeString(out.resolve("metadata.properties"), metadata);
        Files.writeString(out.resolve("summary.csv"), summary);
        System.out.print(summary);
    }
}
