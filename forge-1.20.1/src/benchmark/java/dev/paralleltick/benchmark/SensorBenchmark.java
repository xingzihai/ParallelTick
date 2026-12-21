package dev.paralleltick.benchmark;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.Villager;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Comparator;
import java.util.Locale;

@GameTestHolder("ptbenchmark")
@PrefixGameTestTemplate(false)
public final class SensorBenchmark {
    static final class Sensor extends NearestLivingEntitySensor<Villager> {
        void measure(ServerLevel level, Villager villager) {
            super.doTick(level, villager);
        }
    }

    private static void checkHook(GameTestHelper test, Class<?> target, String suffix) {
        long matches = java.util.Arrays.stream(target.getDeclaredMethods())
                .filter(method -> method.getName().contains("paralleltick$"+suffix)).count();
        test.assertTrue(matches == 1, "Missing or duplicated " + target.getName() + "." + suffix);
    }

    @GameTest(template = "test_room", timeoutTicks = 45000)
    public static void compare(GameTestHelper test) {
        var level = test.getLevel();
        var rules = level.getGameRules();
        rules.getRule(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING).set(false, level.getServer());
        rules.getRule(net.minecraft.world.level.GameRules.RULE_WEATHER_CYCLE).set(false, level.getServer());
        String mode = System.getProperty("paralleltick.benchmarkVariant");
        long hooks = 0;
        for (Class<?> target : List.of(ServerLevel.class, net.minecraft.world.entity.Mob.class,
                net.minecraft.world.entity.LivingEntity.class, net.minecraft.world.level.pathfinder.PathFinder.class,
                NearestLivingEntitySensor.class)) {
            hooks += java.util.Arrays.stream(target.getDeclaredMethods())
                    .filter(method -> method.getName().contains("paralleltick$")).count();
        }
        long wanted = switch (mode) {
            case "current", "previous" -> 1L;
            case "off", "forge" -> 0L;
            default -> throw new IllegalArgumentException("Unexpected benchmark mode " + mode);
        };
        long redirects = java.util.Arrays.stream(NearestLivingEntitySensor.class.getDeclaredMethods())
                .filter(method -> method.getName().contains("paralleltick$rank")).count();
        test.assertTrue(redirects == wanted, "Unexpected active sort hooks: " + redirects + " in " + mode);
        if ("current".equals(mode)) {
            checkHook(test, NearestLivingEntitySensor.class, "nearby");
            for (String name : List.of("changed", "positive", "accept"))
                checkHook(test, net.minecraft.world.entity.LivingEntity.class, name);
            wanted += 4;
            if (!System.getProperty("paralleltick.benchmarkVersion").startsWith("1.1.")) {
                checkHook(test, net.minecraft.world.entity.LivingEntity.class, "pushQuery");
                if (System.getProperty("paralleltick.benchmarkVersion").equals("1.3.0"))
                    checkHook(test, net.minecraft.world.entity.ai.Brain.class, "running");
                checkHook(test, net.minecraft.world.level.entity.EntitySectionStorage.class, "visit");
                checkHook(test, net.minecraft.world.entity.ai.village.poi.PoiManager.class, "columns");
                wanted++;
            }
        }
        test.assertTrue(hooks == wanted, "Unexpected observer hooks: " + hooks + " in " + mode);
        var mod = net.minecraftforge.fml.ModList.get().getModContainerById("paralleltick");
        if ("forge".equals(mode)) test.assertTrue(mod.isEmpty(), "Forge control contains ParallelTick");
        else test.assertTrue(mod.orElseThrow().getModInfo().getVersion().toString().equals(
                "previous".equals(mode) ? "1.0.0" : System.getProperty("paralleltick.benchmarkVersion", "1.0.0")), "Unexpected ParallelTick version");
        System.out.println("PTMODE," + mode + "," + hooks);
        var pos = test.absolutePos(net.minecraft.core.BlockPos.ZERO);
        int x = pos.getX() & ~15;
        int z = pos.getZ() & ~15;
        double y = 220;
        var villager = new Villager(EntityType.VILLAGER, level);
        villager.setPos(x + 8, y, z + 8);
        villager.setNoAi(true);
        test.assertTrue(level.addFreshEntity(villager), "villager not spawned");
        var sensor = new Sensor();
        var window = new TickSeries.Window();
        for (int count : new int[]{0, 8, 64, 128, -128}) {
            boolean preheat = count == 0;
            if (preheat) count = 128;
            var stands = new ArrayList<ArmorStand>();
            for (int i = 0; i < Math.abs(count); ++i) {
                var stand = new ArmorStand(EntityType.ARMOR_STAND, level);
                stand.setPos(x + (count < 0 ? 9 : .5 + i * 37 % 16),
                             y, z + (count < 0 ? 8 : .5 + i * 53 / 16 % 16));
                test.assertTrue(level.addFreshEntity(stand), "stand not spawned");
                stands.add(stand);
            }
            for (int i = 0; i < (preheat ? 50000 : 3000); ++i) sensor.measure(level, villager);
            var memory = MemoryModuleType.NEAREST_LIVING_ENTITIES;
            var expected = new ArrayList<>(stands);
            expected.sort(Comparator.comparingDouble((ArmorStand stand) -> villager.distanceToSqr(stand)));
            test.assertTrue(expected.equals(villager.getBrain().getMemory(memory).orElseThrow()),
                    "different candidate order");
            if (preheat) { stands.forEach(ArmorStand::discard); continue; }
            String label = count < 0 ? "ties128" : "grid" + count;
            for (String scene : count < 0 ? new String[]{label, "tiesWarm128", "tiesRepeat128"} : new String[]{label}) {
                if (!scene.equals(label)) for (int i = 0; i < 30000; i++) sensor.measure(level, villager);
                String[] events = new String[5];
                long[] times = new long[101];
                for (int g = 0; g < times.length; g++) {
                    if (g % 20 == 0 && g < 100) window.begin();
                    long begin = System.nanoTime();
                    for (int i = 0; i < 128; ++i) sensor.measure(level, villager);
                    times[g] = System.nanoTime() - begin;
                    test.assertTrue(expected.equals(villager.getBrain().getMemory(memory).orElseThrow()), "order changed");
                    if (g == 100 || (g < 99 && g % 20 == 19)) {
                        int stage = Math.min(4, g / 20);
                        events[stage] = window.finish(scene, stage * 20, g + 1 - stage * 20);
                    }
                }
                for (String event : events) System.out.println(event);
                for (int g = 0; g < times.length; g++)
                    System.out.printf(Locale.ROOT, "PTBENCH,%s,%d,%d%n", scene, g, times[g]);
            }
            stands.forEach(ArmorStand::discard);
        }
        villager.discard();
        advance(test, new TickSeries(new ForgeFixture(level, x, z)));
    }

    private static void advance(GameTestHelper test, TickSeries series) {
        if (series.advance()) test.succeed();
        else test.runAfterDelay(1, () -> advance(test, series));
    }
}
