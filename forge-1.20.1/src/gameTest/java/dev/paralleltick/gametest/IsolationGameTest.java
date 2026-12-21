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

/** Interleaved equal-size groups share a bucket but no entities. C has its own size bucket. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class IsolationGameTest {
    private static final int OBSERVERS = 16, TICKS = 64;

    @GameTest(batch = "zzzzz_isolation", template = "test_room", timeoutTicks = 80)
    public static void interleavedGroups(GameTestHelper test) {
        new Trial(test).step(0);
    }

    private static long counter(String stats, String key) {
        var m = Pattern.compile("\\b" + key + "=(\\d+)\\b").matcher(stats);
        if (!m.find()) throw new AssertionError("Missing " + key + " in " + stats);
        return Long.parseLong(m.group(1));
    }

    private static final class Trial extends NearestLivingEntitySensor<Villager> {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final int x, z;
        private final Group a = new Group(180, 192), b = new Group(228, 192), c = new Group(276, 300);
        private boolean previousAB;
        private int checks, abBackoff, cWhileSkipped;
        private long probeJobs;
        private boolean staleProbe;
        private String baseline;

        Trial(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            BlockPos origin = test.absolutePos(BlockPos.ZERO);
            x = origin.getX() & ~15;
            z = origin.getZ() & ~15;
        }

        private final class Group {
            final int y, targets;
            final List<Villager> peers = new ArrayList<>();
            final List<ArmorStand> stands = new ArrayList<>();

            Group(int y, int targets) {
                this.y = y;
                this.targets = targets;
            }

            void spawn() {
                for (int i = 0; i < targets; i++) {
                    var stand = new ArmorStand(EntityType.ARMOR_STAND, level);
                    stand.setNoGravity(true);
                    stand.setPos(x + .5 + i % 16, y + 2 + 2 * (i / 256), z + .5 + (i / 16) % 16);
                    test.assertTrue(level.addFreshEntity(stand), "Isolation target spawn");
                    stands.add(stand);
                }
                for (int i = 0; i < OBSERVERS; i++) {
                    var v = new Villager(EntityType.VILLAGER, level);
                    v.setNoAi(true);
                    v.setNoGravity(true);
                    peers.add(v);
                    move(i, 0);
                    test.assertTrue(level.addFreshEntity(v), "Isolation observer spawn");
                }
            }

            void move(int i, int tick) {
                peers.get(i).setPos(x + 1 + 2 * ((i + tick * 3) & 7), y, z + 4 + 4 * (i / 8));
            }

            void cleanup() {
                peers.forEach(Villager::discard);
                stands.forEach(ArmorStand::discard);
            }
        }

        private void check(Group group, int index) {
            var v = group.peers.get(index);
            var box = v.getBoundingBox().inflate(radiusXZ(), radiusY(), radiusXZ());
            var expected = level.getEntitiesOfClass(LivingEntity.class, box, e -> e != v && e.isAlive());
            expected.sort(Comparator.comparingDouble(v::distanceToSqr));
            super.doTick(level, v);
            var actual = v.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
            test.assertTrue(expected.size() == group.targets + OBSERVERS - 1 && actual.size() == expected.size(),
                    "Isolation membership at " + checks);
            for (int k = 0; k < expected.size(); k++) {
                if (expected.get(k) != actual.get(k)) throw new AssertionError("Isolation order " + checks + "/" + k);
            }
            checks++;
        }

        private void frame(int tick) {
            String before = LiveSort.stats();
            boolean stale = tick >= 2 && abBackoff == 0 && (before.contains("policy=adaptive") || tick < 5);
            for (int i = 0; i < OBSERVERS; i++) {
                if (!stale || i == 0) a.move(i, tick);
                b.move(i, tick);
                c.move(i, tick);
            }

            // The first eligible call also accounts for the prior frame. Attribute backoff
            // only to an A/B frame, never to a previous C submission.
            check(a, 0);
            String first = LiveSort.stats();
            if (previousAB && counter(first, "policyBackoff") > counter(before, "policyBackoff")) {
                abBackoff++;
                if (counter(first, "stalePauses") > counter(before, "stalePauses")) staleProbe = true;
            }
            if (!stale && abBackoff > 0 && counter(first, "policyProbe") > counter(before, "policyProbe")) {
                probeJobs = counter(first, "submitted") - counter(before, "submitted");
                test.assertTrue(probeJobs == 12 || (staleProbe && probeJobs == 8),
                        "Unexpected probe after identity filtering");
            }

            if (stale) for (int i = 1; i < OBSERVERS; i++) a.move(i, tick);
            // Preserve A0 B0 A1 B1 ... in LRU order. Truncating to twelve before the
            // snapshot check would leave just six eligible peers in the next A probe.
            check(b, 0);
            for (int i = 1; i < OBSERVERS; i++) {
                check(a, i);
                check(b, i);
            }
            String middle = LiveSort.stats();
            previousAB = counter(middle, "submitted") > counter(before, "submitted");
            if (stale && counter(first, "submitted") > counter(before, "submitted"))
                test.assertTrue(counter(middle, "parallelUsed") == counter(before, "parallelUsed"),
                        "Stale A prediction adopted");
            long skips = counter(middle, "policySkip") - counter(before, "policySkip");
            test.assertTrue(skips <= 1, "Cooling bucket counted once per observer instead of once per tick");
            boolean skipped = !previousAB && abBackoff > 0 && skips == 1;

            for (int i = 0; i < OBSERVERS; i++) check(c, i);
            String after = LiveSort.stats();
            if (skipped && counter(after, "submitted") > counter(middle, "submitted")) cWhileSkipped++;
            test.assertTrue(counter(after, "batches") - counter(before, "batches") <= 1, "Two batches in one tick");
        }

        void step(int tick) {
            try {
                if (tick == 0) {
                    a.spawn();
                    b.spawn();
                    c.spawn();
                    baseline = LiveSort.stats();
                }
                frame(tick);
                if (tick + 1 < TICKS) test.runAfterDelay(1, () -> step(tick + 1));
                else {
                    String after = LiveSort.stats();
                    test.assertTrue(checks == TICKS * OBSERVERS * 3 && counter(after, "faults") == 0, after);
                    if (baseline.contains("policy=adaptive")) {
                        test.assertTrue(abBackoff > 0 && (probeJobs == 12 || (staleProbe && probeJobs == 8)) && cWhileSkipped > 0,
                                "Isolation failed backoff=" + abBackoff + " probeJobs=" + probeJobs
                                        + " cWhileSkipped=" + cWhileSkipped + " " + after);
                    } else {
                        test.assertTrue(abBackoff == 0 && probeJobs == 0 && cWhileSkipped == 0
                                && counter(after, "submitted") == counter(baseline, "submitted"), "Inactive policy");
                    }
                    System.out.println("PT_ISOLATION checks=" + checks + " live=" + after.contains("live=true")
                            + " abBackoff=" + abBackoff + " probeJobs=" + probeJobs
                            + " staleProbe=" + staleProbe + " cWhileSkipped=" + cWhileSkipped + " faults=0 mismatches=0");
                    cleanup();
                    test.succeed();
                }
            } catch (RuntimeException | AssertionError failure) {
                cleanup();
                throw failure;
            }
        }

        private void cleanup() {
            a.cleanup();
            b.cleanup();
            c.cleanup();
        }
    }
}
