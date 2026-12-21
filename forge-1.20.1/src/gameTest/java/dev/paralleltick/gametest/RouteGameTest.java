package dev.paralleltick.gametest;

import dev.paralleltick.core.navigation.FlatRoutes.Profile;
import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.RoutePredictions;
import dev.paralleltick.core.navigation.RoutePredictions.Verdict;
import dev.paralleltick.forge.LiveSort;
import dev.paralleltick.forge.RouteSurvey.Slice;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Arrays;

@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class RouteGameTest {
    @GameTest(batch = "route_prediction", template = "test_room", timeoutTicks = 140)
    public static void routePrediction(GameTestHelper test) {
        new Study(test).start();
    }

    private static final class Study implements CommandSource {
        final GameTestHelper test;
        final ServerLevel level;
        final BlockPos base;
        final Pig pig;
        final ArrayList<BlockPos> changed = new ArrayList<>();
        final RoutePredictions workers = new RoutePredictions(2);
        final boolean live = LiveSort.stats().contains("live=true")
                && !Boolean.getBoolean("paralleltick.serial") && !Boolean.getBoolean("paralleltick.testVeto");
        boolean commandDone;
        int checks, rejected, submitted, attempt;
        long captureNs, dispatchNs, verifyNs, vanillaNs, longestNs;
        Slice captured;
        Query[] queries;
        RoutePredictions.Batch batch;

        Study(GameTestHelper test) {
            this.test = test;
            level = test.getLevel();
            var origin = test.absolutePos(BlockPos.ZERO);
            base = new BlockPos(origin.getX() & ~15, 211, origin.getZ() & ~15);
            pig = new Pig(EntityType.PIG, level);
        }

        @Override public void sendSystemMessage(Component text) {
            if (text.getString().contains("仅平面模型，预测可达")) commandDone = true;
        }
        @Override public boolean acceptsSuccess() { return true; }
        @Override public boolean acceptsFailure() { return true; }
        @Override public boolean shouldInformAdmins() { return false; }

        private void stone(BlockPos pos) {
            test.assertTrue(level.getBlockState(pos).is(Blocks.AIR), "Occupied path fixture");
            changed.add(pos);
            level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        }

        private void cleanup() {
            workers.close();
            pig.discard();
            for (BlockPos p : changed) level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }

        void start() {
            try {
                // A one-block lane with a single upper bypass. No ambiguous corners or open borders.
                for (int z = 1; z <= 14; z++) for (int x = 1; x <= 14; x++) {
                    stone(base.offset(x, -1, z));
                    boolean lane = (z == 8 && x >= 2 && x <= 13 && x != 8)
                            || (z == 5 && x >= 6 && x <= 10)
                            || ((z == 6 || z == 7) && (x == 6 || x == 10));
                    if (!lane) for (int y = 0; y < 3; y++) stone(base.offset(x, y, z));
                }
                pig.setNoAi(true);
                pig.setNoGravity(true);
                pig.setPos(base.getX()+3.5, base.getY(), base.getZ()+8.5);
                pig.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(48.0);
                pig.getNavigation().setMaxVisitedNodesMultiplier(4);
                test.assertTrue(level.addFreshEntity(pig), "Failed to add path observer");
                var server = level.getServer();
                var op = server.createCommandSourceStack().withLevel(level).withSource(this)
                        .withPosition(new Vec3(pig.getX(), pig.getY(), pig.getZ())).withPermission(2);
                long before = LiveSort.backgroundLanes(server);
                int result = server.getCommands().performPrefixedCommand(op, "paralleltick routes");
                test.assertTrue(result == (live ? 1 : 0), "Route command gate " + result);
                long issued = LiveSort.backgroundLanes(server) - before;
                test.assertTrue(live ? issued >= 1 && issued <= 2 : issued == 0, "Shared command lanes " + issued);
                test.assertTrue(server.getCommands().performPrefixedCommand(op, "paralleltick routes") == 0,
                        "Duplicate command accepted");
                if (live) {
                    for (String other : new String[]{"boxes", "workload 20", "profile 20", "sample 16"}) {
                        test.assertTrue(server.getCommands().performPrefixedCommand(op, "paralleltick " + other) == 0,
                                "Overlapping diagnostic " + other);
                    }
                }
                test.runAfterDelay(1, this::poll);
            } catch (Throwable failure) {
                cleanup();
                throw failure;
            }
        }

        private Query query(Surface m, int goalX) {
            var nav = pig.getNavigation().getNodeEvaluator();
            var profile = new Profile(pig.getBbWidth(), pig.getBbHeight(), pig.maxUpStep(),
                    (float) pig.getAttributeValue(Attributes.FOLLOW_RANGE),
                    pig.getPathfindingMalus(BlockPathTypes.WALKABLE), nav.canFloat(), nav.canOpenDoors(),
                    nav.canPassDoors(), nav.canWalkOverFences(), 256);
            var start = pig.blockPosition();
            return new Query(pig.getUUID().getMostSignificantBits(), pig.getUUID().getLeastSignificantBits(),
                    m.cell(start.getX(), start.getY(), start.getZ()), 8 * 16 + goalX, profile);
        }

        private int[] vanilla(Surface m, int goalX) {
            var target = base.offset(goalX, 0, 8);
            var nav = pig.getNavigation();
            nav.stop();
            pig.setOnGround(true);
            long begin = System.nanoTime();
            var path = nav.createPath(target, 0);
            vanillaNs += System.nanoTime() - begin;
            test.assertTrue(path != null && path.canReach() && target.equals(path.getTarget()), "Missing vanilla path");
            int[] reference = new int[path.getNodeCount()];
            for (int i = 0; i < reference.length; i++) {
                var p = path.getNodePos(i);
                reference[i] = m.cell(p.getX(), p.getY(), p.getZ());
                test.assertTrue(m.open(reference[i]), "Game left modeled layer at " + p);
            }
            return reference;
        }

        private void submit() {
            long begin = System.nanoTime();
            captured = Slice.capture(level, base);
            test.assertTrue(captured != null, "Route fixture unloaded");
            var m = captured.map();
            queries = new Query[]{query(m, 11),query(m, 12)};
            submitted = level.getServer().getTickCount();
            long ready = System.nanoTime();
            captureNs += ready - begin;
            batch = workers.submit(submitted, 40, m, queries);
            dispatchNs += System.nanoTime() - ready;
            test.assertTrue(batch != null, "Rejected valid route");
        }

        private void stale(int now, Surface m, Query q) {
            test.assertTrue(batch.compare(now, m, 0, q, null) == Verdict.STALE, "Accepted stale route");
            rejected++;
        }

        private void poll() {
            try {
                test.assertTrue(++attempt < 100, "Route survey or prediction timeout");
                if (batch == null) {
                    if (!live || commandDone) submit();
                } else if (batch.finished()) {
                    int now = level.getServer().getTickCount();
                    longestNs += batch.longestSearchNanos();
                    long begin = System.nanoTime();
                    Slice latest = Slice.capture(level, base);
                    test.assertTrue(captured.unchanged(latest) && batch.contributors() == 2, "Missing lane or changed input");
                    var m = latest.map();
                    verifyNs += System.nanoTime() - begin;
                    for (int i = 0; i < 2; i++) {
                        var expected = vanilla(m, 11+i);
                        long comparison = System.nanoTime();
                        var q = query(m, 11+i);
                        var verdict = batch.compare(now, m, i, q, expected);
                        verifyNs += System.nanoTime() - comparison;
                        test.assertTrue(verdict == Verdict.MATCH,
                                "Prediction mismatch " + Arrays.toString(expected));
                        boolean crossed = Arrays.stream(expected).anyMatch(v -> v == 136);
                        test.assertTrue(crossed == (checks >= 2), "Unexpected shortcut " + Arrays.toString(expected));
                        checks++;
                    }
                    if (checks == 4) {
                        test.assertTrue(rejected == 4 && commandDone == live, "Missing invalidation or command");
                        cleanup();
                        System.out.println("PT_ROUTE_COST batches=2 paths=4 captureNs=" + captureNs
                                + " dispatchNs=" + dispatchNs + " verifyNs=" + verifyNs
                                + " longestNs=" + longestNs + " vanillaNs=" + vanillaNs);
                        System.out.println("PT_ROUTES workers=2 batches=2 paths=4 stale=4 shortcut=true mismatches=0 command=" + live);
                        test.succeed();
                        return;
                    }
                    stale(now, m, query(m, 12)); // changed goal
                    stale(submitted + 41, m, queries[0]); // expired across the configured deadline
                    float old = pig.getPathfindingMalus(BlockPathTypes.WALKABLE);
                    pig.setPathfindingMalus(BlockPathTypes.WALKABLE, old+1);
                    stale(now, m, query(m, 11)); // changed movement cost
                    pig.setPathfindingMalus(BlockPathTypes.WALKABLE, old);
                    for (int h = 0; h < 3; h++) level.setBlock(base.offset(8, h, 8),
                            Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                    var opened = Slice.capture(level, base);
                    test.assertTrue(!captured.unchanged(opened), "Missed off-route shortcut");
                    stale(now, opened.map(), queries[0]);
                    submit();
                }
                test.runAfterDelay(1, this::poll);
            } catch (Throwable failure) {
                cleanup();
                throw failure;
            }
        }
    }
}
