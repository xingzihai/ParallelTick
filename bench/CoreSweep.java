import dev.paralleltick.core.live.Prediction;
import dev.paralleltick.core.live.SharedWorkers;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

/**
 * Offline throughput experiment. There is a barrier here only so we can time an entire batch.
 * The live sensor never waits. No access to a Minecraft world, no simulation of tick rate.
 */
public final class CoreSweep {
    static final int QUERIES = 384, N = 512, ROUNDS = 16;
    static final ThreadMXBean CLOCK = ManagementFactory.getThreadMXBean();
    static final String[] MODES = {"a14serial","a15serial","a14pool","a15pool"};
    final double[][] keys = new double[QUERIES][N];
    final int[][] expected = new int[QUERIES][N];
    final Prediction[] prior = new Prediction[QUERIES], result = new Prediction[QUERIES];
    final old.Prediction[] oldPrior = new old.Prediction[QUERIES], oldResult = new old.Prediction[QUERIES];
    final ThreadLocal<Prediction.Workspace> work = ThreadLocal.withInitial(Prediction.Workspace::new);
    final ThreadLocal<old.Prediction.Workspace> oldWork = ThreadLocal.withInitial(old.Prediction.Workspace::new);
    final boolean turn;
    final int cpus;

    CoreSweep(boolean turn, int cpus) {
        this.turn = turn;
        this.cpus = cpus;
        SplittableRandom random = new SplittableRandom(77231);
        double[] x = random.doubles(N, -8, 8).toArray(), z = random.doubles(N, -8, 8).toArray();
        for (int q = 0; q < QUERIES; q++) {
            double ox = random.nextDouble(-6, 6), oz = random.nextDouble(-6, 6);
            double[] before = new double[N], now = keys[q];
            Integer[] order = new Integer[N];
            for (int i = 0; i < N; i++) {
                before[i] = squared(x[i] - ox, z[i] - oz);
                now[i] = turn ? squared(x[i] + ox, z[i] + oz) : squared(x[i] - ox + 0.025, z[i] - oz);
                order[i] = i;
            }
            prior[q] = work.get().rank(before, N);
            oldPrior[q] = oldWork.get().rank(before, N);
            Arrays.sort(order, Comparator.comparingDouble(i -> now[i]));
            for (int i = 0; i < N; i++) expected[q][i] = order[i];
        }
    }

    static double squared(double x, double z) { return x*x + z*z; }

    void lane(int index, int lanes, boolean current) {
        if (current) {
            Prediction.Workspace w = work.get();
            for (int q = index; q < QUERIES; q += lanes)
                result[q] = turn ? w.rankAfterFull(keys[q], N, prior[q]) : w.rank(keys[q], N, prior[q]);
        } else {
            old.Prediction.Workspace w = oldWork.get();
            for (int q = index; q < QUERIES; q += lanes)
                oldResult[q] = turn ? w.rankAfterFull(keys[q], N, oldPrior[q]) : w.rank(keys[q], N, oldPrior[q]);
        }
    }

    void run(SharedWorkers pool, int round, int mode) throws InterruptedException {
        boolean current = (mode & 1) != 0;
        int lanes = mode < 2 ? 1 : cpus;
        long[] cpu = new long[lanes];
        CountDownLatch complete = new CountDownLatch(lanes - 1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        IntConsumer worker = index -> {
            try {
                long start = CLOCK.getCurrentThreadCpuTime();
                lane(index + 1, lanes, current);
                cpu[index + 1] = CLOCK.getCurrentThreadCpuTime() - start;
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            } finally {
                complete.countDown();
            }
        };
        Arrays.fill(result, null);
        Arrays.fill(oldResult, null);
        long start = System.nanoTime(), main = CLOCK.getCurrentThreadCpuTime();
        if (lanes > 1 && !pool.submitBackground(lanes - 1, worker)) throw new AssertionError("Rejected batch");
        lane(0, lanes, current);
        if (!complete.await(10, TimeUnit.SECONDS)) throw new AssertionError("Timed out");
        cpu[0] = CLOCK.getCurrentThreadCpuTime() - main;
        long elapsed = System.nanoTime() - start;
        if (failure.get() != null) throw new AssertionError(failure.get());
        // Inspect every returned index after stopping both clocks. Never reuse a previous output.
        for (int q = 0; q < QUERIES; q++)
            for (int i = 0; i < N; i++)
                if ((current ? result[q].index(i) : oldResult[q].index(i)) != expected[q][i])
                    throw new AssertionError("Bad rank at " + q + "/" + i);
        if (round >= 0) System.out.printf("%d,%s,%d,%s,%d,%d,%d,%d%n", cpus, turn ? "turn" : "drift",
                round, MODES[mode], elapsed, cpu[0], Arrays.stream(cpu).sum()-cpu[0], QUERIES*N);
    }

    public static void main(String[] args) throws Exception {
        int count = Integer.parseInt(args[0]);
        String mask = Files.readAllLines(Path.of("/proc/self/status")).stream()
                .filter(s -> s.startsWith("Cpus_allowed_list:")).findFirst().orElseThrow().split(":")[1].trim();
        if (!mask.equals(args[1]) || Runtime.getRuntime().availableProcessors() != count ||
                !CLOCK.isCurrentThreadCpuTimeSupported() || !CLOCK.isThreadCpuTimeEnabled())
            throw new AssertionError("Check CPU affinity and Java thread counters");
        try (SharedWorkers pool = count > 1 ? SharedWorkers.standalone(count - 1) : null) {
            for (boolean turn : new boolean[] {false,true}) {
                CoreSweep sweep = new CoreSweep(turn, count);
                for (int round = -12; round < ROUNDS; round++)
                    for (int pos = 0; pos < 4; pos++) sweep.run(pool, round, (round + pos) & 3);
            }
        }
    }
}
