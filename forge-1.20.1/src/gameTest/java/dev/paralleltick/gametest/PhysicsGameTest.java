package dev.paralleltick.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Experimental controls only. No collision response, movement or path is replaced. */
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class PhysicsGameTest {
    private record Box(double x0, double y0, double z0, double x1, double y1, double z1) {
        static Box copy(AABB a) { return new Box(a.minX, a.minY, a.minZ, a.maxX, a.maxY, a.maxZ); }
    }

    private record Body(int id, Box box) {}
    private record Frame(List<Body> bodies, List<Box> queries) {}

    // Sweep the lower X bounds. The index order, not the sweep order, must survive filtering.
    private static List<List<Integer>> filter(Frame frame) {
        var sorted = new ArrayList<Integer>();
        for (int i = 0; i < frame.bodies.size(); i++) sorted.add(i);
        sorted.sort(Comparator.comparingDouble(i -> frame.bodies.get(i).box.x0));
        return frame.queries.stream().map(q -> {
            var hits = new BitSet();
            for (int index : sorted) {
                var b = frame.bodies.get(index).box;
                if (b.x0 >= q.x1) break;
                if (b.x1 > q.x0 && b.y0 < q.y1 && b.y1 > q.y0 && b.z0 < q.z1 && b.z1 > q.z0) {
                    hits.set(index);
                }
            }
            return hits.stream().mapToObj(i -> frame.bodies.get(i).id).toList();
        }).toList();
    }

    private static ArmorStand stand(ServerLevel level, List<ArmorStand> spawned, double x, int z) {
        var e = new ArmorStand(EntityType.ARMOR_STAND, level);
        e.setNoGravity(true);
        e.setPos(x, 220, z);
        if (!level.addFreshEntity(e)) throw new IllegalStateException("Failed to spawn collision fixture");
        spawned.add(e);
        return e;
    }

    @GameTest(batch = "collision", template = "test_room", timeoutTicks = 300)
    public static void collisionOrderAndInvalidation(GameTestHelper test) {
        var level = test.getLevel();
        var origin = test.absolutePos(BlockPos.ZERO);
        int x = origin.getX() & ~15;
        int z = (origin.getZ() & ~15) + 8;
        var spawned = new ArrayList<ArmorStand>();
        var inputs = new ArrayList<Frame>();
        var expected = new ArrayList<List<List<Integer>>>();
        var broad = new AABB(x, 218, z - 6, x + 20, 241, z + 6);
        try {
            for (int i = 0; i < 64; i++) stand(level, spawned, x + 11, z);
            var leaving = stand(level, spawned, x + 12.5, z);
            var entering = stand(level, spawned, x + 15.25, z);
            var removed = stand(level, spawned, x + 12.5, z);
            var touching = stand(level, spawned, x + 14.25, z);
            var queries = List.of(
                    new AABB(x + 8, 220, z - 4, touching.getBoundingBox().minX, 222, z + 4),
                    new AABB(x + 16, 220, z - 4, x + 18, 222, z + 4),
                    new AABB(x + 16, 236, z - 4, x + 18, 238, z + 4));
            for (int phase = 0; phase < 3; phase++) {
                if (phase == 1) {
                    leaving.setPos(x + 16.75, 220, z);
                    entering.setPos(x + 13.75, 220, z);
                    removed.discard();
                } else if (phase == 2) {
                    leaving.setPos(x + 16.75, 236, z);
                    touching.setPos(x + 14.125, 220, z);
                    stand(level, spawned, x + 12.5, z);
                }
                var bodies = level.getEntitiesOfClass(ArmorStand.class, broad).stream()
                        .map(e -> new Body(e.getId(), Box.copy(e.getBoundingBox()))).toList();
                test.assertTrue(bodies.size() == (phase == 1 ? 67 : 68), "Incomplete broad query " + phase);
                inputs.add(new Frame(bodies, queries.stream().map(Box::copy).toList()));
                var hits = queries.stream().map(q -> level.getEntitiesOfClass(ArmorStand.class, q).stream()
                        .map(ArmorStand::getId).toList()).toList();
                expected.add(hits);
                test.assertTrue(hits.get(0).size() == (phase == 0 ? 66 : phase == 1 ? 65 : 67)
                        && hits.get(0).contains(touching.getId()) == (phase == 2)
                        && hits.get(0).contains(entering.getId()) == (phase > 0)
                        && hits.get(0).contains(removed.getId()) == (phase == 0)
                        && hits.get(1).equals(phase == 1 ? List.of(leaving.getId()) : List.of())
                        && hits.get(2).equals(phase == 2 ? List.of(leaving.getId()) : List.of()),
                        "Boundary or membership mismatch in phase " + phase);
            }
        } finally {
            spawned.forEach(e -> { if (!e.isRemoved()) e.discard(); });
        }

        // Even the fixture's entities have been discarded before this worker starts.
        var frames = List.copyOf(inputs);
        var result = CompletableFuture.supplyAsync(() -> frames.stream().map(PhysicsGameTest::filter).toList(),
                task -> {
                    var thread = new Thread(task, "ParallelTick-collision-test");
                    thread.setDaemon(true);
                    thread.start();
                });
        test.succeedWhen(() -> {
            var actual = result.getNow(null);
            test.assertTrue(actual != null, "Waiting for collision results");
            if (!actual.equals(expected)) throw new IllegalStateException("Collision order mismatch " + actual);
            for (int phase = 1; phase < frames.size(); phase++) {
                if (actual.get(phase - 1).equals(expected.get(phase))) {
                    throw new IllegalStateException("Fixture did not invalidate stale answers");
                }
            }
            System.out.println("PT_COLLISION frames=3 queries=9 staleRejected=2 orderMismatches=0");
        });
    }

    private static List<BlockPos> route(Pig pig, BlockPos target, String phase) {
        var nav = pig.getNavigation();
        nav.stop();
        pig.setOnGround(true);
        var path = nav.createPath(target, 0);
        if (path == null) throw new IllegalStateException(phase + " no path from " + pig.blockPosition() +
                " to " + target + " onGround=" + pig.onGround());
        var nodes = new ArrayList<BlockPos>();
        for (int i = 0; i < path.getNodeCount(); i++) nodes.add(path.getNodePos(i));
        if (!path.canReach() || nodes.isEmpty() || !nodes.get(nodes.size() - 1).equals(target)) {
            throw new IllegalStateException(phase + " incomplete route to " + target + " actual=" + nodes);
        }
        return List.copyOf(nodes);
    }

    // A shortcut can appear without any block on the old route changing.
    @GameTest(batch = "navigation", template = "test_room", timeoutTicks = 100)
    public static void navigationAfterTerrainChange(GameTestHelper test) {
        var level = test.getLevel();
        var origin = test.absolutePos(BlockPos.ZERO);
        var base = new BlockPos(origin.getX() & ~15, 192, origin.getZ() & ~15);
        var target = base.offset(12, 0, 8);
        var gap = base.offset(8, 0, 8);
        var platform = new ArrayList<BlockPos>();
        var wall = new ArrayList<BlockPos>();
        for (int x = 1; x <= 14; x++) {
            for (int z = 1; z <= 14; z++) platform.add(base.offset(x, -1, z));
        }
        for (int z = 6; z <= 10; z++) {
            for (int y = 0; y < 3; y++) wall.add(base.offset(8, y, z));
        }
        for (var pos : BlockPos.betweenClosed(base.offset(1, -1, 1), base.offset(14, 2, 14))) {
            test.assertTrue(level.getBlockState(pos).is(Blocks.AIR), "Fixture occupied at " + pos);
        }
        var pig = new Pig(EntityType.PIG, level);
        try {
            platform.forEach(pos -> level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS));
            pig.setPos(base.getX() + 3.5, base.getY(), base.getZ() + 8.5);
            test.assertTrue(level.addFreshEntity(pig), "Failed to spawn navigation fixture");
            // Give the detour ample search distance and node budget, independent of the pig's defaults.
            pig.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(48.0);
            pig.getNavigation().setMaxVisitedNodesMultiplier(4.0F);
            var direct = route(pig, target, "direct");
            test.assertTrue(direct.contains(gap), "Expected direct route " + direct);
            wall.forEach(pos -> level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS));
            var detour = route(pig, target, "detour");
            test.assertTrue(detour.stream().noneMatch(wall::contains) && !detour.equals(direct),
                    "Expected a reroute around wall " + detour);
            for (int y = 0; y < 3; y++) level.setBlock(gap.above(y), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            var reopened = route(pig, target, "shortcut");
            test.assertTrue(reopened.equals(direct), "Off-route shortcut was not used " + reopened);
            System.out.println("PT_NAVIGATION searches=3 wallAvoided=true offRouteShortcut=true");
        } finally {
            pig.discard();
            wall.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS));
            platform.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS));
        }
        test.succeed();
    }
}
