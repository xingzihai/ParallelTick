package dev.paralleltick.benchmark;

import java.lang.management.CompilationMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Same schedule in Mojang's original GameTestServer and all Forge variants. */
public final class TickSeries {
    public interface Fixture {
        int tick();
        long[] tickTimes();
        void setup(String scene);
        void verify(String scene);
        void clear();
        Replay<?> replay();
        default void counters(String scene, boolean begin) {}
        default void reset(String mode) {}
    }

    /** Process-wide cumulative counters sampled outside the measured loops. */
    public static final class Window {
        private final CompilationMXBean compiler = ManagementFactory.getCompilationMXBean();
        private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
        private long jit, collections, gc;

        public void begin() {
            if (compiler == null || !compiler.isCompilationTimeMonitoringSupported() || collectors.isEmpty())
                throw new IllegalStateException("JVM diagnostics unavailable");
            jit = compiler.getTotalCompilationTime();
            collections = gc = 0;
            for (var bean : collectors) {
                collections += bean.getCollectionCount();
                gc += bean.getCollectionTime();
            }
        }

        public String finish(String name, int from, int count) {
            long oldJit = jit, oldCount = collections, oldGc = gc;
            begin();
            return "PTJVM," + name + "," + from + "," + count + "," + (jit - oldJit)
                    + "," + (collections - oldCount) + "," + (gc - oldGc);
        }
    }

    /** Force deterministic positions inside one 16x16x16 section. Generate a separate stable
     *  distance oracle from spawn order and intended coordinates before the warmup starts.
     *  The timed loop compares object identities in linear time, without re-sorting. */
    public abstract static class Replay<T> {
        private static final int OBSERVERS = 32;
        private final int STANDS, SIZE, interval;
        private final List<T> entities = new ArrayList<>(512);
        private final List<List<List<T>>> expected = new ArrayList<>();
        private final double[][] xs;
        private final double[] ys, zs;
        private int checked;

        protected Replay(String scene, int x, int z) {
            STANDS = scene.equals("crowd") ? 448 : 128;
            SIZE = STANDS + OBSERVERS;
            ys = new double[SIZE];
            zs = new double[SIZE];
            interval = scene.equals("moving") ? 4 : 1;
            int frames = scene.equals("fixed") ? 1 : 16;
            xs = new double[frames][SIZE];
            for (int i = 0; i < SIZE; i++) {
                int j = i - STANDS;
                ys[i] = i < STANDS ? 220 : 216;
                zs[i] = z + (i < STANDS ? .5 + i * 53 / 16 % 16 : 2 + 4 * (j / 8));
                for (int frame = 0; frame < frames; frame++) {
                    // Every fourth observer moves; the others see moving neighbors too.
                    // Move only in X, at most 3/8 block from the center of a separate bay.
                    double dx = j % 4 == 0 ? (Math.abs(frame - 8) - 4) * .09375 : 0;
                    xs[frame][i] = x + (i < STANDS ? .5 + i * 37 % 16 : 1 + 2 * (j % 8) + dx);
                }
            }
        }

        protected abstract T spawn(boolean observer, double x, double y, double z);
        protected abstract void place(T entity, double x, double y, double z);
        protected abstract boolean at(T entity, double x, double y, double z);
        protected abstract List<T> measure(T observer);
        protected abstract void discard(T entity);

        private double distance(int frame, int i, int j) {
            double dx = xs[frame][i] - xs[frame][j], dy = ys[i] - ys[j], dz = zs[i] - zs[j];
            return dx * dx + dy * dy + dz * dz;
        }

        public void setup() {
            for (int i = 0; i < SIZE; ++i) entities.add(spawn(i >= STANDS, xs[0][i], ys[i], zs[i]));
            for (int f = 0; f < xs.length; f++) {
                var orders = new ArrayList<List<T>>(OBSERVERS);
                for (int i = STANDS; i < SIZE; ++i) {
                    final int frame = f, observer = i;
                    var indices = new Integer[SIZE - 1];
                    for (int j = 0; j < indices.length; j++) indices[j] = j < i ? j : j + 1;
                    Arrays.sort(indices, Comparator.comparingDouble(j -> distance(frame, observer, j)));
                    var members = new ArrayList<T>(indices.length);
                    for (int j : indices) members.add(entities.get(j));
                    orders.add(members);
                }
                expected.add(orders);
            }
        }

        private void step(int age) {
            int frame = (age / interval) % xs.length;
            for (int i = 0; i < SIZE; ++i) {
                T entity = entities.get(i);
                if (xs.length > 1 && age % interval == 0 && i >= STANDS && (i - STANDS) % 4 == 0)
                    place(entity, xs[frame][i], ys[i], zs[i]);
                if (!at(entity, xs[frame][i], ys[i], zs[i]))
                    throw new IllegalStateException("Replay entity moved or removed at " + age + "/" + i);
            }
            for (int i = 0; i < OBSERVERS; i++) {
                var known = expected.get(frame).get(i);
                var actual = measure(entities.get(STANDS + i));
                if (actual.size() != known.size()) throw new IllegalStateException("Incorrect replay membership");
                for (int j = 0; j < known.size(); ++j) {
                    if (actual.get(j) != known.get(j))
                        throw new IllegalStateException("Replay order mismatch at " + age + "/" + i + "/" + j);
                }
                checked++;
            }
        }

        private void finish(String scene) {
            System.out.println("PTREPLAY," + scene + "," + STANDS + "," + OBSERVERS + "," + (SIZE - 1) + "," + checked);
            entities.forEach(this::discard);
        }
    }

    private static final String[] SCENES = {"villagers", "fixed", "moving", "churn", "crowd"};
    private static final int N = 384, W = 128;
    private final Fixture fixture;
    private final Window window = new Window();
    private final Cost cost = new Cost();
    private final long[] times = new long[N];
    private final String[] modes;
    private final int pre;
    private int scene, block, previous = -1, age;
    public TickSeries(Fixture f) {
        fixture = f;
        String variant = System.getProperty("paralleltick.benchmarkVariant","vanilla");
        if (variant.equals("current")) {
            pre = 2;
            modes = new String[]{"serial","parallel","serial","parallel","parallel","serial","parallel","serial","serial","parallel"};
        } else {
            pre = 1;
            modes = new String[]{variant,variant,variant,variant,variant};
        }
    }
    public boolean advance() {
        int now = fixture.tick();
        if (previous != -1 && previous + 1 != now) throw new IllegalStateException("Tick gap");
        previous = now;
        String name = SCENES[scene], mode = modes[block];
        boolean replay = !name.equals("villagers");
        int warm = block < pre ? (replay ? 640 : 1920) : W;
        if (age == 0) {
            if (block == 0) fixture.setup(name);
            fixture.reset(mode);
        }
        int i = age - warm;
        if (i == 0 && block >= pre) {
            fixture.counters(name,true);
            window.begin();
            cost.begin();
        }
        if (i > 0 && block >= pre) {
            times[i-1] = fixture.tickTimes()[(now - 1) % 100];
            if (times[i-1] <= 0) throw new IllegalStateException("Tick sample");
        }
        if (i == (block < pre ? 0 : N)) {
            if (block >= pre) {
                String stats = cost.end();
                System.out.println("PTCOST," + name + "," + (block-pre) + "," + mode + "," + N + "," + stats);
                System.out.println(window.finish(name,0,N));
                fixture.counters(name,false);
                System.out.println("PTNS," + Arrays.toString(times));
            }
            if (++block == modes.length) {
                if (replay) fixture.replay().finish(name); else fixture.verify(name);
                fixture.clear();
                block = 0;
                if (++scene == SCENES.length) return true;
            }
            age = 0;
        } else {
            if (replay) fixture.replay().step(age);
            age++;
        }
        return false;
    }
}
