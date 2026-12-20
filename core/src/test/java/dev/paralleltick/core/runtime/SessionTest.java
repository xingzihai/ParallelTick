package dev.paralleltick.core.runtime;

import dev.paralleltick.core.compat.*;
import dev.paralleltick.core.probe.Point;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static dev.paralleltick.core.runtime.L4Session.Submission.*;

public final class SessionTest {
    private static final class Fixture implements GameAdapter<Integer> {
        private int captures;
        private boolean veto;

        @Override public GameTarget target() { return new GameTarget("1.20.1", "forge", 47); }

        @Override public GameEnvironment environment() {
            return new GameEnvironment("1.20.1", "forge", "47.4.10", Map.of("examplemod", "2"));
        }

        @Override public List<CompatibilityRule> rules() {
            return veto ? List.of((env, feature) -> CompatibilityRule.Verdict.UNKNOWN) : List.of();
        }

        @Override public List<Point> capture(Integer count, int limit) {
            captures++;
            return java.util.Collections.nCopies(Math.min(count, limit), new Point(1, 1, 1));
        }
    }

    public static void main(String[] args) throws InterruptedException {
        var adapter = new Fixture();
        var first = new L4Session<>(adapter, 2);
        try (first) {
            var fromWorker = new AtomicReference<L4Session.Submission>();
            Thread t = new Thread(() -> fromWorker.set(first.sample(3, 3)));
            t.start();
            t.join();
            require(fromWorker.get() == OFF_THREAD && adapter.captures == 0);
            require(first.sample(3, 999) == REJECTED && adapter.captures == 0);
            require(first.sample(1, 8) == TOO_FEW);
            require(first.sample(128, 128) == ACCEPTED);
        }
        require(first.sample(3, 3) == CLOSED);
        try (var next = new L4Session<>(adapter, 1)) {
            require(next.status().contains("idle") && next.status().contains("live=false"));
            require(next.sample(3, 2) == ACCEPTED);
        }
        adapter.veto = true;
        int before = adapter.captures;
        try (var blocked = new L4Session<>(adapter, 2)) {
            require(blocked.sample(3, 3) == DISABLED);
            require(adapter.captures == before);
        }
        System.out.println("SessionTest passed");
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("L4 lifecycle invariant failed");
    }
}
