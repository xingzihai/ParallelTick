package dev.paralleltick.core.navigation;

import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import java.util.Objects;

/**
 * One batch's version of a 16 x 16 route plane. Keep this object on the
 * producer side. Only its immutable numeric surface goes to route workers.
 * Identity keys are rejection hints, never evidence that no write occurred.
 */
public final class TerrainRevision {
    /** Cell order is Z-major. Layers 0..3 run from floor to upper clearance. */
    @FunctionalInterface
    public interface Reader<T> { T read(int cell, int layer); }

    @FunctionalInterface
    public interface Walkable<T> { boolean test(T floor, T feet, T head, T above); }

    private final Thread owner = Thread.currentThread();
    private final Object level, chunk, lower, upper;
    private final Object[] states = new Object[1024];
    private final Surface surface;
    private final Reader<?> reader;
    private volatile boolean retired;

    /**
     * Keys and block states must be stable object identities, never hashes or coordinates.
     * The reader stays bound to this exact plane and must return live states, not cached values.
     */
    public <T> TerrainRevision(Object level, Object chunk, Object lower, Object upper,
                              int x, int y, int z, Reader<T> reader, Walkable<T> walkable) {
        this.reader = Objects.requireNonNull(reader);
        this.level = Objects.requireNonNull(level);
        this.chunk = Objects.requireNonNull(chunk);
        this.lower = Objects.requireNonNull(lower);
        this.upper = Objects.requireNonNull(upper);
        byte[] cells = new byte[256];
        for (int i = 0; i < cells.length; i++) {
            T floor = Objects.requireNonNull(reader.read(i, 0));
            T feet = Objects.requireNonNull(reader.read(i, 1));
            T head = Objects.requireNonNull(reader.read(i, 2));
            T above = Objects.requireNonNull(reader.read(i, 3));
            int j = 4 * i;
            states[j] = floor;
            states[j+1] = feet;
            states[j+2] = head;
            states[j+3] = above;
            if (walkable.test(floor, feet, head, above)) cells[i] = 1;
        }
        surface = new Surface(0, x, y, z, 16, 16, cells);
    }

    /** The initial sample, not proof that a prediction is still current. */
    public Surface sample() { return surface; }

    /** Invalidate even if the same chunk object is later put back. */
    public void unloaded(Object removed) {
        if (chunk == removed) retired = true;
    }

    public void retire() { retired = true; }

    /**
     * Re-read from the exact same origin on the owner thread. On failure,
     * retire permanently, even if a later observation sees a rollback.
     */
    public Surface verify(Object level, Object chunk, Object lower, Object upper) {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong terrain owner");
        if (retired || this.level != level || this.chunk != chunk || this.lower != lower || this.upper != upper) {
            retire();
            return null;
        }
        try {
            for (int i = 0, j = 0; j < states.length; i++, j += 4) {
                if (states[j] != reader.read(i, 0) || states[j+1] != reader.read(i, 1)
                        || states[j+2] != reader.read(i, 2) || states[j+3] != reader.read(i, 3)) {
                    retire();
                    return null;
                }
            }
        } catch (RuntimeException | Error failure) {
            retire();
            throw failure;
        }
        return retired ? null : surface;
    }
}
