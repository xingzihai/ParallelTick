package dev.paralleltick.bench;

import com.sun.management.ThreadMXBean;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.TerrainRevision;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** Isolated capture and verification costs. No game access, navigation, or task scheduling. */
public final class TerrainBench {
    private static final int WARM = 96, ROUNDS = 120, BATCH = 16;
    private static final ThreadMXBean ALLOC = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final long THREAD = Thread.currentThread().getId();
    private enum State { STONE, COBBLE, AIR }
    private enum Case {
        STABLE(-1), SAME_MASK(0), SHORTCUT(136 * 4 + 1), LAST(1023);
        final int index;
        Case(int index) { this.index = index; }
    }

    private static boolean open(State floor, State feet, State head, State above) {
        return (floor == State.STONE || floor == State.COBBLE) && feet == State.AIR
                && head == State.AIR && above == State.AIR;
    }

    private static final class Plane implements TerrainRevision.Reader<State> {
        final Object level = new Object(), chunk = new Object(), low = new Object(), high = new Object();
        final State[] blocks = new State[1024];
        int reads;

        Plane() {
            Arrays.setAll(blocks, i -> (i & 3) == 0 ? State.STONE : State.AIR);
            blocks[Case.SHORTCUT.index] = State.STONE;
        }

        @Override public State read(int i, int h) {
            reads++;
            return blocks[4 * i + h];
        }

        TerrainRevision sample() {
            return new TerrainRevision(level, chunk, low, high, 0, 64, 0, this, TerrainBench::open);
        }

        boolean valid(TerrainRevision version) {
            return version.verify(level, chunk, low, high) == version.sample();
        }
    }

    private record Reference(Object level, State[] states, Surface map) {
        static Reference capture(Plane p) {
            var states = new State[1024];
            var cells = new byte[256];
            for (int i = 0; i < cells.length; i++) {
                int j = 4 * i;
                for (int h = 0; h < 4; h++) states[j+h] = p.read(i, h);
                if (open(states[j], states[j+1], states[j+2], states[j+3])) cells[i] = 1;
            }
            return new Reference(p.level, states, new Surface(0, 0, 64, 0, 16, 16, cells));
        }

        boolean valid(Reference current) {
            if (level != current.level || !map.same(current.map)) return false;
            for (int i = 0; i < states.length; i++) if (states[i] != current.states[i]) return false;
            return true;
        }
    }

    private record Sample(long capture, long verify, long captureBytes, long verifyBytes, int reads, int accepted) {}

    private static Sample measure(Plane p, Case test, boolean reuse) {
        // Every failed check needs its own fresh revision. Rechecking retired objects would time a trivial veto.
        var revisions = new TerrainRevision[BATCH];
        var original = new Reference[BATCH];
        p.reads = 0;
        long b0 = ALLOC.getThreadAllocatedBytes(THREAD);
        long t0 = System.nanoTime();
        if (reuse) for (int i = 0; i < BATCH; i++) revisions[i] = p.sample();
        else for (int i = 0; i < BATCH; i++) original[i] = Reference.capture(p);
        long capture = System.nanoTime() - t0;
        long captureBytes = ALLOC.getThreadAllocatedBytes(THREAD) - b0;
        if (p.reads != 1024 * BATCH) throw new AssertionError("Incomplete capture");

        int index = test.index;
        State before = null;
        if (index >= 0) {
            before = p.blocks[index];
            p.blocks[index] = switch (test) {
                case SAME_MASK -> State.COBBLE;
                case SHORTCUT -> State.AIR;
                case LAST -> State.STONE;
                default -> throw new AssertionError();
            };
        }
        int accepted = 0;
        p.reads = 0;
        long b1 = ALLOC.getThreadAllocatedBytes(THREAD);
        long t1 = System.nanoTime();
        if (reuse) {
            for (var version : revisions) if (p.valid(version)) accepted++;
        } else {
            for (var old : original) if (old.valid(Reference.capture(p))) accepted++;
        }
        long verify = System.nanoTime() - t1;
        long verifyBytes = ALLOC.getThreadAllocatedBytes(THREAD) - b1;
        if (index >= 0) p.blocks[index] = before;
        if (accepted != (index < 0 ? BATCH : 0) || p.reads != (reuse && index >= 0 ? index+1 : 1024) * BATCH)
            throw new AssertionError("Invalid verification");
        return new Sample(capture, verify, captureBytes, verifyBytes, p.reads, accepted);
    }

    private static long mean(long sum, int count) { return (sum + count / 2) / count; }

    private static void run(Case test, PrintWriter raw) {
        var p = new Plane();
        Sample[][] samples = new Sample[2][ROUNDS];
        for (int n = -WARM; n < ROUNDS; n++) {
            for (int order = 0; order < 2; order++) {
                int mode = (n + order) & 1;
                var sample = measure(p, test, mode == 1);
                if (n >= 0) samples[mode][n] = sample;
            }
        }
        for (int mode = 0; mode < 2; mode++) {
            String key = test + "," + (mode == 0 ? "rebuild" : "reuse") + ",";
            long[] sorted = new long[ROUNDS];
            long capture = 0, verify = 0, bytes = 0, extra = 0;
            for (int n = 0; n < ROUNDS; n++) {
                Sample s = samples[mode][n];
                capture += s.capture;
                verify += s.verify;
                bytes += s.captureBytes;
                extra += s.verifyBytes;
                sorted[n] = s.verify;
                if (raw != null) raw.println(key+n+","+BATCH+","+s.reads+","+s.accepted+","+s.capture
                        +","+s.verify+","+s.captureBytes+","+s.verifyBytes);
            }
            Arrays.sort(sorted);
            int count = ROUNDS * BATCH;
            System.out.println(key+count+","+samples[mode][0].reads/BATCH
                    +","+mean(capture, count)+","+mean(verify, count)+","+mean(capture+verify, count)
                    +","+mean(sorted[(ROUNDS+1)/2-1], BATCH)+","+mean(sorted[(ROUNDS*95+99)/100-1], BATCH)
                    +","+mean(bytes, count)+","+mean(extra, count));
        }
    }

    public static void main(String[] args) throws IOException {
        if (ALLOC == null || !ALLOC.isThreadAllocatedMemorySupported())
            throw new UnsupportedOperationException("Use a JDK 17 VM with thread allocation counters");
        if (!ALLOC.isThreadAllocatedMemoryEnabled()) ALLOC.setThreadAllocatedMemoryEnabled(true);
        try (var raw = args.length == 0 ? null : new PrintWriter(Files.newBufferedWriter(
                Path.of(args[0]), StandardOpenOption.CREATE_NEW))) {
            if (raw != null) raw.println("case,mode,round,count,reads,accepted,capture_ns,verify_ns,capture_bytes,verify_bytes");
            System.out.println("case,mode,count,reads_each,capture_mean_ns,verify_mean_ns,total_mean_ns,"
                    + "verify_p50_ns,verify_p95_ns,capture_mean_bytes,verify_mean_bytes");
            // Exercise every reject branch before timing the first case.
            var warmup = new Plane();
            for (int n = 0; n < 128; n++) {
                for (Case test : Case.values()) {
                    measure(warmup, test, false);
                    measure(warmup, test, true);
                }
            }
            for (Case test : Case.values()) run(test, raw);
            if (raw != null && raw.checkError()) throw new IOException("Cannot write measurements");
        }
    }
}
