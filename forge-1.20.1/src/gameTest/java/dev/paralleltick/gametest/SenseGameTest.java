package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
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

/** Re-evaluate the real query and stable order after each mutation within one server tick. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class SenseGameTest {
    @GameTest(batch="zzz_sense", template="test_room", timeoutTicks=80)
    public static void senseChanges(GameTestHelper test) {
        new Scenario(test).start();
    }

    private static final class Scenario extends NearestLivingEntitySensor<Villager> {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final double x, z;
        private final List<LivingEntity> actors = new ArrayList<>();
        private final String before = LiveSort.stats();
        private final boolean live = before.contains("live=true") && !Boolean.getBoolean("paralleltick.disableSense");
        private Villager first, second;
        private int checks;
        private boolean visible;
        private List<LivingEntity> previous, saved;

        Scenario(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            BlockPos base = test.absolutePos(BlockPos.ZERO);
            x = (base.getX() & ~15) + 15.5;
            z = (base.getZ() & ~15) + 8.5;
        }

        private <T extends LivingEntity> T add(T entity, double dx) {
            if (entity instanceof Villager v) v.setNoAi(true);
            entity.setNoGravity(true);
            entity.setPos(x+dx, 212, z);
            test.assertTrue(level.addFreshEntity(entity), "Spawn failed");
            actors.add(entity);
            return entity;
        }

        private void check(Villager observer, LivingEntity target, boolean present) {
            var area = observer.getBoundingBox().inflate(radiusXZ(), radiusY(), radiusXZ());
            var expected = level.getEntitiesOfClass(LivingEntity.class, area, e -> e != observer && e.isAlive());
            test.assertTrue(expected.contains(target)==present, "Unexpected fixture state at "+checks);
            expected.sort(Comparator.comparingDouble((LivingEntity e) -> observer.distanceToSqr(e)));
            super.doTick(level, observer);
            var actual = observer.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
            test.assertTrue(actual.size()==expected.size(), "Membership mismatch at "+checks);
            test.assertTrue(actual != previous && (previous == null || previous.equals(saved)),
                    "Query reused or changed a previous memory");
            previous = actual;
            saved = List.copyOf(actual);
            for (int i=0;i<actual.size();i++)
                test.assertTrue(actual.get(i)==expected.get(i), "Order mismatch at "+checks+"/"+i);
            checks++;
        }

        private long delta(String start, String end, String name) {
            return BudgetChecks.count(end,name) - BudgetChecks.count(start,name);
        }

        void start() {
            try {
                first = add(new Villager(EntityType.VILLAGER,level),0);
                second = add(new Villager(EntityType.VILLAGER,level),2);
                var target = add(new ArmorStand(EntityType.ARMOR_STAND,level),1);
                for (int i=0;i<68;i++) add(new ArmorStand(EntityType.ARMOR_STAND,level),i%9-4);
                check(first,target,true);
                check(second,target,true);
                target.setHealth(7.25F);
                check(first,target,true);
                var data = target.getEntityData();
                int health = data.getNonDefaultValues().stream()
                        .filter(v -> Float.valueOf(7.25F).equals(v.value())).findFirst().orElseThrow().id();
                data.assignValues(List.of(new DataValue<>(health, EntityDataSerializers.FLOAT, 0F)));
                check(second,target,false);
                data.assignValues(List.of(new DataValue<>(health, EntityDataSerializers.FLOAT, 3F)));
                check(first,target,true);
                target.setHealth(0);
                check(second,target,false);
                target.setHealth(2);
                check(second,target,true);
                target.setPos(x-22,212,z);
                check(first,target,false);
                target.setPos(x-.5,212,z);
                check(second,target,true);
                int id = target.getId();
                target.discard();
                check(first,target,false);
                var replacement = new ArmorStand(EntityType.ARMOR_STAND,level);
                replacement.setId(id);
                replacement.setHealth(0);
                add(replacement,1);
                check(first,replacement,false);
                replacement.setHealth(2);
                check(second,replacement,true);
                var custom = add(new ArmorStand(EntityType.ARMOR_STAND,level) {
                    @Override public boolean isAlive() { return visible && super.isAlive(); }
                },2);
                visible = true;
                check(first,custom,true);
                visible = false;
                check(second,custom,false);
                custom.discard();
                test.runAfterDelay(1, () -> finish(replacement));
            } catch (RuntimeException | Error ex) {
                cleanup();
                throw ex;
            }
        }

        private void finish(ArmorStand target) {
            try {
                String start = LiveSort.stats();
                check(first,target,true);
                String after = LiveSort.stats();
                long hits = delta(before,after,"senseHits");
                long reads = delta(before,after,"senseReads");
                long other = delta(before,after,"senseOther");
                long fresh = delta(start,after,"senseReads");
                test.assertTrue(delta(before,after,"senseQueries")==(live?checks:0) && checks==15, after);
                test.assertTrue(live ? hits>800 && reads>=140 && fresh==70 && other==2
                        : hits==0 && reads==0 && other==0, after);
                long sized = delta(before,after,"sizedQueries"), changed = delta(before,after,"changedSizes");
                test.assertTrue(live ? sized == checks-1 && changed > 0 : sized == 0 && changed == 0, after);
                System.out.println("PT_LISTS checks="+checks+" sized="+sized+" changed="+changed+" retained=true");
                System.out.println("PT_SENSE live="+live+" checks="+checks+" hits="+hits+" reads="+reads
                        +" fresh="+fresh+" other="+other+" replaced=1 mismatches=0");
                test.succeed();
            } finally {
                cleanup();
            }
        }
        private void cleanup() { actors.forEach(LivingEntity::discard); }
    }
}
