package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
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

@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class WorkloadGameTest {
    @GameTest(batch = "zz_workload", template = "test_room", timeoutTicks = 90)
    public static void workloadWindow(GameTestHelper test) {
        new Window(test).start();
    }

    private static final class Window extends NearestLivingEntitySensor<Villager> implements CommandSource {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final CommandSourceStack op;
        private final List<Villager> observers = new ArrayList<>();
        private final List<ArmorStand> stands = new ArrayList<>();
        private final int x, z;
        private String response = "";
        private int checks;

        Window(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            var origin = test.absolutePos(BlockPos.ZERO);
            x = origin.getX() & ~15;
            z = origin.getZ() & ~15;
            op = level.getServer().createCommandSourceStack().withLevel(level).withSource(this).withPermission(2);
        }

        @Override public void sendSystemMessage(Component text) { response = text.getString(); }
        @Override public boolean acceptsSuccess() { return true; }
        @Override public boolean acceptsFailure() { return true; }
        @Override public boolean shouldInformAdmins() { return false; }

        private int command(String text) {
            response = "";
            return level.getServer().getCommands().performPrefixedCommand(op, "paralleltick " + text);
        }

        private long field(String name) {
            var m = Pattern.compile("\\b" + name + "=(\\d+)").matcher(response);
            if (!m.find()) throw new AssertionError(name + " missing in " + response);
            return Long.parseLong(m.group(1));
        }

        void start() {
            var root = level.getServer().getCommands().getDispatcher().getRoot().getChild("paralleltick");
            test.assertTrue(!root.canUse(op.withPermission(1)) && root.canUse(op), "Operator gating");
            test.assertTrue(command("workload 24") == 1 && response.contains("workload=running ticks=0/24"), response);
            test.assertTrue(command("workload 20") == 0 && command("profile 20") == 0
                    && command("sample 64") == 0, "Diagnoses must not overlap");
            for (int i = 0; i < 128; i++) {
                var stand = new ArmorStand(EntityType.ARMOR_STAND, level);
                stand.setNoGravity(true);
                stand.setPos(x + .5 + i % 16, 249, z + .5 + i / 16);
                test.assertTrue(level.addFreshEntity(stand), "Spawn target");
                stands.add(stand);
            }
            for (int i = 0; i < 16; i++) {
                var v = new Villager(EntityType.VILLAGER, level);
                v.setNoAi(true);
                v.setNoGravity(true);
                v.setPos(x + 1 + 2 * (i % 8), 247, z + 4 + 4 * (i / 8));
                test.assertTrue(level.addFreshEntity(v), "Spawn observer");
                observers.add(v);
            }
            test.runAfterDelay(2, () -> step(0));
        }

        private void step(int age) {
            for (int i = 0; i < observers.size(); i++) {
                observers.get(i).setPos(x + 1 + 2 * ((i + age * 3) & 7), 247, z + 4 + 4 * (i / 8));
            }
            for (var v : observers) {
                var box = v.getBoundingBox().inflate(radiusXZ(), radiusY(), radiusXZ());
                var expected = level.getEntitiesOfClass(LivingEntity.class, box, e -> e != v && e.isAlive());
                expected.sort(Comparator.comparingDouble((LivingEntity e) -> v.distanceToSqr(e)));
                super.doTick(level, v);
                var actual = v.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
                test.assertTrue(actual.size() == 143 && expected.size() == 143, "Workload changed count");
                for (int i = 0; i < expected.size(); i++)
                    test.assertTrue(actual.get(i) == expected.get(i), "Workload changed order");
                checks++;
            }
            if (age < 19) test.runAfterDelay(1, () -> step(age + 1));
            else {
                observers.forEach(Villager::discard);
                stands.forEach(ArmorStand::discard);
                test.runAfterDelay(6, this::finish);
            }
        }

        private void finish() {
            boolean live = LiveSort.stats().contains("live=true");
            test.assertTrue(checks == 320 && command("workload") == 1
                    && response.contains("workload=done ticks=24/24")
                    && response.contains("p99=") && response.contains("over50=")
                    && response.contains("missingTimes=0"), response);
            if (live) {
                test.assertTrue(response.contains("sensors=on") && field("calls") >= 320 && field("full") > 0
                        && field("peakGroup") >= 9 && field("groupTicks") > 0 && field("candidates") == 143
                        && field("cadence") == 1 && !response.contains("prepareShare=n/a"), response);
            } else {
                test.assertTrue(response.contains("sensors=off") && !response.contains("calls="), response);
            }
            System.out.println("PT_WORKLOAD live=" + live + " checks=" + checks + " " + response);
            test.succeed();
        }
    }
}
