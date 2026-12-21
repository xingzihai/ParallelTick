package dev.paralleltick.forge;

import dev.paralleltick.core.probe.DistanceProbe;
import dev.paralleltick.core.probe.Point;
import dev.paralleltick.core.profile.ShadowVerifier;
import dev.paralleltick.core.profile.SnapshotCheck;
import dev.paralleltick.core.profile.SnapshotCheck.Entry;
import dev.paralleltick.core.profile.SnapshotCheck.Snapshot;
import dev.paralleltick.core.profile.TickAnalysis;
import dev.paralleltick.core.profile.Timings;
import dev.paralleltick.core.profile.Timings.Scope;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Each window is confined to one logical server, between its START and END events. */
public final class ObserverHooks implements AutoCloseable {
    private static final ThreadLocal<ObserverHooks> ACTIVE = new ThreadLocal<>();
    private static final AtomicLong WINDOWS = new AtomicLong();
    private static final int MAX_CAPTURES = 4;
    private final long window = WINDOWS.incrementAndGet();
    private final Timings timings;
    private final boolean deep;
    private final ServerMetrics metrics;
    private final TickAnalysis analysis;
    private TickAnalysis.Sample first;
    private final ShadowVerifier shadow;
    private Capture pending;
    private int depth, captures, skipped, failures, observed, stale;
    private String firstRejection;
    private boolean collecting;

    ObserverHooks(int ticks, int workers, boolean deep) { this(ticks, workers, deep, false); }
    void endTick(long tickNanos) { endTick(0, tickNanos); }

    ObserverHooks(int ticks, int workers, boolean deep, boolean analyze) {
        timings = new Timings(ticks);
        this.deep = deep;
        metrics = analyze ? new ServerMetrics() : null;
        analysis = analyze ? new TickAnalysis(timings, deep) : null;
        shadow = deep && !analyze ? new ShadowVerifier(workers) : null;
    }

    void beginTick() {
        if (timings.complete()) return;
        reset();
        timings.beginTick();
        collecting = true;
        if (metrics != null) first = metrics.sample();
        if (deep) ACTIVE.set(this);
    }

    void endTick(int tick, long tickNanos) {
        if (!collecting) return; // The command may have run between START and END.
        collecting = false;
        if (deep) ACTIVE.remove();
        timings.endTick(tickNanos);
        if (analysis != null) analysis.record(tick, first, metrics.sample());
        reset();
        if (timings.complete() && shadow != null) shadow.finish();
    }

    private void reset() {
        if (pending != null) failures++;
        pending = null;
        depth = captures = 0;
    }

    boolean done() { return timings.complete() && (shadow == null || shadow.done()); }

    String report(String command) {
        if (analysis == null) return null;
        String state = "analysis=" + (done() ? "done" : "running") + " samples=" + timings.ticks() + " ";
        return state + switch (command) {
            case "bottleneck" -> analysis.bottleneck();
            case "efficiency" -> analysis.efficiency();
            case "slowticks" -> analysis.slowTicks();
            default -> throw new IllegalArgumentException(command);
        };
    }

    String summary() {
        String state = "profile=" + (done() ? "done" : timings.complete() ? "draining" : "running");
        if (shadow == null) return state + " " + timings.tickSummary() + " shadow=off";
        return state + " " + timings.summary() + " observed=" + observed + " skipped=" + skipped
                + " captureErrors=" + failures + " stale=" + stale
                + (firstRejection == null ? "" : " firstRejected=" + firstRejection)
                + " " + shadow.summary();
    }

    @Override public void close() {
        if (deep && ACTIVE.get() == this) ACTIVE.remove();
        if (shadow != null) shadow.close();
        collecting = false;
        reset();
    }

    public static void entity(Entity entity) {
        ObserverHooks h = ACTIVE.get();
        if (h == null) return;
        String type = null;
        try {
            type = Objects.toString(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()), null);
        } catch (RuntimeException | LinkageError e) {
            h.failures++;
        }
        h.timings.enterEntity(type);
    }

    public static void enter(Scope scope) {
        ObserverHooks h = ACTIVE.get();
        if (h != null) h.timings.enter(scope);
    }

    public static void exit(Scope scope) {
        ObserverHooks h = ACTIVE.get();
        if (h != null) h.timings.exit(scope);
    }

    public static void before(ServerLevel level, LivingEntity observer, List<LivingEntity> list) {
        ObserverHooks h = ACTIVE.get();
        if (h == null) return;
        if (h.shadow == null) { h.timings.enter(Scope.SENSOR_SORT); return; }
        h.observed++;
        try {
            if (++h.depth != 1 || h.captures >= MAX_CAPTURES || list == null
                    || list.getClass() != ArrayList.class || list.size() < 2
                    || list.size() > DistanceProbe.MAX_POINTS) {
                h.skipped++;
            } else {
                h.captures++;
                h.pending = new Capture(h.window, level, observer, list);
            }
        } catch (RuntimeException | LinkageError e) {
            h.failures++;
        }
        h.timings.enter(Scope.SENSOR_SORT);
    }

    public static void after(ServerLevel level, LivingEntity observer, List<LivingEntity> list) {
        ObserverHooks h = ACTIVE.get();
        if (h == null) return;
        h.timings.exit(Scope.SENSOR_SORT);
        if (h.shadow == null) return;
        if (h.depth <= 0) { h.failures++; return; }
        if (--h.depth != 0 || h.pending == null) return;
        Capture frame = h.pending;
        h.pending = null;
        try {
            if (frame.level != level || observer.level() != level) { h.reject("DIMENSION"); return; }
            if (frame.observer != observer || observer.isRemoved()) { h.reject("LIFETIME"); return; }
            if (frame.original != list || list.size() != frame.before.candidates().size()) {
                h.reject("LIST");
                return;
            }
            int[] order = new int[list.size()];
            Entry[] current = new Entry[list.size()];
            for (int i = 0; i < order.length; i++) {
                LivingEntity candidate = list.get(i);
                Integer index = frame.indices.remove(candidate);
                if (index == null || candidate.isRemoved()) { h.reject("LIFETIME"); return; }
                if (candidate.level() != level) { h.reject("DIMENSION"); return; }
                order[i] = index;
                current[index] = entry(candidate, index);
            }
            var after = snapshot(h.window, level, observer, Arrays.asList(current));
            var result = SnapshotCheck.compare(frame.before, after, level.getServer().getTickCount());
            if (result != SnapshotCheck.Result.UNCHANGED) { h.reject(result.name()); return; }
            // Both snapshots are identical. No game object or lookup escapes into the worker.
            var points = new ArrayList<Point>(order.length);
            for (Entry candidate : current) points.add(candidate.position());
            h.shadow.submit(h.timings.ticks() + 1, frame.before.observer().position(), points, order);
        } catch (RuntimeException | LinkageError e) {
            h.failures++;
        }
    }

    private void reject(String reason) {
        stale++;
        if (firstRejection == null) firstRejection = reason + "@" + (timings.ticks() + 1);
    }

    private static Entry entry(Entity entity, int token) {
        return new Entry(token, new Point(entity.getX(), entity.getY(), entity.getZ()));
    }

    private static Snapshot snapshot(long window, ServerLevel level, Entity observer, List<Entry> entries) {
        // One immutable policy per window. Tokens here are local to a single capture pair.
        return new Snapshot(window, level.dimension().location().toString(), level.getServer().getTickCount(),
                window, entry(observer, -1), entries);
    }

    private static final class Capture {
        final ServerLevel level;
        final LivingEntity observer;
        final List<LivingEntity> original;
        final IdentityHashMap<LivingEntity, Integer> indices;
        final Snapshot before;

        Capture(long window, ServerLevel level, LivingEntity observer, List<LivingEntity> list) {
            if (observer.isRemoved() || observer.level() != level) throw new IllegalArgumentException("Observer");
            this.level = level;
            this.observer = observer;
            original = list;
            indices = new IdentityHashMap<>(list.size());
            var entries = new ArrayList<Entry>(list.size());
            for (int i = 0; i < list.size(); i++) {
                LivingEntity candidate = list.get(i);
                if (candidate == observer || candidate.level() != level || candidate.isRemoved()
                        || indices.put(candidate, i) != null) throw new IllegalArgumentException("Candidate");
                entries.add(entry(candidate, i));
            }
            before = snapshot(window, level, observer, entries);
        }
    }
}
