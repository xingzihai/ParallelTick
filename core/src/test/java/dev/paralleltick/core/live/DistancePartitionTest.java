package dev.paralleltick.core.live;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Random;

/** An independent stable comparator checks every index, including fallback and reuse. */
public final class DistancePartitionTest {
    private DistancePartitionTest() {}

    public static void main(String[] args) {
        var workspace = new Prediction.Workspace();
        Random random = new Random(0x5177);
        int checks = 0;
        for (int n = 127; n <= Prediction.LIMIT; n++) {
            double[] keys = new double[n + 7];
            for (int scene = 0; scene < 15; scene++) {
                for (int i = 0; i < n; i++) {
                    keys[i] = switch (scene) {
                        case 0 -> random.nextDouble() * 768;
                        case 1 -> (i & 3) * 0.25;
                        case 2 -> (i == n-1 ? Double.MAX_VALUE : n - i);
                        case 3 -> n - i;
                        case 4 -> i == 1 ? Double.NaN : i;
                        case 5 -> i % 4 == 0 ? Double.POSITIVE_INFINITY : i;
                        case 6 -> i == 2 ? Double.NEGATIVE_INFINITY : -i;
                        case 7 -> i == n - 1 ? -0.0 : (i == 1 ? .5 : 0.0);
                        case 8 -> Double.MIN_VALUE * (n-i);
                        case 9 -> Math.nextDown((double)(i % 11));
                        case 10 -> Double.longBitsToDouble(random.nextLong());
                        case 11 -> 0.0;
                        case 12 -> Double.MAX_VALUE / (1 + random.nextInt(8));
                        case 14 -> i % 3 == 0 ? -0.0 : (i == 1 ? .5 : 0.0);
                        default -> 50 + Math.ulp(50.0) * (n - i);
                    };
                }
                Integer[] oracle = new Integer[n];
                Arrays.setAll(oracle, i -> i);
                Arrays.sort(oracle, Comparator.comparingDouble(i -> keys[i]));
                long count = workspace.partitions();
                var prediction = workspace.rank(keys, n);
                if (!prediction.validFor(keys,n)) throw new AssertionError("unstable");
                for (int i=0; i<n; i++) {
                    if (prediction.index(i) != oracle[i]) throw new AssertionError(scene + "/" + n + "/" + i);
                }
                boolean used = workspace.partitions() > count;
                if ((scene == 1 || scene == 3 || scene == 7) && used != (n >= 128))
                    throw new AssertionError("threshold or exact ties " + scene);
                if ((scene == 2 || (scene >= 4 && scene <= 6) || scene == 8 || scene == 11 || scene == 13 || scene == 14)
                        && used) throw new AssertionError("expected bounded fallback " + scene);
                checks++;
            }
        }
        System.out.println("PT_PARTITIONS checks=" + checks + " used=" + workspace.partitions()
                + " skew=true ieee=true ties=true");
        System.out.println("DistancePartitionTest passed");
    }
}
