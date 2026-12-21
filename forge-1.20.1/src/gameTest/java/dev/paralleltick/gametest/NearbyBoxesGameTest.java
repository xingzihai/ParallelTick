package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import dev.paralleltick.forge.NearbyBoxes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;

/** Independent, actual world queries verify every accepted and fallback row. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class NearbyBoxesGameTest {
    @GameTest(batch = "nearby_boxes", template = "test_room", timeoutTicks = 100)
    public static void orderedOverlaps(GameTestHelper test) {
        new Trial(test).start();
    }

    private static final class Trial {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final int x, z;
        private final NearbyBoxes work = new NearbyBoxes(2);
        private final List<ArmorStand> spawned = new ArrayList<>();
        private final List<AABB> queries = new ArrayList<>();
        private final AABB region;
        private boolean live;
        private long captureNs, resolveNs, directNs;
        private int retries;
        private AABB originalSecond;

        Trial(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            BlockPos pos = test.absolutePos(BlockPos.ZERO);
            x = pos.getX() & ~15;
            z = pos.getZ() & ~15;
            region = new AABB(x + 1, 197, z + 1, x + 15, 203, z + 15);
        }

        private void spawn(double dx, double dz) {
            var e = new ArmorStand(EntityType.ARMOR_STAND, level);
            e.setNoGravity(true);
            e.setPos(x + dx, 198, z + dz);
            test.assertTrue(level.addFreshEntity(e), "Occupancy spawn");
            spawned.add(e);
        }

        void start() {
            try {
                for (int i = 0; i < 192; i++) spawn(2 + (i % 16) * .75, 2 + (i / 16));
                spawn(16.75, 8); // Enter from the neighboring chunk.
                for (int i = 0; i < 64; i++) {
                    double a = x + 1.5 + (i % 8) * 1.5, b = z + 1.5 + (i / 8) * 1.5;
                    queries.add(new AABB(a, 198, b, a + 1.5, 201, b + 1.5));
                }
                queries.set(0, new AABB(x + 1, 198, z + 1, spawned.get(0).getBoundingBox().minX, 200, z + 3));
                var server = level.getServer();
                var source = server.createCommandSourceStack().withLevel(level)
                        .withPosition(new Vec3(x + 8, 199, z + 8)).withPermission(4).withSuppressedOutput();
                live = LiveSort.stats().startsWith("live=true ")
                        && !Boolean.getBoolean("paralleltick.serial") && !Boolean.getBoolean("paralleltick.testVeto");
                long before = LiveSort.backgroundLanes(server);
                int started = server.getCommands().performPrefixedCommand(source, "paralleltick boxes");
                test.assertTrue(started == (live ? 1 : 0), "Diagnostic permission or live veto");
                long issued = LiveSort.backgroundLanes(server) - before;
                test.assertTrue(live ? issued >= 1 && issued <= 2 : issued == 0, "Shared command lanes " + issued);
                test.assertTrue(server.getCommands().performPrefixedCommand(source, "paralleltick boxes") == 0,
                        "Concurrent survey");
                phase(0, 0);
            } catch (RuntimeException | Error ex) {
                close();
                throw ex;
            }
        }

        private void phase(int index, int attempt) {
            // Restore the exact grid after the intentional stale-query test.
            if (index == 4) queries.set(1, originalSecond);
            long captureStart = System.nanoTime();
            var prediction = work.submit(level, region, queries);
            long capture = System.nanoTime() - captureStart;
            test.assertTrue(prediction != null, "Rejected scheduled collision batch");
            if (index == 0 && attempt == 0) {
                var second = work.submit(level, region, queries);
                test.assertTrue(second == null, "Expected busy");
                check(work.resolve(second, level, region, queries), NearbyBoxes.Outcome.UNAVAILABLE);
            }
            switch (index) {
                case 1 -> spawned.get(1).setPos(x + 9, 198, z + 7);
                case 2 -> {
                    var old = spawned.get(191);
                    old.discard();
                    spawn(old.getX() - x, old.getZ() - z);
                }
                case 3 -> originalSecond = queries.set(1, queries.get(1).move(0, 0, .1));
                case 4 -> spawned.get(192).setPos(x + 8, 198, z + 8);
                default -> { }
            }
            poll(index, prediction, capture, attempt, index == 5 ? 3 : 1);
        }

        private void poll(int index, NearbyBoxes.Prediction prediction, long capture, int attempt, int delay) {
            test.runAfterDelay(delay, () -> {
                try {
                    boolean valid = index == 0 || index == 6;
                    // The headless server may run ticks faster than wall-clock.
                    // Never extend the production deadline. Relaunch unchanged
                    // fixtures, or let intentionally stale work finish to test rejection.
                    if (!prediction.ready() && attempt < 6) {
                        retries++;
                        if (valid) {
                            work.discard(prediction);
                            phase(index, attempt + 1);
                        } else {
                            poll(index, prediction, capture, attempt + 1, 1);
                        }
                        return;
                    }
                    long resolveStart = System.nanoTime();
                    var result = work.resolve(prediction, level, region, queries);
                    long resolve = System.nanoTime() - resolveStart;
                    if (valid) {
                        captureNs += capture;
                        resolveNs += resolve;
                    }
                    check(result, valid ? NearbyBoxes.Outcome.ACCEPTED : NearbyBoxes.Outcome.STALE);
                    if (index < 6) phase(index + 1, 0);
                    else {
                        close();
                        int reused = prediction.reusedBodies();
                        test.assertTrue(reused > 0 && reused < result.bodies(), "Expected a partial index update");
                        System.out.println("PT_INDEX reused=" + reused + " bodies=" + result.bodies() + " mismatches=0");
                        System.out.println("PT_BOX_RETRIES count=" + retries);
                        System.out.println("PT_BOX_COST accepted=2 captureNs=" + captureNs
                                + " resolveNs=" + resolveNs + " directNs=" + directNs);
                        System.out.println("PT_BOXES workers=2 accepted=2 stale=5 busy=1 queries=512 mismatches=0 command=" + live);
                        test.succeed();
                    }
                } catch (RuntimeException | Error ex) {
                    close();
                    throw ex;
                }
            });
        }

        private void check(NearbyBoxes.Result result, NearbyBoxes.Outcome expected) {
            test.assertTrue(result.outcome() == expected, "Expected " + expected + " got " + result.outcome());
            test.assertTrue(result.workers() == (expected == NearbyBoxes.Outcome.ACCEPTED ? 2 : 0), "Contributors");
            test.assertTrue(result.rows().size() == 64 && result.rows().get(0).isEmpty(), "Edge contact");
            List<List<LivingEntity>> references = new ArrayList<>(queries.size());
            long directStart = System.nanoTime();
            for (AABB q : queries) references.add(level.getEntitiesOfClass(LivingEntity.class, q));
            if (expected == NearbyBoxes.Outcome.ACCEPTED) directNs += System.nanoTime() - directStart;
            for (int i = 0; i < queries.size(); i++) {
                var reference = references.get(i);
                var row = result.rows().get(i);
                test.assertTrue(reference.size() == row.size(), "Missing member " + i);
                for (int j = 0; j < row.size(); j++) {
                    if (reference.get(j) != row.get(j)) throw new AssertionError("Reference order " + i + "/" + j);
                }
            }
        }

        private void close() {
            work.close();
            for (var e : spawned) if (!e.isRemoved()) e.discard();
        }
    }
}
