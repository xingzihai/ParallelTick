package dev.paralleltick.core.navigation;

import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

public final class TerrainRevisionTest {
    // Equal values with deliberately colliding hash codes must still have distinct identities.
    private record Key(int n) { @Override public int hashCode() { return 0; } }
    private static final Key GROUND = new Key(0);
    private static final Key AIR = new Key(1);

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Terrain revision invariant");
    }

    private static final class Plane implements TerrainRevision.Reader<Key> {
        final Key[] keys = {new Key(2), new Key(3), new Key(4), new Key(5)};
        final Key[] blocks = new Key[1024];
        int reads;
        boolean fail;
        TerrainRevision unloadOnLast;

        Plane() {
            Arrays.setAll(blocks, i -> (i & 3) == 0 ? GROUND : AIR);
        }

        @Override public Key read(int cell, int layer) {
            reads++;
            if (fail) throw new IllegalArgumentException("Read failure");
            if (unloadOnLast != null && cell == 255 && layer == 3) unloadOnLast.unloaded(keys[1]);
            return blocks[cell * 4 + layer];
        }

        TerrainRevision capture() {
            return new TerrainRevision(keys[0], keys[1], keys[2], keys[3], -32, 0, 16, this,
                    (floor, feet, head, above) -> floor == GROUND && feet == AIR && head == AIR && above == AIR);
        }

        Surface verify(TerrainRevision v) {
            reads = 0;
            return v.verify(keys[0], keys[1], keys[2], keys[3]);
        }
    }

    private static void changedKeys() {
        for (int i = 0; i < 4; i++) {
            Plane p = new Plane();
            var revision = p.capture();
            Key old = p.keys[i];
            p.keys[i] = new Key(old.n());
            check(p.verify(revision) == null && p.reads == 0);
            p.keys[i] = old;
            check(p.verify(revision) == null && p.reads == 0);
        }
        Plane p = new Plane();
        p.keys[3] = p.keys[2]; // Four layers can also fall within a single section.
        var revision = p.capture();
        revision.unloaded(new Key(3));
        check(p.verify(revision) == revision.sample() && p.reads == 1024);
        revision.unloaded(p.keys[1]);
        check(p.verify(revision) == null && p.reads == 0);
        var reloaded = p.capture();
        check(reloaded.sample() != revision.sample() && p.verify(reloaded) == reloaded.sample());
    }

    private static void allStates() {
        Plane p = new Plane();
        for (int i = 0; i < p.blocks.length; i++) {
            var revision = p.capture();
            Key before = p.blocks[i];
            p.blocks[i] = new Key(before.n());
            check(p.verify(revision) == null && p.reads == i + 1);
            p.blocks[i] = before;
            check(p.verify(revision) == null && p.reads == 0);
        }
        p.blocks[136 * 4 + 1] = GROUND;
        var blocked = p.capture();
        check(!blocked.sample().open(136) && blocked.sample().cell(-24, 0, 24) == 136);
        p.blocks[136 * 4 + 1] = AIR; // A shorter route outside the old path can open.
        check(p.verify(blocked) == null);
        var clear = p.capture();
        for (int i = 0; i < 256; i++) check(clear.sample().open(i));
        for (int i = 0; i < 3; i++) check(p.verify(clear) == clear.sample() && p.reads == 1024);
    }

    private static void failures() throws InterruptedException {
        Plane p = new Plane();
        var v = p.capture();
        AtomicBoolean rejected = new AtomicBoolean();
        Thread other = new Thread(() -> {
            try {
                p.verify(v);
            } catch (IllegalStateException expected) {
                rejected.set(true);
            }
        });
        other.start();
        other.join();
        check(rejected.get() && p.reads == 0);
        p.fail = true;
        try {
            p.verify(v);
            throw new AssertionError("Expected a read failure");
        } catch (IllegalArgumentException expected) {
            check(p.verify(v) == null && p.reads == 0);
        }
        p.fail = false;
        var newer = p.capture();
        p.unloadOnLast = newer;
        check(p.verify(newer) == null && p.reads == 1024);
        check(p.verify(newer) == null && p.reads == 0);
    }

    public static void main(String[] args) throws InterruptedException {
        changedKeys();
        allStates();
        failures();
        System.out.println("TerrainRevisionTest passed 1024 changes, full rereads, unload, rollback, owner, failures");
    }
}
