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
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Comparator;

/** Exercise the actual sensor and the Brain write, with controlled positions and AI timers. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class NetherSensorGameTest {
    @GameTest(batch="zzz_nether", template="test_room", timeoutTicks=100)
    public static void mixedPiglins(GameTestHelper test) {
        new Trial(test).tick(0);
    }

    private static final class Trial extends NearestLivingEntitySensor<AbstractPiglin> {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final int x, z;
        private final String before = LiveSort.stats();
        private final ArrayList<AbstractPiglin> peers = new ArrayList<>();
        private final ArrayList<ArmorStand> targets = new ArrayList<>();
        private Cow outsider;
        private int checks;

        Trial(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            var origin = test.absolutePos(BlockPos.ZERO);
            x = origin.getX() & ~15;
            z = origin.getZ() & ~15;
        }

        private ArmorStand target(int i) {
            var a = new ArmorStand(EntityType.ARMOR_STAND,level);
            a.setNoGravity(true);
            a.setPos(x + .5 + i%16, 217, z + .5 + i/16);
            test.assertTrue(level.addFreshEntity(a), "Spawn target");
            return a;
        }

        private void setup() {
            for (int i=0; i<192; i++) targets.add(target(i));
            for (int i=0; i<16; i++) {
                AbstractPiglin p = i%2 == 0 ? new Piglin(EntityType.PIGLIN, level)
                        : new PiglinBrute(EntityType.PIGLIN_BRUTE, level);
                p.setNoAi(true);
                p.setNoGravity(true);
                p.setPersistenceRequired();
                p.setImmuneToZombification(true);
                p.setPos(x+1+2*(i%8), 215, z+4+6*(i/8));
                test.assertTrue(level.addFreshEntity(p), "Spawn peer");
                peers.add(p);
            }
        }

        private void check(AbstractPiglin p) {
            var area = p.getBoundingBox().inflate(radiusXZ(),radiusY(),radiusXZ());
            var expected = level.getEntitiesOfClass(LivingEntity.class,area,e -> e!=p && e.isAlive());
            expected.sort(Comparator.comparingDouble((LivingEntity e) -> p.distanceToSqr(e)));
            super.doTick(level,p);
            var actual = p.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
            test.assertTrue(actual.size()==expected.size() && expected.size()==(outsider==null ? 207 : 208),
                    "Unexpected sensor membership");
            for (int i=0;i<actual.size();i++) test.assertTrue(actual.get(i)==expected.get(i),"Unstable order");
            checks++;
        }

        void tick(int age) {
            try {
                if (age==0) setup();
                for (int i=0;i<16;i++) peers.get(i).setPos(x+1+2*((i+3*age)&7),215,z+4+6*(i/8));
                for (int i=0;i<16;i++) {
                    if (age==6 && i==4) {
                        targets.get(0).discard();
                        targets.set(0,target(0));
                        targets.get(1).setPos(x+14,217,z+8);
                    }
                    if (age==9 && i==5) {
                        outsider = new Cow(EntityType.COW,level);
                        outsider.setPos(x+6,216,z+8);
                        test.assertTrue(level.addFreshEntity(outsider),"Spawn unsupported candidate");
                    }
                    check(peers.get(i));
                    if (outsider!=null) {
                        outsider.discard();
                        outsider=null;
                    }
                }
                if (age<19) test.runAfterDelay(1, () -> tick(age+1));
                else {
                    String after=LiveSort.stats();
                    boolean live=after.contains("live=true");
                    long applied=delta(after,"netherOrders"), fallback=delta(after,"fallback");
                    long waves=delta(after,"batches");
                    test.assertTrue(checks==320 && applied==(live?319:0) && fallback==(live?1:0)
                            && delta(after,"faults")==0 && (waves>0)==after.contains("policy=adaptive"),after);
                    System.out.println("PT_NETHER live="+live+" checks="+checks+" applied="+applied
                            +" fallback="+fallback+" waves="+waves+" replaced=1 mismatches=0");
                    cleanup();
                    test.succeed();
                }
            } catch (RuntimeException | Error failure) {
                cleanup();
                throw failure;
            }
        }

        private long delta(String after, String key) {
            return BudgetChecks.count(after,key) - BudgetChecks.count(before,key);
        }

        private void cleanup() {
            if (outsider!=null) outsider.discard();
            targets.forEach(ArmorStand::discard);
            peers.forEach(AbstractPiglin::discard);
        }
    }
}
