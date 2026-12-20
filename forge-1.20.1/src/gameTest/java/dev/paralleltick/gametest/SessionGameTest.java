package dev.paralleltick.gametest;

import net.minecraft.commands.CommandSource;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.core.BlockPos;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class SessionGameTest {
    private static final boolean REQUESTED = Boolean.getBoolean("paralleltick.deepProfile");
    private static final boolean VETO = Boolean.getBoolean("paralleltick.testVeto");
    private static final boolean DEEP = REQUESTED && !VETO;
    private static final String LIVE = "live=" + (!REQUESTED && !Boolean.getBoolean("paralleltick.disableLive")
            && net.minecraftforge.fml.ModList.get().getMods().size() == 3);

    private static void checkWindow(GameTestHelper test, String s) {
        test.assertTrue(s.contains(LIVE) && s.contains("ticks=20/20")
                && s.contains("profile=done") && s.contains("p99=") && !s.contains("avg=0.000ms"), s);
        if (!DEEP) {
            test.assertTrue(s.contains("detail=ticks") && s.contains("shadow=off")
                    && !s.contains("SENSOR_SORT=") && !s.contains(" observed="), s);
        } else {
            test.assertTrue(s.contains("detail=deep") && s.contains("unbalancedTicks=0 missingTickEdges=0")
                    && s.contains("captureErrors=0 stale=0") && !s.contains(" matched=0 ")
                    && s.contains("mismatched=0 dropped=0 errors=0") && !s.contains(" skipped=0 "), s);
        }
    }

    private static final class Output implements CommandSource {
        private String message = "";
        @Override public void sendSystemMessage(Component text) { message = text.getString(); }
        @Override public boolean acceptsSuccess() { return true; }
        @Override public boolean acceptsFailure() { return true; }
        @Override public boolean shouldInformAdmins() { return false; }
    }

    private static final class Sensor extends NearestLivingEntitySensor<Villager> {
        void observe(ServerLevel level, Villager observer) { super.doTick(level, observer); }
    }

    @GameTest(template = "test_room", timeoutTicks = 160)
    public static void readOnlyProbe(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var commands = server.getCommands();
        var output = new Output();
        var op = server.createCommandSourceStack().withLevel(test.getLevel()).withSource(output).withPermission(2);
        var root = commands.getDispatcher().getRoot().getChild("paralleltick");
        test.assertTrue(root != null && !root.canUse(op.withPermission(0)), "Missing operator permission check");
        test.assertTrue(commands.performPrefixedCommand(op, "paralleltick status") == 1, output.message);
        test.assertTrue(output.message.contains("L4") && output.message.contains(LIVE), output.message);

        test.assertTrue(commands.performPrefixedCommand(op, "paralleltick compat forge") == 1
                && output.message.contains("forge=47.4.10"), output.message);
        test.assertTrue(commands.performPrefixedCommand(op, "paralleltick compat") == 1
                && output.message.contains("deepRequested=" + REQUESTED) && output.message.contains("modernfix="), output.message);

        if (VETO) {
            test.assertTrue(output.message.contains("deepDisabledForMods=forge@47.4.10")
                    && output.message.contains("detail=ticks"), output.message);
            System.out.println("PT_VETO " + output.message);
        }

        // Exercise the dimension sample command. Pure tests separately assert tie handling.
        var first = test.spawn(EntityType.ARMOR_STAND, 1, 1, 1);
        var second = test.spawn(EntityType.ARMOR_STAND, 2, 1, 1);
        var third = test.spawn(EntityType.ARMOR_STAND, 1, 1, 2);
        var fourth = test.spawn(EntityType.ARMOR_STAND, 2, 1, 2);
        third.setNoGravity(true);
        fourth.setNoGravity(true);
        first.setNoGravity(true);
        second.setNoGravity(true);
        var a = first.position();
        var b = second.position();
        var c = third.position();
        var d = fourth.position();
        test.assertTrue(commands.performPrefixedCommand(op, "paralleltick sample 4") == 1, output.message);
        var started = new AtomicBoolean();
        var villager = test.spawn(EntityType.VILLAGER, 3, 1, 3);
        var sensor = new Sensor();
        test.succeedWhen(() -> {
            commands.performPrefixedCommand(op, "paralleltick status");
            test.assertTrue(output.message.contains("ok n=4 mismatches=0"), output.message);
            test.assertTrue(first.position().equals(a) && second.position().equals(b)
                    && third.position().equals(c) && fourth.position().equals(d), "Test positions changed");
            if (!started.get()) {
                test.assertTrue(commands.performPrefixedCommand(op, "paralleltick profile 20") == 1, output.message);
                started.set(true);
                test.assertTrue(commands.performPrefixedCommand(op, "paralleltick sample 4") == 0, "overlapping request");
                test.assertTrue(commands.performPrefixedCommand(op, "paralleltick profile 20") == 0, "overlapping profile");
                test.assertTrue(false, "waiting for profile");
            }
            if (!output.message.contains("profile=done")) {
                // Deterministic activity even if the villager's own sensor timer is not due.
                for (int i = 0; i < 5; i++) sensor.observe(test.getLevel(), villager);
                var memory = villager.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES);
                test.assertTrue(memory.isPresent() && memory.get().containsAll(java.util.List.of(first, second, third, fourth)),
                        "vanilla sensor memory changed");
                villager.getNavigation().createPath(first, 0);
                test.assertTrue(false, output.message);
            }
            checkWindow(test, output.message);
            if (DEEP) {
                for (var scope : dev.paralleltick.core.profile.Timings.Scope.values()) {
                    test.assertTrue(!output.message.contains(" " + scope + "=0/"), "no " + scope + " events " + output.message);
                }
            }
            // Cleanup is explicit because Forge can keep the room alive between test batches.
            villager.discard();
            first.discard();
            second.discard();
            third.discard();
            fourth.discard();
            System.out.println("PT_PROFILE " + output.message);
        });
    }

    // A separate batch prevents two administrator requests from sharing a window.
    @GameTest(batch = "dense", template = "test_room", timeoutTicks = 160)
    public static void stackedSensor(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        var output = new Output();
        var op = server.createCommandSourceStack().withLevel(level).withSource(output).withPermission(2);
        var commands = server.getCommands();
        var pos = test.absolutePos(BlockPos.ZERO);
        int x = (pos.getX() & ~15) + 8;
        int z = (pos.getZ() & ~15) + 8;
        var villager = new Villager(EntityType.VILLAGER, level);
        villager.setNoAi(true);
        villager.setNoGravity(true);
        villager.setPos(x, 220, z);
        test.assertTrue(level.addFreshEntity(villager), "villager spawn");
        var stands = new ArrayList<ArmorStand>();
        for (int i = 0; i < 128; i++) {
            var stand = new ArmorStand(EntityType.ARMOR_STAND, level);
            stand.setPos(x + 1, 220, z);
            stand.setNoGravity(true);
            test.assertTrue(level.addFreshEntity(stand), "stand spawn");
            stands.add(stand);
        }
        var sensor = new Sensor();
        var memory = MemoryModuleType.NEAREST_LIVING_ENTITIES;
        var cycles = new AtomicInteger();
        int startedAt = server.getTickCount();
        test.assertTrue(commands.performPrefixedCommand(op, "paralleltick profile 20") == 1, output.message);
        test.succeedWhen(() -> {
            commands.performPrefixedCommand(op, "paralleltick status");
            if (!output.message.contains("profile=done")) {
                if (server.getTickCount() != startedAt && output.message.contains("profile=running")) {
                    sensor.observe(level, villager);
                    var found = villager.getBrain().getMemory(memory).orElseThrow();
                    if (!found.equals(stands)) throw new IllegalStateException("equal-distance order changed");
                    // The over-limit call must remain intact and be skipped as a whole.
                    var extra = new ArmorStand(EntityType.ARMOR_STAND, level);
                    extra.setPos(x + 1, 220, z);
                    if (!level.addFreshEntity(extra)) throw new IllegalStateException("extra stand spawn");
                    sensor.observe(level, villager);
                    if (villager.getBrain().getMemory(memory).orElseThrow().size() != 129)
                        throw new IllegalStateException("oversize list was truncated");
                    extra.discard();
                    cycles.incrementAndGet();
                }
                test.assertTrue(false, output.message);
            }
            checkWindow(test, output.message);
            test.assertTrue(cycles.get() == 20, "cycles=" + cycles.get());
            if (DEEP) test.assertTrue(output.message.contains(" matched=20 ")
                    && output.message.contains(" skipped=20 "), output.message);
            System.out.println("PT_DENSE " + output.message);
            stands.forEach(ArmorStand::discard);
            villager.discard();
        });
    }

    // A game-side adversarial fixture. Only test code changes the inputs, never the observer.
    @GameTest(batch = "expiry", template = "test_room", timeoutTicks = 100)
    public static void rejectChangedInputs(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        var output = new Output();
        var op = server.createCommandSourceStack().withLevel(level).withSource(output).withPermission(2);
        var observer = test.spawn(EntityType.VILLAGER, 1, 1, 1);
        observer.setNoAi(true);
        var first = test.spawn(EntityType.ARMOR_STAND, 2, 1, 1);
        var other = test.spawn(EntityType.ARMOR_STAND, 2, 1, 2);
        var replacement = test.spawn(EntityType.ARMOR_STAND, 2, 1, 1);
        for (var entity : java.util.List.of(first, other, replacement, observer)) entity.setNoGravity(true);
        var list = new ArrayList<net.minecraft.world.entity.LivingEntity>(java.util.List.of(first, other));
        test.assertTrue(server.getCommands().performPrefixedCommand(op, "paralleltick profile 20") == 1, output.message);
        test.runAfterDelay(2L, () -> {
            var pos = first.position();
            dev.paralleltick.forge.ObserverHooks.before(level, observer, list);
            first.setPos(pos.x + 0.125, pos.y, pos.z);
            dev.paralleltick.forge.ObserverHooks.after(level, observer, list);
            first.setPos(pos);
            dev.paralleltick.forge.ObserverHooks.before(level, observer, list);
            list.set(0, replacement);
            dev.paralleltick.forge.ObserverHooks.after(level, observer, list);
        });
        test.succeedWhen(() -> {
            server.getCommands().performPrefixedCommand(op, "paralleltick status");
            String s = output.message;
            test.assertTrue(s.contains("profile=done") && s.contains("ticks=20/20"), s);
            if (DEEP) {
                test.assertTrue(s.contains("captureErrors=0 stale=2 firstRejected=POSITION@") &&
                        s.contains(" matched=0 mismatched=0 dropped=0 errors=0"), s);
            } else {
                test.assertTrue(s.contains("shadow=off"), s);
            }
            first.discard();
            other.discard();
            replacement.discard();
            observer.discard();
            System.out.println("PT_EXPIRY " + s);
        });
    }
}
