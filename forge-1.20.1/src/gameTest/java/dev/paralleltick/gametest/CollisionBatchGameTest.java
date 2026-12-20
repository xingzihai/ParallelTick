package dev.paralleltick.gametest;

import dev.paralleltick.gametest.BoxBatch.Box;
import dev.paralleltick.gametest.BoxBatch.Input;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Test-only. Revalidate the entire ordered region, including objects absent at capture. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class CollisionBatchGameTest {
    private static Box numeric(AABB a) {
        return new Box(a.minX, a.minY, a.minZ, a.maxX, a.maxY, a.maxZ);
    }

    private static boolean identical(List<ArmorStand> a, List<ArmorStand> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (a.get(i) != b.get(i)) return false;
        return true;
    }

    private record Capture(List<ArmorStand> ids, Input data) {
        static Capture read(ServerLevel level, AABB region, List<AABB> queries) {
            var ids = List.copyOf(level.getEntitiesOfClass(ArmorStand.class, region));
            var data = new Input(ids.stream().map(e -> numeric(e.getBoundingBox())).toList(),
                    queries.stream().map(CollisionBatchGameTest::numeric).toList());
            if (!data.queries().stream().allMatch(numeric(region)::contains)) {
                throw new IllegalArgumentException("Query outside snapshot");
            }
            return new Capture(ids, data);
        }

        boolean matches(Capture now) {
            return identical(ids, now.ids) && data.equals(now.data);
        }
    }

    private static ExecutorService worker(String name) {
        return Executors.newSingleThreadExecutor(task -> {
            var thread = new Thread(task, "ParallelTick-batch-test-" + name);
            thread.setDaemon(true);
            return thread;
        });
    }

    @GameTest(batch = "collision_batch", template = "test_room", timeoutTicks = 200)
    public static void staleBatch(GameTestHelper test) {
        new Trial(test).start();
    }

    private static final class Trial {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final int x, z;
        private final AABB broad;
        private final List<ArmorStand> spawned = new ArrayList<>();
        private final List<AABB> queries = new ArrayList<>();
        private final ExecutorService left = worker("A"), right = worker("B");

        Trial(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            var pos = test.absolutePos(BlockPos.ZERO);
            x = pos.getX() & ~15;
            z = pos.getZ() & ~15;
            broad = new AABB(x + 1, 209, z + 1, x + 15, 214, z + 15);
        }

        private ArmorStand spawn(double dx, double dz) {
            var e = new ArmorStand(EntityType.ARMOR_STAND, level);
            e.setNoGravity(true);
            e.setPos(x + dx, 210, z + dz);
            test.assertTrue(level.addFreshEntity(e), "Cannot spawn fixture");
            spawned.add(e);
            return e;
        }

        private void close() {
            left.shutdownNow();
            right.shutdownNow();
            for (var entity : spawned) if (!entity.isRemoved()) entity.discard();
        }

        void start() {
            try {
                for (int i = 0; i < 256; i++) spawn(2 + (i % 16) * 0.75, 2 + (i / 16) * 0.75);
                spawn(15.75, 8);
                for (int i = 0; i < 128; i++) {
                    double cx = x + 1.5 + (i % 16) * 0.75, cz = z + 1.5 + (i / 16) * 1.5;
                    queries.add(new AABB(cx, 210, cz, cx + 1.5, 212, cz + 1.5));
                }
                queries.set(0, new AABB(x + 1, 210, z + 1, spawned.get(0).getBoundingBox().minX, 212, z + 4));
                phase(0);
            } catch (RuntimeException | Error ex) {
                close();
                throw ex;
            }
        }

        private void phase(int index) {
            var saved = Capture.read(level, broad, queries);
            test.assertTrue(saved.ids.size() == (index >= 5 ? 257 : 256), "Missing bodies");
            var pending = BoxBatch.submit(saved.data, left, right);
            switch (index) {
                case 1 -> spawned.get(1).setPos(x + 9, 210, z + 7);
                case 2 -> {
                    var old = spawned.get(255);
                    old.discard();
                    spawn(old.getX() - x, old.getZ() - z);
                }
                case 3 -> queries.set(1, queries.get(1).move(1, 0, 0));
                case 4 -> spawned.get(256).setPos(x + 4, 210, z + 4);
                default -> { }
            }
            poll(index, saved, pending, 0);
        }

        private void poll(int index, Capture saved, CompletableFuture<BitSet[]> pending, int attempts) {
            test.runAfterDelay(1, () -> {
                try {
                    if (!pending.isDone() && attempts < 20) {
                        poll(index, saved, pending, attempts + 1);
                        return;
                    }
                    BitSet[] hits = pending.getNow(null);
                    test.assertTrue(hits != null && hits[0].isEmpty(), "Late result or touching edge accepted");
                    var now = Capture.read(level, broad, queries);
                    boolean valid = saved.matches(now);
                    test.assertTrue(valid == (index == 0 || index == 5), "Invalid reuse at phase " + index);
                    for (int i = 0; i < queries.size(); i++) {
                        AABB query = queries.get(i);
                        List<ArmorStand> actual;
                        if (valid) {
                            actual = hits[i].stream().mapToObj(now.ids::get).toList();
                        } else {
                            actual = level.getEntitiesOfClass(ArmorStand.class, query);
                        }
                        var expected = level.getEntitiesOfClass(ArmorStand.class, query);
                        test.assertTrue(identical(actual, expected), "Mismatch at " + index + "/" + i);
                    }
                    if (index < 5) phase(index + 1);
                    else {
                        close();
                        System.out.println("PT_BATCH workers=2 batches=6 accepted=2 stale=4 queries=768 mismatches=0");
                        test.succeed();
                    }
                } catch (RuntimeException | Error ex) {
                    close();
                    throw ex;
                }
            });
        }
    }
}
