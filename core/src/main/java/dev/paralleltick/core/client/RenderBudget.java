package dev.paralleltick.core.client;

import java.lang.ref.WeakReference;

/**
 * Advisory only. One local client writes, the integrated server may read.
 * No level, client, or server methods are called across thread boundaries.
 */
public final class RenderBudget {
    private static final long PERIOD = 1_000_000_000L;
    private static final long LIFETIME = 2_500_000_000L;
    private record Pressure(WeakReference<Object> owner, long since) {}
    private static volatile Pressure pressure;

    // Client thread only. A closed server is never retained.
    private static WeakReference<Object> owner;
    private static long last;
    private static int slow;

    private RenderBudget() {}

    /** Use only to skip new speculative work. Never skip simulation or wait for recovery. */
    public static boolean shouldYield(Object server) {
        Pressure signal = pressure;
        return signal != null && active(signal, server, System.nanoTime());
    }

    static boolean shouldYieldAt(Object server, long now) {
        Pressure signal = pressure;
        return signal != null && active(signal, server, now);
    }

    private static boolean active(Pressure signal, Object server, long now) {
        long age = now - signal.since;
        return server != null && signal.owner.refersTo(server) && age >= 0 && age < LIFETIME;
    }

    /** Feed the game's existing FPS counter. No frame timings are recorded here. */
    public static void update(Object integratedServer, int fps, int frameCap) {
        updateAt(integratedServer, fps, frameCap, System.nanoTime());
    }

    static void updateAt(Object server, int fps, int frameCap, long now) {
        if (server == null || fps <= 0 || frameCap <= 0) {
            clear();
            return;
        }
        long elapsed = now - last;
        if (owner == null || !owner.refersTo(server) || elapsed < 0 || elapsed >= LIFETIME) {
            clear();
            owner = new WeakReference<>(server);
            last = now;
            return; // Discard the first value, which may still describe a loading screen.
        }
        if (elapsed < PERIOD) return;
        last = now;
        boolean busy = pressure != null;
        // Require two consecutive low readings, then recover at a higher threshold.
        double threshold = busy ? Math.min(50, frameCap * .9) : Math.min(45, frameCap * .8);
        if (fps >= threshold) {
            slow = 0;
            pressure = null;
        } else if (++slow >= 2) {
            slow = 2;
            pressure = new Pressure(owner, now);
        }
    }

    /** Client thread on disconnect, loss of focus or pause. */
    public static void clear() {
        if (owner == null) return;
        pressure = null;
        owner = null;
        slow = 0;
    }
}
