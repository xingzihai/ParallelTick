package dev.paralleltick.core.runtime;

import dev.paralleltick.core.compat.CompatibilityPolicy;
import dev.paralleltick.core.compat.Feature;
import dev.paralleltick.core.compat.GameEnvironment;
import dev.paralleltick.core.probe.DistanceProbe;
import dev.paralleltick.core.probe.Point;
import dev.paralleltick.core.live.SharedWorkers;
import java.util.List;

/** Lives for one server only. The adapter never reaches the worker pool. */
public final class L4Session<L> implements AutoCloseable {
    public enum Submission { ACCEPTED, OFF_THREAD, CLOSED, DISABLED, TOO_FEW, REJECTED }

    private final Thread owner = Thread.currentThread();
    private final GameAdapter<L> adapter;
    private final GameEnvironment environment;
    private final CompatibilityPolicy policy;
    private final DistanceProbe probe;
    private final SharedWorkers shared;
    private boolean closed;

    public L4Session(GameAdapter<L> adapter, int workers) {
        this.adapter = adapter;
        environment = adapter.environment();
        policy = CompatibilityPolicy.l4(adapter.target(), environment, adapter.rules());
        shared = new SharedWorkers(workers);
        probe = new DistanceProbe(shared);
    }

    public synchronized Submission sample(L level, int limit) {
        if (Thread.currentThread() != owner) return Submission.OFF_THREAD;
        if (closed) return Submission.CLOSED;
        if (!policy.permits(Feature.DISTANCE_PROBE)) return Submission.DISABLED;
        if (limit < 2 || limit > DistanceProbe.MAX_POINTS || probe.isBusy()) return Submission.REJECTED;
        List<Point> points = adapter.capture(level, limit);
        if (points.size() < 2) return Submission.TOO_FEW;
        if (points.size() > limit || !probe.submit(points)) return Submission.REJECTED;
        return Submission.ACCEPTED;
    }

    public SharedWorkers workers() { return shared; }

    public boolean timingAllowed() { return policy.permits(Feature.SERVER_TIMING); }

    public boolean observationAllowed() {
        return policy.permits(Feature.SENSOR_OBSERVATION);
    }

    public boolean busy() { return probe.isBusy(); }

    public String observationReason() { return policy.reason(Feature.SENSOR_OBSERVATION); }

    public String modVersion(String id) { return environment.mods().getOrDefault(id, "absent"); }

    public String orderVeto() {
        return policy.permits(Feature.DISTANCE_REUSE) ? null : policy.reason(Feature.DISTANCE_REUSE);
    }

    public String status() { return status("live=false"); }

    public String status(String runtime) {
        return "L4 | MC " + environment.gameVersion() + " " + environment.loader() + " "
                + environment.loaderVersion() + " | mods=" + environment.mods().size()
                + " | " + runtime + " | " + (policy.permits(Feature.DISTANCE_PROBE)
                ? probe.status() : "disabled: " + policy.reason(Feature.DISTANCE_PROBE));
    }

    @Override
    public synchronized void close() {
        closed = true;
        probe.close();
        shared.close();
    }
}
