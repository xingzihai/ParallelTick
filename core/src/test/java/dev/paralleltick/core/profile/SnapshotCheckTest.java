package dev.paralleltick.core.profile;

import dev.paralleltick.core.probe.Point;
import dev.paralleltick.core.profile.SnapshotCheck.Entry;
import dev.paralleltick.core.profile.SnapshotCheck.Result;
import dev.paralleltick.core.profile.SnapshotCheck.Snapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static dev.paralleltick.core.profile.SnapshotCheck.Result.*;

public final class SnapshotCheckTest {
    private static final Point ZERO = new Point(0, 0, 0);
    private static final Entry OBSERVER = new Entry(-1, ZERO);
    private static final Entry A = new Entry(0, new Point(1, 0, 0));
    private static final Entry B = new Entry(1, A.position());
    private static final List<Entry> PAIR = List.of(A, B);
    private static final Snapshot BEFORE = sample(OBSERVER, PAIR);

    public static void main(String[] args) {
        expect(UNCHANGED, BEFORE, sample(new Entry(-1, ZERO), List.of(A, B)), 7);
        expect(SESSION, new Snapshot(2, "world", 7, 1, OBSERVER, PAIR));
        expect(DIMENSION, new Snapshot(1, "moon", 7, 1, OBSERVER, PAIR));
        expect(TICK, new Snapshot(1, "world", 8, 1, OBSERVER, PAIR));
        expect(EXPIRED, BEFORE, BEFORE, 8);
        expect(EXPIRED, BEFORE, BEFORE, 6);
        expect(POLICY, new Snapshot(1, "world", 7, 2, OBSERVER, PAIR));
        expect(COUNT, sample(OBSERVER, List.of(A)));
        expect(LIFETIME, sample(new Entry(-2, ZERO), PAIR));
        expect(LIFETIME, sample(OBSERVER, List.of(B, A)));
        expect(LIFETIME, sample(OBSERVER, List.of(A, new Entry(2, A.position()))));
        expect(POSITION, sample(new Entry(-1, new Point(-0.0, 0, 0)), PAIR));
        for (Point p : List.of(new Point(Math.nextUp(1.0), 0, 0),
                new Point(1, -0.0, 0), new Point(1, 0, Double.MIN_VALUE))) {
            expect(POSITION, sample(OBSERVER, List.of(new Entry(0, p), B)));
        }
        invalidInputs();
        boundsAndIsolation();
        System.out.println("SnapshotCheckTest passed");
    }

    private static void invalidInputs() {
        expect(INVALID, null);
        expect(INVALID, null, BEFORE, 7);
        expect(INVALID, new Snapshot(1, " ", 7, 1, OBSERVER, PAIR));
        expect(INVALID, sample(null, PAIR));
        expect(INVALID, sample(OBSERVER, null));
        expect(INVALID, sample(OBSERVER, Collections.singletonList(null)));
        expect(INVALID, sample(OBSERVER, List.of(A, A)));
        expect(INVALID, sample(OBSERVER, List.of(OBSERVER)));
        expect(INVALID, sample(new Entry(-1, null), PAIR));
        expect(INVALID, sample(new Entry(-1, new Point(0, Double.NaN, 0)), PAIR));
        expect(INVALID, sample(OBSERVER, List.of(new Entry(0, new Point(0, 0, Double.NEGATIVE_INFINITY)))));
        expect(INVALID, sample(OBSERVER, List.of(new Entry(0, new Point(Double.MAX_VALUE, 0, 0)))));
    }

    private static void boundsAndIsolation() {
        var input = new ArrayList<Entry>();
        var empty = sample(OBSERVER, input);
        expect(UNCHANGED, empty, sample(OBSERVER, List.of()), 7);
        for (int i = 0; i < 128; i++) input.add(new Entry(i, ZERO));
        var full = sample(OBSERVER, input);
        input.add(new Entry(128, ZERO));
        expect(INVALID, sample(OBSERVER, input));
        expect(UNCHANGED, full, sample(OBSERVER, input.subList(0, 128)), 7);
        expect(UNCHANGED, empty, sample(OBSERVER, List.of()), 7);
        try {
            full.candidates().clear();
            throw new AssertionError("Exposed mutable snapshot");
        } catch (UnsupportedOperationException expected) {
            // Immutable snapshot.
        }
    }

    private static Snapshot sample(Entry observer, List<Entry> candidates) {
        return new Snapshot(1, "world", 7, 1, observer, candidates);
    }

    private static void expect(Result expected, Snapshot after) {
        expect(expected, BEFORE, after, 7);
    }

    private static void expect(Result expected, Snapshot before, Snapshot after, long currentTick) {
        Result actual = SnapshotCheck.compare(before, after, currentTick);
        if (actual != expected) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
