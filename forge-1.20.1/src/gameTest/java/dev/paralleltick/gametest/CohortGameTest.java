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

/** After publication, deliberately change inputs before a later observer runs. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class CohortGameTest {
    @GameTest(batch = "zzz_cohort", template = "test_room", timeoutTicks = 100)
    public static void peerChanges(GameTestHelper test) {
        new Wave(test, false, 1).run(0);
    }

    @GameTest(batch = "zzz_gate", template = "test_room", timeoutTicks = 100)
    public static void mediumGate(GameTestHelper test) {
        new Wave(test, true, 1).run(0);
    }

    @GameTest(batch = "zzz_interval", template = "test_room", timeoutTicks = 170)
    public static void twentyTickCadence(GameTestHelper test) {
        new Wave(test, false, 20).run(0);
    }

    private static long counter(String key) {
        var m = Pattern.compile("\\b" + key + "=(\\d+)").matcher(LiveSort.stats());
        if (!m.find()) throw new AssertionError(key);
        return Long.parseLong(m.group(1));
    }

    private static final class Wave extends NearestLivingEntitySensor<Villager> {
        final GameTestHelper test;
        final ServerLevel level;
        final int x,z,targets,interval;
        long quietBatches;
        final boolean medium;
        final long batches, shared;
        final List<Villager> peers = new ArrayList<>();
        final List<ArmorStand> stands = new ArrayList<>();
        Wave(GameTestHelper test, boolean medium, int interval) {
            this.interval = interval;
            this.medium = medium;
            targets = medium ? 128 : 256;
            this.test = test;
            level = test.getLevel();
            var p = test.absolutePos(BlockPos.ZERO);
            x = p.getX() & ~15;
            z = p.getZ() & ~15;
            batches = counter("batches");
            shared = counter("sharedFrames");
        }
        ArmorStand stand(int i) {
            var a = new ArmorStand(EntityType.ARMOR_STAND,level);
            a.setNoGravity(true);
            a.setPos(x+.5+i%16,218,z+.5+i/16);
            test.assertTrue(level.addFreshEntity(a),"Spawn target");
            return a;
        }
        void run(int age) {
            if (age == 0) {
                for (int i=0;i<targets;i++) stands.add(stand(i));
                for (int i=0;i<16;i++) {
                    var v = new Villager(EntityType.VILLAGER,level);
                    v.setNoAi(true);
                    v.setNoGravity(true);
                    v.setPos(x+1+2*(i%8),216,z+4+4*(i/8));
                    test.assertTrue(level.addFreshEntity(v),"Spawn observer");
                    peers.add(v);
                }
            }
            stands.get(0).setPos(x+(age%2==0?1:14),218,z+6);
            if (interval == 1 && age < 8 && !medium) {
                // One expensive observer is insufficient, even with 271 candidates.
                peers.get(0).setPos(x + (age % 2 == 0 ? 1 : 15), 216, z + 4);
            }
            if (interval == 20 || age >= 8 && age < 24) {
                if (age == 8) test.assertTrue(counter("batches") == batches, "Cheap motion triggered workers");
                for (int j = 0; j < peers.size(); j++) {
                    peers.get(j).setPos(x + 1 + 2 * ((j + age * 3) & 7), 216, z + 4 + 4 * (j / 8));
                }
            }
            if (age == 26) quietBatches = counter("batches");
            for (int i=0;i<peers.size();i++) {
                if (!medium && age >= 8 && age < 24 && i == 4) {
                    stands.get(1).setPos(x+(age%2==0?14:1),218,z+6);
                    if (age%2 == 0) {
                        stands.get(2).discard();
                        stands.set(2,stand(2));
                    }
                }
                var v = peers.get(i);
                var box = v.getBoundingBox().inflate(radiusXZ(),radiusY(),radiusXZ());
                var expected = level.getEntitiesOfClass(LivingEntity.class,box,e->e!=v && e.isAlive());
                expected.sort(Comparator.comparingDouble((LivingEntity e)->v.distanceToSqr(e)));
                super.doTick(level,v);
                var actual = v.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
                test.assertTrue(actual.size()==targets+15 && expected.size()==targets+15,"Candidate count");
                for (int j=0;j<targets+15;j++) test.assertTrue(actual.get(j)==expected.get(j),"Stale peer order");
            }
            if (age < (interval == 20 ? 5 : medium ? 15 : 39)) test.runAfterDelay(interval,()->run(age+1));
            else {
                peers.forEach(Villager::discard);
                stands.forEach(ArmorStand::discard);
                boolean enabled = LiveSort.stats().contains("policy=adaptive");
                test.assertTrue((counter("batches")>batches)==enabled,"Unexpected dispatch "+LiveSort.stats());
                test.assertTrue(counter("faults")==0,"Worker fault");
                if (interval == 20) {
                    System.out.println("PT_CADENCE interval=20 checks=96 dispatch=" + enabled);
                } else if (medium) {
                    long saved = counter("sharedFrames") - shared;
                    test.assertTrue((saved > 0) == enabled, "Shared ID frames " + LiveSort.stats());
                    System.out.println("PT_SHARED frames=" + saved + " checked=256");
                    System.out.println("PT_GATE checks=256 easyBatches=0 hardDispatch=" + enabled);
                } else {
                    test.assertTrue(counter("batches") == quietBatches, "Excess dispatch after movement stopped");
                    System.out.println("PT_QUIET isolatedBatches=0 settledBatches=0");
                    System.out.println("PT_WAVE checks=640 replacements=8 " + LiveSort.stats());
                }
                test.succeed();
            }
        }
    }
}
