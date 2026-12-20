package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.NearestVisibleLivingEntities;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.Villager;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** Exercise the actual sensor, including both memory writes, in a separate batch and chunk section. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class LiveGameTest {
    @GameTest(batch = "zz_live", template = "test_room", timeoutTicks = 120)
    public static void sensorReplay(GameTestHelper test) {
        new Replay(test).step(0);
    }

    private static long counter(String name) {
        String stats = LiveSort.stats();
        var matcher = Pattern.compile("\\b" + name + "=(\\d+)\\b").matcher(stats);
        if (!matcher.find()) throw new IllegalStateException("Missing counter " + name + " in " + stats);
        return Long.parseLong(matcher.group(1));
    }

    private static final class Replay extends NearestLivingEntitySensor<Villager> {
        private static final int Y = 184;
        private final GameTestHelper test;
        private final ServerLevel level;
        private final Villager observer;
        private final int x, z;
        private final ArrayList<ArmorStand> stands = new ArrayList<>();
        private final boolean live = LiveSort.stats().contains("live=true");
        private final long applied = live ? counter("applied") : 0;
        private List<LivingEntity> oldMemory = List.of();
        private List<LivingEntity> oldOrder = List.of();
        private NearestVisibleLivingEntities oldVisible;
        private int comparisons;

        Replay(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            var origin = test.absolutePos(BlockPos.ZERO);
            x = origin.getX() & ~15;
            z = origin.getZ() & ~15;
            observer = new Villager(EntityType.VILLAGER, level);
        }

        void step(int tick) {
            try {
                switch (tick) {
                    case 0 -> {
                        boolean disabled = Boolean.getBoolean("paralleltick.deepProfile")
                                || Boolean.getBoolean("paralleltick.disableLive");
                        test.assertTrue(!disabled || !live, LiveSort.stats());
                        observer.setNoAi(true);
                        observer.setNoGravity(true);
                        observer.setPos(x + 8, Y, z + 8);
                        test.assertTrue(level.addFreshEntity(observer), "Cannot spawn villager");
                        // A permutation of a 12x8 lattice in a single section, with many equal distances.
                        for (int i = 0; i < 96; i++) {
                            int j = i * 37 % 96;
                            add(x + 2.5 + j % 12, z + 1 + 2 * (j / 12));
                        }
                    }
                    case 40 -> {
                        if (live) test.assertTrue(counter("applied") > applied,
                                "Stable replay never used a prediction. " + LiveSort.stats());
                        long before = live ? counter("rejected") : 0;
                        LivingEntity farthest = oldOrder.get(95);
                        farthest.setPos(x + 8.125, Y, z + 8);
                        check(tick);
                        test.assertTrue(oldOrder.get(0) == farthest, "Moved target did not become nearest");
                        if (live) test.assertTrue(counter("rejected") > before,
                                "Stale order was not rejected. " + LiveSort.stats());
                        // A second invocation in this very tick, with no net change to list size.
                        test.assertTrue(stands.remove(farthest), "Unknown moved target");
                        farthest.discard();
                        add(x + 0.5, z + 0.5);
                    }
                    case 41 -> observer.setPos(x + 12, Y, z + 4);
                    case 42 -> stands.remove(0).discard();
                    case 43 -> add(x + 14, z + 1);
                    case 44 -> stands.forEach(stand -> stand.setPos(x + 4, Y, z + 4));
                    case 45 -> {
                        // Stable ties must follow the new query order, even with identical coordinates.
                        stands.remove(1).discard();
                        add(x + 4, z + 4);
                    }
                    case 70 -> {
                        while (stands.size() > 1) stands.remove(stands.size() - 1).discard();
                    }
                    case 71 -> stands.remove(0).discard();
                }
                check(tick);
                if (tick < 71) {
                    test.runAfterDelay(1, () -> step(tick + 1));
                } else {
                    cleanup();
                    System.out.println("PT_LIVE calls=" + comparisons + " " + LiveSort.stats());
                    test.succeed();
                }
            } catch (RuntimeException | AssertionError failure) {
                cleanup();
                throw failure;
            }
        }

        private void add(double px, double pz) {
            var stand = new ArmorStand(EntityType.ARMOR_STAND, level);
            stand.setNoGravity(true);
            stand.setPos(px, Y, pz);
            test.assertTrue(level.addFreshEntity(stand), "Cannot spawn armor stand");
            stands.add(stand);
        }

        private void check(int tick) {
            var bounds = observer.getBoundingBox().inflate(radiusXZ(), radiusY(), radiusXZ());
            var reference = level.getEntitiesOfClass(LivingEntity.class, bounds,
                    target -> target != observer && target.isAlive());
            test.assertTrue(reference.size() == stands.size() && reference.containsAll(stands),
                    "Unexpected candidate set at tick " + tick);
            // The oracle is an ordinary stable Java sort outside the mixin target.
            reference.sort(Comparator.comparingDouble(observer::distanceToSqr));
            super.doTick(level, observer);
            var brain = observer.getBrain();
            var memory = brain.getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES);
            test.assertTrue(memory.isEmpty() == reference.isEmpty(), "Wrong memory presence at tick " + tick);
            var current = memory.orElse(List.of());
            var visible = brain.getMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES).orElseThrow();
            test.assertTrue(visible != oldVisible, "Visibility memory was not refreshed at tick " + tick);
            test.assertTrue(current != oldMemory, "Reused an old memory list at tick " + tick);
            test.assertTrue(oldMemory.equals(oldOrder), "Previous memory mutated at tick " + tick);
            test.assertTrue(current.size() == reference.size(), "Wrong target count at tick " + tick);
            for (int i = 0; i < current.size(); i++) {
                if (current.get(i) != reference.get(i)) {
                    throw new IllegalStateException("Sensor order differs at tick " + tick + " rank " + i);
                }
            }
            oldMemory = current;
            oldVisible = visible;
            oldOrder = List.copyOf(reference);
            comparisons++;
        }

        private void cleanup() {
            stands.forEach(ArmorStand::discard);
            observer.discard();
        }
    }
}
