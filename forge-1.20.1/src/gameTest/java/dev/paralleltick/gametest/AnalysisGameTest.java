package dev.paralleltick.gametest;

import net.minecraft.commands.CommandSource;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** Exercise the actual Brigadier commands and event boundaries in their own batch. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class AnalysisGameTest {
    private static final class Output implements CommandSource {
        private String text;
        @Override public void sendSystemMessage(Component value) { text = value.getString(); }
        @Override public boolean acceptsSuccess() { return true; }
        @Override public boolean acceptsFailure() { return true; }
        @Override public boolean shouldInformAdmins() { return false; }
    }

    @GameTest(batch = "zzz_analysis", template = "test_room", timeoutTicks = 90)
    public static void analysis(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        var output = new Output();
        var commands = server.getCommands();
        var source = server.createCommandSourceStack().withSource(output).withLevel(level).withPermission(2);
        var root = commands.getDispatcher().getRoot().getChild("paralleltick");
        test.assertTrue(!root.canUse(source.withPermission(1)), "Permission");
        java.util.function.Predicate<String> ok = cmd -> {
            output.text = "";
            return commands.performPrefixedCommand(source, "paralleltick " + cmd) == 1;
        };
        test.assertTrue(!ok.test("analyze 19") && !ok.test("analyze 1201"), "Range check");
        test.assertTrue(ok.test("analyze 20") && ok.test("bottleneck")
                && output.text.contains("analysis=running samples=0"), output.text);
        test.assertTrue(!ok.test("profile") && !ok.test("sample 4") && !ok.test("workload 20")
                && !ok.test("analyze"), "Overlapping analysis");
        var villager = test.spawn(EntityType.VILLAGER, 1, 2, 1);
        test.runAfterDelay(3, () -> {
            // Guarantee at least one section read even if the villager has no POI task.
            level.getPoiManager().getType(villager.blockPosition());
            test.assertTrue(ok.test("efficiency") && output.text.contains("analysis=running"), output.text);
        });
        test.runAfterDelay(24, () -> {
            boolean deep = Boolean.getBoolean("paralleltick.deepProfile") && !Boolean.getBoolean("paralleltick.testVeto");
            test.assertTrue(ok.test("bottleneck") && output.text.contains("analysis=done samples=20")
                    && output.text.contains("ticks=20/20") && output.text.contains("over50="), output.text);
            if (deep) {
                for (String key : new String[]{"START_TASKS", "RUN_TASKS", "MEMORY", "SENSORS", "BRAIN",
                        "POI_READ", "MOVE", "COLLIDE", "discarded=0"})
                    test.assertTrue(output.text.contains(key), output.text);
            } else test.assertTrue(output.text.contains("scopes=off"), output.text);
            System.out.println("PT_ANALYZE " + output.text);
            test.assertTrue(ok.test("efficiency") && output.text.contains("mainCpuMs=")
                    && output.text.contains("gcMs=") && output.text.contains("jitMs="), output.text);
            test.assertTrue(output.text.contains("orders=off") ==
                    (Boolean.getBoolean("paralleltick.deepProfile") || Boolean.getBoolean("paralleltick.disableLive")),
                    output.text);
            System.out.println("PT_EFFICIENCY " + output.text);
            test.assertTrue(ok.test("slowticks") && output.text.contains("top=["), output.text);
            System.out.println("PT_SLOW " + output.text);
            villager.discard();
            test.succeed();
        });
    }
}
