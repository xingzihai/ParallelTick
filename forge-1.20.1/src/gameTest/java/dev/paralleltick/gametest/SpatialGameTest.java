package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import dev.paralleltick.forge.PushSections;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import static net.minecraft.util.AbortableIterationConsumer.Continuation.*;

@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class SpatialGameTest {
    private static boolean enabled() {
        return LiveSort.stats().contains("live=true") && !Boolean.getBoolean("paralleltick.disableSpatial");
    }

    @GameTest(batch = "spatial", template = "test_room")
    public static void sectionOrder(GameTestHelper test) {
        var level = test.getLevel();
        var sections = new EntitySectionStorage<>(Entity.class, key -> Visibility.TICKING);
        var pig = new Pig(EntityType.PIG, level);
        for (int x=-3; x<=3; x++) for (int y=-3; y<=3; y++) for (int z=-3; z<=3; z++) {
            var s = sections.getOrCreateSection(SectionPos.asLong(x,y,z));
            if ((x + y * 2 + z) % 7 != 3) s.add(pig);
            if ((x - y + z * 2) % 5 == 1) s.updateChunkStatus(Visibility.HIDDEN);
        }
        var expected = new ArrayList<EntitySection<Entity>>();
        var actual = new ArrayList<EntitySection<Entity>>();
        int checks = 0;
        for (int x=-32; x<=32; x+=4) for (int y=-32; y<=32; y+=4) for (int z=-32; z<=32; z+=4) {
            var box = new AABB(x-.5,y-.5,z-.5,x+.5,y+1.75,z+.5);
            for (int cap : new int[]{1, 3, 9}) {
                expected.clear();
                actual.clear();
                sections.forEachAccessibleNonEmptySection(box, s -> {
                    expected.add(s);
                    return expected.size() == cap ? ABORT : CONTINUE;
                });
                boolean ok = PushSections.tryVisit(sections, box, s -> {
                    actual.add(s);
                    return actual.size() == cap ? ABORT : CONTINUE;
                });
                test.assertTrue(ok && actual.equals(expected), "Section identity, order or abort");
                checks++;
            }
        }
        test.assertTrue(!PushSections.tryVisit(sections, new AABB(-32,-32,-32,32,32,32),
                s -> { throw new AssertionError("Callback before fallback"); }), "Wide box");
        System.out.println("PT_SECTIONS checks=" + checks + " wide=true mismatches=0");
        test.succeed();
    }

    @GameTest(batch = "spatial", template = "test_room")
    public static void push(GameTestHelper test) {
        var level = test.getLevel();
        int x = test.absolutePos(BlockPos.ZERO).getX() & ~15;
        int z = test.absolutePos(BlockPos.ZERO).getZ() & ~15;
        var actors = new ArrayList<Pig>();
        try {
            for (int i=0; i<16; i++) {
                var pig = new Pig(EntityType.PIG, level);
                pig.setNoAi(true);
                pig.setNoGravity(true);
                pig.setPos(x + (i%4-2)*.20, 248, z + (i/4-2)*.20);
                test.assertTrue(level.addFreshEntity(pig), "Pig spawn");
                actors.add(pig);
            }
            var first = actors.get(0);
            int compared = 0;
            var before = LiveSort.stats();
            for (int step=0; step<32; step++) {
                if (step == 20) actors.get(1).discard();
                first.setPos(x + (step%3-1)*.20,248,z + (step%2==0 ? -.15 : .15));
                var filter = EntitySelector.pushableBy(first);
                var box = first.getBoundingBox();
                List<Entity> expected = level.getEntities(first,box,filter);
                var found = PushSections.query(level,first,box,filter);
                test.assertTrue(expected.equals(found), "Same-tick push candidate order");
                compared += found.size();
            }
            long explicit = BudgetChecks.count(LiveSort.stats(),"pushDirect") - BudgetChecks.count(before,"pushDirect");
            first.tick();
            long all = BudgetChecks.count(LiveSort.stats(),"pushDirect") - BudgetChecks.count(before,"pushDirect");
            test.assertTrue(compared>0 && (enabled() ? explicit==32 && all>explicit : all==0), "Push hook "+explicit+"/"+all);
            System.out.println("PT_PUSH live="+enabled()+" calls="+all+" compared="+compared+" mismatches=0");
        } finally {
            actors.forEach(Entity::discard);
        }
        test.succeed();
    }

    @GameTest(batch = "spatial", template = "test_room")
    public static void lazyPoi(GameTestHelper test) {
        var manager = test.getLevel().getPoiManager();
        var center = new BlockPos(456, 190, -327);
        var marker = PoiTypes.forState(Blocks.BELL.defaultBlockState()).orElseThrow();
        var occupancy = PoiManager.Occupancy.ANY;
        Supplier<Stream<PoiRecord>> query = () -> manager.getInSquare(t -> t.is(marker.unwrapKey().orElseThrow()),
                center, 24, occupancy);
        List<BlockPos> locations = List.of(center,center.offset(16,-32,-16),center.above(33));
        String before = LiveSort.stats();
        test.assertTrue(query.get().findAny().isEmpty() && query.get().findAny().isEmpty(), "Unexpected POI");
        var delayed = query.get();
        var added = new ArrayList<BlockPos>();
        try {
            for (var pos:locations) {
                manager.add(pos,marker);
                added.add(pos);
            }
            var expected = ChunkPos.rangeClosed(new ChunkPos(center),2)
                    .flatMap(c -> manager.getInChunk(t -> t.is(marker.unwrapKey().orElseThrow()),c,occupancy))
                    .filter(r -> Math.abs(r.getPos().getX()-center.getX())<=24 && Math.abs(r.getPos().getZ()-center.getZ())<=24)
                    .toList();
            test.assertTrue(expected.size()==3 && delayed.toList().equals(expected)
                    && query.get().findFirst().orElseThrow()==expected.get(0), "Lazy add / order");
            var afterRemove = query.get();
            for (var pos:added) manager.remove(pos);
            added.clear();
            test.assertTrue(afterRemove.findAny().isEmpty(), "Stale POI after removal");
        } finally {
            for (var pos:added) manager.remove(pos);
        }
        String after = LiveSort.stats();
        long empty = BudgetChecks.count(after,"poiEmpty")-BudgetChecks.count(before,"poiEmpty");
        long other = BudgetChecks.count(after,"poiOriginal")-BudgetChecks.count(before,"poiOriginal");
        test.assertTrue(enabled() ? empty>0 && other>0 : empty==0 && other==0, "POI hook "+empty+"/"+other);
        System.out.println("PT_POI live="+enabled()+" empty="+empty+" original="+other+" lazy=true mismatches=0");
        test.succeed();
    }
}
