package dev.paralleltick.core.live;

import dev.paralleltick.core.live.PredictionPool.Frame;
import dev.paralleltick.core.live.PredictionPool.Job;
import dev.paralleltick.core.live.PredictionPool.Layout;

import java.util.Arrays;

/** All omitted/inserted row pairs, including the last row, hash collisions and ties. */
public final class SharedFrameTest {
    private static final int[] IDS = {0, 4096, -4096, 8192, -8192, Integer.MIN_VALUE,
            Integer.MAX_VALUE, 1, -1};

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Shared frame");
    }

    private static int[] candidates(int omit, int insert) {
        int[] peers = new int[8];
        peers[insert] = IDS[0];
        int dst = 0;
        for (int row = 1; row < IDS.length; row++) {
            if (row == omit) continue;
            if (dst == insert) dst++;
            peers[dst++] = IDS[row];
        }
        return peers;
    }

    private static int row(int id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i] == id) return i;
        throw new AssertionError("Unknown ID");
    }

    private static double x(int r, int phase) {
        return switch (phase) {
            case 0 -> r % 3;
            case 1 -> r == 2 ? Double.NaN : r*r;
            default -> r == 4 ? Double.POSITIVE_INFINITY : 10-r;
        };
    }
    private static double[] reference(int peer, int[] order, int phase) {
        double[] keys = new double[order.length];
        for (int i = 0; i < order.length; i++) {
            int other = row(order[i]);
            double dx = x(peer, phase) - x(other, phase);
            double dy = peer % 2 - other % 2;
            double dz = peer % 4 - other % 4;
            keys[i] = dx*dx + dy*dy + dz*dz;
        }
        return keys;
    }

    private static void submit(PredictionPool pool, Frame frame, Job[] jobs) throws InterruptedException {
        check(pool.submit(frame, jobs, jobs.length));
        long until = System.nanoTime() + 3_000_000_000L;
        for (var job : jobs) {
            while (job.poll() == null && !job.missing() && System.nanoTime() - until < 0) Thread.sleep(1);
            check(job.poll() != null || job.missing());
        }
        check(pool.failures() == 0);
    }

    static void run() throws InterruptedException {
        int[] scratch = Arrays.copyOfRange(IDS, 1, IDS.length);
        Layout root = Layout.remember(IDS[0], scratch, 8, null);
        Layout[] peers = new Layout[64];
        Layout recent = root;
        int[][] orders = new int[64][];
        for (int k = 0; k < 64; k++) {
            orders[k] = candidates(k/8+1, k%8);
            System.arraycopy(orders[k], 0, scratch, 0, 8);
            recent = Layout.remember(IDS[k/8+1], scratch, 8, recent);
            peers[k] = recent;
            Arrays.fill(scratch, 99);
            Frame probe = new Frame(9, recent);
            for (int id : IDS) probe.add(id, 0, 0, 0);
            check(probe.sharedIds());
        }
        try (var pool = new PredictionPool(2)) {
            Prediction[] previous = new Prediction[64];
            int invalidated = 0;
            // Mismatch on the first or last pair detaches. A fresh frame must
            // still match the original IDs, and use freshly captured positions.
            for (int phase = 0; phase < 4; phase++) {
                Frame frame = new Frame(9, peers[5]);
                for (int i = 0; i < IDS.length; i++) {
                    int r = phase == 1 ? (i+1)%9 : phase == 2 && i > 6 ? 15-i : i;
                    frame.add(IDS[r], x(r, phase), r%2, r%4);
                }
                check(frame.sharedIds() == (phase == 0 || phase == 3));
                Job[] jobs = new Job[64];
                for (int k = 0; k < jobs.length; k++) jobs[k] = new Job(IDS[k/8+1], peers[k], previous[k]);
                submit(pool, frame, jobs);
                for (int k = 0; k < jobs.length; k++) {
                    double[] keys = reference(k/8+1, orders[k], phase);
                    if (previous[k] != null && !previous[k].validFor(keys, 8)) invalidated++;
                    previous[k] = jobs[k].poll();
                    check(previous[k] != null && previous[k].validFor(keys, 8));
                }
            }
            check(invalidated > 0);
            int[] shuffled = candidates(2, 3);
            int tmp = shuffled[0];
            shuffled[0] = shuffled[7];
            shuffled[7] = tmp;
            Layout other = Layout.remember(IDS[2], shuffled, 8, root);
            Frame changed = new Frame(9, other);
            for (int r = 0; r < IDS.length; r++) changed.add(IDS[r], x(r, 0), r%2, r%4);
            check(!changed.sharedIds());
            Job fresh = new Job(IDS[2], other);
            submit(pool, changed, new Job[]{fresh});
            check(fresh.poll().validFor(reference(2, shuffled, 0), 8));
            Frame replaced = new Frame(9, root);
            for (int i = 0; i < 9; i++) replaced.add(i == 5 ? 42 : IDS[i], 0, 0, 0);
            Job missing = new Job(IDS[1], peers[0]);
            Job absent = new Job(IDS[5], peers[32]);
            submit(pool, replaced, new Job[]{missing, absent});
            check(missing.missing() && absent.missing() && missing.poll() == null && absent.poll() == null);
        }
        System.out.println("PT_SHARED_TEST views=64 checks=256 detached=true missing=true");
    }

    public static void main(String[] args) throws InterruptedException { run(); }
}
