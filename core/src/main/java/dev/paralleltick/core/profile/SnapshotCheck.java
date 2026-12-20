package dev.paralleltick.core.profile;

import dev.paralleltick.core.probe.DistanceProbe;
import dev.paralleltick.core.probe.Point;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** Same-tick sensor input diagnostics only. No result authorizes a game write or reuse. */
public final class SnapshotCheck {
    private SnapshotCheck() {}

    /** A lifetime token identifies one object instance across this pair of captures. */
    public record Entry(long lifetime, Point position) {}

    /** Both lists must be in original input order. List index is the original candidate slot. */
    public record Snapshot(long session, String dimension, long tick, long policy,
                           Entry observer, List<Entry> candidates) {
        public Snapshot {
            // Keep malformed samples diagnosable without retaining oversized input.
            candidates = candidates == null || candidates.size() > DistanceProbe.MAX_POINTS
                    ? null : Collections.unmodifiableList(new ArrayList<>(candidates));
        }
    }

    public enum Result {
        UNCHANGED, INVALID, SESSION, DIMENSION, TICK, EXPIRED, POLICY, COUNT, LIFETIME, POSITION
    }

    /** currentTick comes from the same server clock as both snapshots. */
    public static Result compare(Snapshot before, Snapshot after, long currentTick) {
        if (!valid(before) || !valid(after)) return Result.INVALID;
        if (before.session != after.session) return Result.SESSION;
        if (!before.dimension.equals(after.dimension)) return Result.DIMENSION;
        if (before.tick != after.tick) return Result.TICK;
        if (before.tick != currentTick) return Result.EXPIRED;
        if (before.policy != after.policy) return Result.POLICY;
        if (before.candidates.size() != after.candidates.size()) return Result.COUNT;
        Result observer = compare(before.observer, after.observer);
        if (observer != Result.UNCHANGED) return observer;
        for (int i = 0; i < before.candidates.size(); i++) {
            Result candidate = compare(before.candidates.get(i), after.candidates.get(i));
            if (candidate != Result.UNCHANGED) return candidate;
        }
        return Result.UNCHANGED;
    }

    private static boolean valid(Snapshot s) {
        if (s == null || s.dimension == null || s.dimension.isBlank()
                || s.candidates == null || !finite(s.observer)) return false;
        var seen = new HashSet<Long>();
        seen.add(s.observer.lifetime);
        for (Entry entry : s.candidates) {
            if (!finite(entry) || !seen.add(entry.lifetime)) return false;
            double dx = entry.position.x() - s.observer.position.x();
            double dy = entry.position.y() - s.observer.position.y();
            double dz = entry.position.z() - s.observer.position.z();
            if (!Double.isFinite(dx * dx + dy * dy + dz * dz)) return false;
        }
        return true;
    }

    private static boolean finite(Entry entry) {
        return entry != null && entry.position != null && Double.isFinite(entry.position.x())
                && Double.isFinite(entry.position.y()) && Double.isFinite(entry.position.z());
    }

    private static Result compare(Entry before, Entry after) {
        if (before.lifetime != after.lifetime) return Result.LIFETIME;
        Point a = before.position, b = after.position;
        return Double.doubleToRawLongBits(a.x()) == Double.doubleToRawLongBits(b.x())
                && Double.doubleToRawLongBits(a.y()) == Double.doubleToRawLongBits(b.y())
                && Double.doubleToRawLongBits(a.z()) == Double.doubleToRawLongBits(b.z())
                ? Result.UNCHANGED : Result.POSITION;
    }
}
