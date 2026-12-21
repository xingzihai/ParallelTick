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

/** A cached capacity must not truncate a query or alias an existing brain memory. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class ListGrowthGameTest {
    @GameTest(batch="zzz_list_growth", template="test_room", timeoutTicks=100)
    public static void freshLists(GameTestHelper test) {
        new Trial(test).run();
    }

    private static final class Trial extends NearestLivingEntitySensor<Villager> {
        private final GameTestHelper test;
        private final ServerLevel level;
        private final Villager observer;
        private final List<ArmorStand> actors = new ArrayList<>();
        private final List<List<LivingEntity>> stored = new ArrayList<>(), copies = new ArrayList<>();
        private final double x, z;

        Trial(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            observer = new Villager(EntityType.VILLAGER, level);
            observer.setNoAi(true);
            observer.setNoGravity(true);
            var base = test.absolutePos(BlockPos.ZERO);
            x = (base.getX() & ~15) + 15.5;
            z = (base.getZ() & ~15) + 8.5;
        }

        void run() {
            try {
                String start = LiveSort.stats();
                boolean live = start.contains("live=true") && !Boolean.getBoolean("paralleltick.disableSense");
                observer.setPos(x, 226, z);
                test.assertTrue(level.addFreshEntity(observer), "Observer spawn");
                checkSize(17);
                checkSize(514); // grow far past the previous count and the ranking limit
                checkSize(512);
                var rider = actors.get(0);
                var mount = actors.get(1);
                test.assertTrue(rider.startRiding(mount,true) && rider.isPassenger(),"Missing passenger");
                checkSize(512);
                rider.stopRiding();
                rider.setPos(x-1,226,z);
                int chunk = rider.chunkPosition().x;
                rider.setPos(x+2,226,z);
                test.assertTrue(rider.chunkPosition().x != chunk && !rider.isPassenger(),"Missing crossing");
                checkSize(512);
                checkSize(1);
                checkSize(0);
                checkSize(41);
                checkSize(41);
                String end = LiveSort.stats();
                long sized = BudgetChecks.count(end,"sizedQueries") - BudgetChecks.count(start,"sizedQueries");
                long changed = BudgetChecks.count(end,"changedSizes") - BudgetChecks.count(start,"changedSizes");
                test.assertTrue(sized == (live ? 5 : 0) && changed == (live ? 2 : 0), end);
                System.out.println("PT_GROWTH checks=9 max=514 riding=true crossed=true empty=true sized="
                        + sized + " changed=" + changed + " mismatches=0");
                test.succeed();
            } finally {
                actors.forEach(ArmorStand::discard);
                observer.discard();
            }
        }

        private void checkSize(int count) {
            while (actors.size()>count) actors.remove(actors.size()-1).discard();
            while (actors.size()<count) {
                var e = new ArmorStand(EntityType.ARMOR_STAND, level);
                e.setPos(x - actors.size()%12,226,z + actors.size()%5);
                e.setNoGravity(true);
                test.assertTrue(level.addFreshEntity(e), "Target spawn");
                actors.add(e);
            }
            var bounds = observer.getBoundingBox().inflate(radiusXZ(),radiusY(),radiusXZ());
            var expected = level.getEntitiesOfClass(LivingEntity.class,bounds,e -> e!=observer && e.isAlive());
            expected.sort(Comparator.comparingDouble(observer::distanceToSqr));
            super.doTick(level,observer);
            var current = observer.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES)
                    .orElseGet(List::of);
            test.assertTrue(expected.size()==count && expected.equals(current), "Incorrect list of "+count);
            for (int i=0;i<stored.size();i++)
                test.assertTrue(current!=stored.get(i) && stored.get(i).equals(copies.get(i)), "Old memory changed");
            stored.add(current);
            copies.add(List.copyOf(current));
        }
    }
}
