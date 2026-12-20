import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.TimeoutException;

/** Compares complete offline /sample probes from two isolated builds. No game or world. */
public final class ProbeBench {
    private static final int WARMUP = 48;
    private static final int ROUNDS = 96;
    private static final int[] WORKERS = {1, 2, 4};
    // With successive cyclic offsets, each of six jobs follows every other job once per block.
    private static final int[] ORDER = {0, 1, 5, 2, 4, 3};
    private static final long POLL_NS = 5_000L;
    private static final long TIMEOUT_NS = 5_000_000_000L;

    private enum Scene {
        MEDIUM(48, 20261221L), DENSE(128, 20261222L), COLOCATED(128, 0L);

        final int points;
        final long seed;
        Scene(int points, long seed) { this.points = points; this.seed = seed; }

        List<?> snapshot(ClassLoader loader) throws ReflectiveOperationException {
            var point = loader.loadClass("dev.paralleltick.core.probe.Point")
                    .getConstructor(double.class, double.class, double.class);
            var random = new Random(seed);
            // Forge passes a mutable ArrayList, so include submit's defensive copy in both builds.
            var input = new ArrayList<>(points);
            for (int i = 0; i < points; i++) {
                if (this == COLOCATED) input.add(point.newInstance(8.0, 64.0, 8.0));
                else input.add(point.newInstance(1 + random.nextDouble() * 14,
                        64 + random.nextDouble() * 2, 1 + random.nextDouble() * 14));
            }
            return input;
        }
    }

    private record Job(String version, int workers, AutoCloseable probe,
                       MethodHandle submit, MethodHandle busy, MethodHandle status) {
        static Job create(ClassLoader loader, String version, int workers) throws ReflectiveOperationException {
            var type = loader.loadClass("dev.paralleltick.core.probe.DistanceProbe");
            var lookup = MethodHandles.publicLookup();
            var submit = lookup.findVirtual(type, "submit", MethodType.methodType(boolean.class, List.class));
            var busy = lookup.findVirtual(type, "isBusy", MethodType.methodType(boolean.class));
            var status = lookup.findVirtual(type, "status", MethodType.methodType(String.class));
            var probe = (AutoCloseable) type.getConstructor(int.class).newInstance(workers);
            return new Job(version, workers, probe, submit.bindTo(probe), busy.bindTo(probe), status.bindTo(probe));
        }

        long measure(List<?> input) throws Throwable {
            long start = System.nanoTime();
            if (!(boolean) submit.invokeExact(input)) throw new IllegalStateException(version + " rejected sample");
            while ((boolean) busy.invokeExact()) {
                long now = System.nanoTime();
                if (now - start >= TIMEOUT_NS) throw new TimeoutException(version + " workers=" + workers);
                if (Thread.interrupted()) throw new InterruptedException();
                // Keep the polling thread out of the synchronized completion path between checks.
                Thread.yield();
                while (System.nanoTime() - now < POLL_NS) Thread.onSpinWait();
            }
            long elapsed = System.nanoTime() - start;
            if (elapsed >= TIMEOUT_NS) throw new TimeoutException(version + " workers=" + workers);
            String result = (String) status.invokeExact();
            String expected = "ok n=" + input.size() + " mismatches=0 workers=" + workers;
            if (!expected.equals(result)) throw new AssertionError(version + " returned " + result);
            return elapsed;
        }
    }

    private static void run(Scene scene, List<Job> jobs, StringBuilder raw, StringBuilder summary)
            throws Throwable {
        List<?>[] inputs = new List<?>[jobs.size()];
        for (int i = 0; i < jobs.size(); i++) {
            inputs[i] = scene.snapshot(jobs.get(i).probe.getClass().getClassLoader());
        }
        long[][] times = new long[jobs.size()][ROUNDS];
        for (int round = -WARMUP; round < ROUNDS; round++) {
            for (int offset : ORDER) {
                int i = Math.floorMod(round + offset, jobs.size());
                long elapsed = jobs.get(i).measure(inputs[i]);
                if (round >= 0) times[i][round] = elapsed;
            }
        }
        for (int round = 0; round < ROUNDS; round++) {
            for (int pos = 0; pos < ORDER.length; pos++) {
                int i = (round + ORDER[pos]) % jobs.size();
                Job job = jobs.get(i);
                long ns = times[i][round];
                raw.append(String.format(Locale.ROOT, "%s,%d,%d,%d,%s,%d,%d,%.3f%n",
                        scene, scene.points, round + 1, pos + 1, job.version, job.workers, ns, ns / 1000.0));
            }
        }
        for (long[] series : times) Arrays.sort(series);
        for (int i = 0; i < jobs.size(); i += 2) {
            summary.append(scene).append(',').append(scene.points).append(',')
                    .append(jobs.get(i).workers).append(',').append(ROUNDS);
            for (int percentile : new int[]{50, 95}) {
                int rank = (percentile * ROUNDS + 99) / 100 - 1;
                double previous = times[i][rank], current = times[i + 1][rank];
                summary.append(String.format(Locale.ROOT, ",%.3f,%.3f,%.3f,%.3f,%.3f",
                        previous / 1000, current / 1000, 100 * (current / previous - 1),
                        100 * (previous / times[0][rank] - 1), 100 * (current / times[1][rank] - 1)));
            }
            summary.append('\n');
        }
    }

    private static URLClassLoader isolated(String jar) throws IOException {
        return new URLClassLoader(new URL[]{Path.of(jar).toUri().toURL()}, ClassLoader.getPlatformClassLoader());
    }

    public static void main(String[] args) throws Throwable {
        if (args.length != 3) throw new IllegalArgumentException("ProbeBench previous.jar current.jar outdir");
        Path out = Files.createDirectories(Path.of(args[2]));
        var raw = new StringBuilder("scenario,points,round,position,variant,workers,elapsed_ns,elapsed_us\n");
        var summary = new StringBuilder("scenario,points,workers,rounds");
        for (String p : List.of("p50", "p95")) {
            summary.append(",previous_").append(p).append("_us,current_").append(p)
                    .append("_us,current_vs_previous_").append(p).append("_pct,previous_vs_1worker_")
                    .append(p).append("_pct,current_vs_1worker_").append(p).append("_pct");
        }
        summary.append('\n');
        try (var previous = isolated(args[0]); var current = isolated(args[1])) {
            var jobs = new ArrayList<Job>();
            try {
                for (int workers : WORKERS) {
                    jobs.add(Job.create(previous, "previous", workers));
                    jobs.add(Job.create(current, "current", workers));
                }
                for (Scene scene : Scene.values()) run(scene, jobs, raw, summary);
            } finally {
                for (Job job : jobs) job.probe.close();
            }
        }
        Files.writeString(out.resolve("probe-samples.csv"), raw);
        Files.writeString(out.resolve("probe-summary.csv"), summary);
        System.out.print(summary);
    }
}
