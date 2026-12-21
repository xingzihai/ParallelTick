package dev.paralleltick.gametest;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import dev.paralleltick.forge.LiveSort;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import java.util.ArrayList;
import java.util.List;

/** Non-random controls make activity edits and status changes directly observable. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class BrainPlanGameTest {
    private static final class Recorder implements BehaviorControl<Villager> {
        final List<Recorder> seen;
        boolean running = true;
        Recorder(List<Recorder> seen) { this.seen = seen; }
        @Override public Behavior.Status getStatus() { return running ? Behavior.Status.RUNNING : Behavior.Status.STOPPED; }
        @Override public boolean tryStart(ServerLevel world, Villager mob, long time) { return false; }
        @Override public void tickOrStop(ServerLevel world, Villager mob, long time) { seen.add(this); }
        @Override public void doStop(ServerLevel world, Villager mob, long time) { running = false; }
        @Override public String debugString() { return "ordered"; }
    }

    @GameTest(batch = "brain", template = "test_room")
    @SuppressWarnings("deprecation")
    public static void compare(GameTestHelper test) {
        var level = test.getLevel();
        var mob = new Villager(EntityType.VILLAGER, level);
        mob.setPos(test.absolutePos(net.minecraft.core.BlockPos.ZERO).getCenter());
        var brain = mob.getBrain();
        var seen = new ArrayList<Recorder>();
        var a = new Recorder(seen);
        var b = new Recorder(seen);
        var c = new Recorder(seen);
        var before = LiveSort.stats();
        boolean live = before.contains("live=true") && !Boolean.getBoolean("paralleltick.disableBrain");
        brain.removeAllBehaviors();
        int compared = 0;
        for (int step = 0; step < 20; step++) {
            if (step == 1 || step == 14)
                brain.addActivity(Activity.CORE, ImmutableList.of(Pair.of(3,a),Pair.of(2,b)));
            if (step == 3) brain.addActivity(Activity.IDLE, ImmutableList.of(Pair.of(3,c),Pair.of(3,a)));
            if (step == 7) {
                // Apply a behavior-only delta. Replaying the full builder would merge
                // requirements back into vanilla immutable sets on the same brain.
                var builder = new net.minecraftforge.common.util.BrainBuilder<>(brain);
                builder.setSchedule(brain.getSchedule());
                builder.getCoreActivities().add(Activity.CORE);
                builder.addBehaviorToActivityByPriority(1,Activity.WORK,c);
                brain.copyFromBuilder(builder);
            }
            if (step == 12) brain.removeAllBehaviors();
            a.running = step%2==1;
            b.running = step%3!=0;
            c.running = step%4!=0;
            var expected = brain.getRunningBehaviors();
            seen.clear();
            brain.tick(level,mob);
            test.assertTrue(expected.equals(seen), "Behavior order/membership at step "+step);
            compared += seen.size();
        }
        var after = LiveSort.stats();
        long builds = BudgetChecks.count(after,"brainBuilds")-BudgetChecks.count(before,"brainBuilds");
        long hits = BudgetChecks.count(after,"brainHits")-BudgetChecks.count(before,"brainHits");
        test.assertTrue(compared>20 && (live ? builds==6 && hits==14 : builds==0 && hits==0),
                "Activity changes "+builds+"/"+hits+" compared="+compared);
        System.out.println("PT_BRAIN live="+live+" builds="+builds+" hits="+hits+" checked="+compared+" mismatches=0");
        test.succeed();
    }
}
