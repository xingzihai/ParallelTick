package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.Villager;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** Change the peers after submission until the policy backs off, then allow fresh probes. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class PolicyGameTest {
    // 399 candidates keeps the policy history separate from CohortGameTest.
    private static final int STANDS = 384, OBSERVERS = 16, TICKS = 64;
    private static final int CANDIDATES = STANDS + OBSERVERS - 1;

    @GameTest(batch = "zzzz_policy", template = "test_room", timeoutTicks = 100)
    public static void staleThenStable(GameTestHelper test) {
        new Trial(test).run(0);
    }

    private static long counter(String stats, String name) {
        var m = Pattern.compile("\\b" + name + "=(\\d+)\\b").matcher(stats);
        if (!m.find()) throw new AssertionError("Missing " + name + " in " + stats);
        return Long.parseLong(m.group(1));
    }

    private static final class Trial extends NearestLivingEntitySensor<Villager> {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final int x, z;
        private final List<ArmorStand> stands = new ArrayList<>();
        private final List<Villager> peers = new ArrayList<>();
        private String baseline;
        private boolean adaptive, recovering;
        private int checks;

        Trial(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            var pos = test.absolutePos(BlockPos.ZERO);
            x = pos.getX() & ~15;
            z = pos.getZ() & ~15;
        }

        private void setup() {
            for (int i = 0; i < STANDS; i++) {
                var stand = new ArmorStand(EntityType.ARMOR_STAND, level);
                stand.setNoGravity(true);
                stand.setPos(x + .5 + i % 16, 262 + 2 * (i / 256), z + .5 + (i / 16) % 16);
                test.assertTrue(level.addFreshEntity(stand), "Policy target spawn");
                stands.add(stand);
            }
            for (int i = 0; i < OBSERVERS; i++) {
                var v = new Villager(EntityType.VILLAGER, level);
                v.setNoAi(true);
                v.setNoGravity(true);
                peers.add(v);
                move(i, 0);
                test.assertTrue(level.addFreshEntity(v), "Policy observer spawn");
            }
        }

        private void move(int i, int tick) {
            peers.get(i).setPos(x + 1 + 2 * ((i + tick * 3) & 7), 260, z + 4 + 4 * (i / 8));
        }

        private void check(int index) {
            var v = peers.get(index);
            var box = v.getBoundingBox().inflate(radiusXZ(), radiusY(), radiusXZ());
            var expected = level.getEntitiesOfClass(LivingEntity.class, box, e -> e != v && e.isAlive());
            expected.sort(Comparator.comparingDouble(v::distanceToSqr));
            super.doTick(level, v);
            var actual = v.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
            test.assertTrue(expected.size() == CANDIDATES && actual.size() == CANDIDATES, "Policy membership");
            for (int k = 0; k < CANDIDATES; k++) {
                if (actual.get(k) != expected.get(k)) throw new AssertionError("Policy order " + checks + "/" + k);
            }
            checks++;
        }

        private long delta(String stats, String key) {
            return counter(stats, key) - counter(baseline, key);
        }

        void run(int tick) {
            try {
                if (tick == 0) setup();
                // The first two calls per observer seed the layout and prove full reorder work.
                boolean invalidate = tick >= 2 && !recovering;
                move(0, tick);
                if (invalidate) check(0); // The snapshot still sees peers in their previous positions.
                for (int i = 1; i < OBSERVERS; i++) move(i, tick);
                for (int i = invalidate ? 1 : 0; i < OBSERVERS; i++) check(i);

                if (tick == 1) {
                    baseline = LiveSort.stats();
                    adaptive = baseline.contains("policy=adaptive");
                }
                if (invalidate) {
                    String stats = LiveSort.stats();
                    test.assertTrue(delta(stats, "parallelUsed") == 0, "Stale policy result adopted");
                    // Queue pressure may prevent a batch. Keep invalidating until the first backoff.
                    recovering = adaptive ? delta(stats, "policyBackoff") > 0 : tick >= 4;
                    if (adaptive && recovering) {
                        test.assertTrue(delta(stats, "batches") >= 3 || (delta(stats, "stalePauses") > 0
                                && delta(stats, "invalid") >= 4), "Unexplained early backoff");
                        test.assertTrue(delta(stats, "invalid") + delta(stats, "late") > 0, "No stale result rejected");
                    }
                }
                if (tick + 1 < TICKS) test.runAfterDelay(1, () -> run(tick + 1));
                else {
                    verify();
                    cleanup();
                    test.succeed();
                }
            } catch (RuntimeException | AssertionError failure) {
                cleanup();
                throw failure;
            }
        }

        private void verify() {
            String after = LiveSort.stats();
            long backoff = delta(after, "policyBackoff"), skip = delta(after, "policySkip");
            long probe = delta(after, "policyProbe"), resume = delta(after, "policyResume");
            long invalid = delta(after, "invalid"), late = delta(after, "late");
            long orders = delta(after, "budgetOrder"), lanes = delta(after, "budgetLanes");
            test.assertTrue(orders == delta(after, "batches") && lanes >= orders
                    && lanes <= orders * counter(after, "workerLimit"), "Order budget " + after);
            System.out.println("PT_BUDGET_ORDER live=" + adaptive + " orders=" + orders + " lanes=" + lanes + " mismatches=0");
            test.assertTrue(checks == OBSERVERS * TICKS && counter(after, "faults") == 0, after);
            if (adaptive) {
                test.assertTrue(recovering && backoff > 0 && skip > 0 && probe > 0, "Policy never probed " + after);
            } else {
                test.assertTrue(backoff == 0 && skip == 0 && probe == 0 && resume == 0
                        && invalid == 0 && late == 0 && delta(after, "submitted") == 0, "Inactive policy " + after);
            }
            System.out.println("PT_ADAPT checks=" + checks + " live=" + after.contains("live=true")
                    + " policyBackoff=" + backoff + " policySkip=" + skip + " policyProbe=" + probe
                    + " policyResume=" + resume + " invalid=" + invalid + " late=" + late
                    + " faults=0 mismatches=0");
        }

        private void cleanup() {
            peers.forEach(Villager::discard);
            stands.forEach(ArmorStand::discard);
        }
    }
}
