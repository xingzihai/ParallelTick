package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Natural sensor timers in a fixed population. Never invokes a sensor or writes brain memory. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class NaturalGameTest {
    private record Scene(String name, int villagers, int animals) {}
    private static final Scene[] SCENES = {
            new Scene("village", 12, 0), new Scene("trading", 144, 0), new Scene("farm", 8, 96)
    };
    private static final int TICKS = 60;
    private static final int Y = 244;

    @GameTest(batch = "zz_natural", template = "test_room", timeoutTicks = 230)
    public static void autonomousSensors(GameTestHelper test) {
        new Trial(test).step(0, 0);
    }

    private static long counter(String stats, String key) {
        var m = Pattern.compile("\\b" + key + "=(\\d+)\\b").matcher(stats);
        if (!m.find()) throw new IllegalStateException("Missing " + key + " in " + stats);
        return Long.parseLong(m.group(1));
    }

    private static final class Trial {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final int x, z;
        private final List<BlockPos> floor = new ArrayList<>();
        private final List<Mob> population = new ArrayList<>();
        private final IdentityHashMap<Villager, List<LivingEntity>> previous = new IdentityHashMap<>();
        private int checks, peak;
        private String before;

        Trial(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            var origin = test.absolutePos(BlockPos.ZERO);
            x = origin.getX() & ~15;
            z = origin.getZ() & ~15;
        }

        private void setup(Scene scene) {
            // Keep all bodies in one section, within sensing distance and out of pushing range.
            for (int i = 0; i < 256; i++) {
                var pos = new BlockPos(x + i % 16, Y - 1, z + i / 16);
                test.assertTrue(level.getBlockState(pos).is(Blocks.AIR), "Natural fixture occupied");
                floor.add(pos);
                level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            before = LiveSort.stats();
            checks = peak = 0;
            for (int i = 0; i < scene.villagers + scene.animals; i++) {
                Mob mob;
                if (i < scene.villagers) {
                    var villager = new Villager(EntityType.VILLAGER, level);
                    if (scene.name.equals("trading")) {
                        villager.setVillagerData(villager.getVillagerData()
                                .setProfession(VillagerProfession.LIBRARIAN).setLevel(2));
                        villager.refreshBrain(level);
                    }
                    mob = villager;
                } else {
                    mob = new Cow(EntityType.COW, level);
                }
                mob.setNoGravity(true);
                mob.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
                mob.setPos(x + 1.125 + (i % 12) * 1.25, Y, z + 1.125 + (i / 12) * 1.25);
                test.assertTrue(level.addFreshEntity(mob), "Natural fixture spawn");
                population.add(mob);
            }
        }

        private void observe(Scene scene) {
            int now = 0;
            for (int i = 0; i < population.size(); i++) {
                Mob mob = population.get(i);
                test.assertTrue(mob.isAlive() && !mob.isNoAi()
                        && mob.getX() == x + 1.125 + (i % 12) * 1.25 && mob.getY() == Y
                        && mob.getZ() == z + 1.125 + (i / 12) * 1.25, "Natural fixture moved " + i);
                if (!(mob instanceof Villager v)) continue;
                var actual = v.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElse(null);
                if (actual == null || previous.put(v, actual) == actual) continue;
                var expected = level.getEntitiesOfClass(LivingEntity.class, v.getBoundingBox().inflate(16),
                        e -> e != v && e.isAlive());
                expected.sort(Comparator.comparingDouble(v::distanceToSqr));
                test.assertTrue(expected.size() == population.size() - 1 && actual.size() == expected.size(),
                        "Natural membership changed in " + scene.name);
                for (int k = 0; k < expected.size(); k++) {
                    if (expected.get(k) != actual.get(k))
                        throw new IllegalStateException("Natural order mismatch " + scene.name + "/" + i + "/" + k);
                }
                now++;
            }
            peak = Math.max(peak, now);
            checks += now;
        }

        private void verify(Scene scene) {
            String after = LiveSort.stats();
            boolean live = before.contains("live=true");
            test.assertTrue(live == after.contains("live=true") && counter(after, "faults") == 0, after);
            test.assertTrue(previous.size() == scene.villagers, "Missing natural sensor observations in " + scene.name);
            long applied = counter(after, "applied") - counter(before, "applied");
            long bypass = counter(after, "bypass") - counter(before, "bypass");
            long fallback = counter(after, "fallback") - counter(before, "fallback");
            long submitted = counter(after, "submitted") - counter(before, "submitted");
            long adopted = counter(after, "parallelUsed") - counter(before, "parallelUsed");
            if (live) {
                test.assertTrue(switch (scene.name) {
                    case "village" -> bypass > 0;
                    case "trading" -> applied > 0;
                    default -> fallback > 0; // Cow is outside the exact supported candidate types.
                }, "Unexpected live path for " + scene.name + ": " + after);
            } else {
                test.assertTrue(applied == 0 && bypass == 0 && fallback == 0 && submitted == 0 && adopted == 0,
                        "Inactive session processed natural sensors");
            }
            System.out.println("PT_NATURAL scene=" + scene.name + " ticks=" + TICKS
                    + " villagers=" + scene.villagers + " animals=" + scene.animals
                    + " candidates=" + (population.size() - 1) + " checks=" + checks + " peak=" + peak
                    + " live=" + live + " applied=" + applied + " bypass=" + bypass + " fallback=" + fallback
                    + " submitted=" + submitted + " parallelUsed=" + adopted + " faults=0 mismatches=0");
        }

        private void cleanup() {
            population.forEach(Mob::discard);
            population.clear();
            previous.clear();
            floor.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS));
            floor.clear();
        }

        void step(int index, int age) {
            try {
                Scene scene = SCENES[index];
                if (age == 0) setup(scene);
                else observe(scene);
                if (age < TICKS) {
                    test.runAfterDelay(1, () -> step(index, age + 1));
                } else {
                    verify(scene);
                    cleanup();
                    if (index + 1 < SCENES.length) test.runAfterDelay(1, () -> step(index + 1, 0));
                    else test.succeed();
                }
            } catch (RuntimeException | AssertionError error) {
                cleanup();
                throw error;
            }
        }
    }
}
