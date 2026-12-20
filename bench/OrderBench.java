import dev.paralleltick.core.live.Prediction;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Random;

/** Isolated cost of accepting a permutation or rejecting it and sorting the same input. */
public final class OrderBench {
    private static final int COUNT = 256, ROUNDS = 48;
    private static volatile int sink;
    private static final String[] VARIANTS = {"reference", "hit", "miss"};

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        StringBuilder raw = new StringBuilder("points,round,variant,queries,total_ns\n");
        StringBuilder summary = new StringBuilder("points,variant,p50_ns,p95_ns\n");
        for (int n : new int[]{32, 128, 159, 512}) {
            var random = new Random(20261220 + n);
            double[] keys = new double[n];
            double[] opposite = new double[n];
            Integer[] original = new Integer[n];
            for (int i = 0; i < n; ++i) {
                original[i] = i;
                keys[i] = random.nextInt(n / 2);
                opposite[i] = -keys[i];
            }
            Comparator<Integer> comparator = Comparator.comparingDouble(i -> keys[i]);
            Integer[] expected = original.clone();
            Arrays.sort(expected, comparator);
            Prediction hit = Prediction.rank(keys), miss = Prediction.rank(opposite);
            if (!hit.validFor(keys, n) || miss.validFor(keys, n)) throw new AssertionError("Invalid fixture");
            long[][] times = new long[3][ROUNDS];
            Integer[] scratch = new Integer[n];
            for (int r = -36; r < ROUNDS; r++) {
                for (int j = 0; j < 3; j++) {
                    int arm = (r + 36 + (r % 2 == 0 ? j : 3 - j)) % 3;
                    Prediction hint = arm == 0 ? null : arm == 1 ? hit : miss;
                    int sum = 0;
                    long begin = System.nanoTime();
                    for (int q = 0; q < COUNT; q++) {
                        Integer[] result = original.clone();
                        if (hint == null || !hint.validFor(keys, n)) Arrays.sort(result, comparator);
                        else {
                            for (int k = 0; k < n; k++) scratch[k] = result[hint.index(k)];
                            for (int k = 0; k < n; k++) {
                                result[k] = scratch[k];
                                scratch[k] = null;
                            }
                        }
                        sum += result[q % n];
                        if (q == COUNT - 1 && !Arrays.equals(result, expected))
                            throw new AssertionError("Permutation changed");
                    }
                    long elapsed = System.nanoTime() - begin;
                    sink = sum;
                    if (r < 0) continue;
                    times[arm][r] = elapsed;
                    raw.append(n).append(',').append(r + 1).append(',').append(VARIANTS[arm])
                            .append(',').append(COUNT).append(',').append(elapsed).append('\n');
                }
            }
            for (int arm = 0; arm < 3; ++arm) {
                long[] t = times[arm];
                Arrays.sort(t);
                summary.append(String.format(Locale.ROOT, "%d,%s,%.3f,%.3f%n", n, VARIANTS[arm],
                        t[(ROUNDS - 1) / 2] / (double) COUNT, t[(95 * ROUNDS + 99) / 100 - 1] / (double) COUNT));
            }
        }
        Files.writeString(dir.resolve("order-samples.csv"), raw);
        Files.writeString(dir.resolve("order-summary.csv"), summary);
        System.out.print(summary);
    }
}
