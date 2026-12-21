package dev.paralleltick.forge;

import dev.paralleltick.core.live.SharedWorkers;
import dev.paralleltick.core.live.WorkBudget;
import dev.paralleltick.core.live.WorkBudget.Survey;
import dev.paralleltick.core.client.RenderBudget;
import com.mojang.logging.LogUtils;
import dev.paralleltick.core.navigation.FlatRoutes.Profile;
import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.RoutePredictions;
import dev.paralleltick.core.navigation.TerrainRevision;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.event.level.ChunkEvent;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Operator-only, single-chunk flat routing exercise. Never asks live mobs to navigate. */
public final class RouteSurvey {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Profile WALK = new Profile(.9f, .9f, .6f, 48, 0,
            false, false, true, false, 256);
    private static final int TTL = 10;
    private final Map<MinecraftServer, State> sessions = new ConcurrentHashMap<>();

    private static final class State {
        final RoutePredictions workers;
        int last;
        boolean requested;
        volatile Run pending;
        State(SharedWorkers workers) { this.workers = new RoutePredictions(workers, 2); }
    }

    /** Main-thread only. A revision lives at most as long as the pending batch. */
    public static final class Slice {
        private final ServerLevel level;
        private final BlockPos anchor;
        private final TerrainRevision revision;

        private Slice(ServerLevel level, BlockPos anchor, TerrainRevision revision) {
            this.level = level;
            this.anchor = anchor;
            this.revision = revision;
        }

        public Surface map() { return revision.sample(); }

        private static TerrainRevision.Reader<BlockState> reader(LevelChunk chunk, BlockPos anchor) {
            int x = anchor.getX(), y = anchor.getY(), z = anchor.getZ();
            var cursor = new BlockPos.MutableBlockPos();
            return (cell, layer) -> chunk.getBlockState(cursor.set(
                    x + (cell & 15), y - 1 + layer, z + (cell >> 4)));
        }

        private static boolean open(BlockState ground, BlockState feet, BlockState head, BlockState above) {
            var floor = ground.getBlock();
            return (floor == Blocks.STONE || floor == Blocks.COBBLESTONE
                    || floor == Blocks.DIRT || floor == Blocks.GRASS_BLOCK)
                    && feet.getBlock() == Blocks.AIR && head.getBlock() == Blocks.AIR
                    && above.getBlock() == Blocks.AIR;
        }

        /** No chunk tickets, shape queries, entity calls, predicates, navigation or RNG. */
        public static Slice capture(ServerLevel level, BlockPos feet) {
            if (!level.getServer().isSameThread()) throw new IllegalStateException("Off-thread terrain read");
            int y = feet.getY(), x = feet.getX() & ~15, z = feet.getZ() & ~15;
            if (y <= level.getMinBuildHeight() || y > level.getMaxBuildHeight() - 3) return null;
            var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) return null;
            var anchor = new BlockPos(x, y, z);
            var version = new TerrainRevision(level, chunk,
                    chunk.getSection(chunk.getSectionIndex(y - 1)), chunk.getSection(chunk.getSectionIndex(y + 2)),
                    x, y, z, reader(chunk, anchor), Slice::open);
            return new Slice(level, anchor, version);
        }

        /** Always resolve the original dimension and chunk again before reading. */
        public Surface verify() {
            var server = level.getServer();
            if (!server.isSameThread()) throw new IllegalStateException("Off-thread terrain verification");
            if (server.getLevel(level.dimension()) != level) {
                revision.retire();
                return null;
            }
            var chunk = level.getChunkSource().getChunkNow(anchor.getX() >> 4, anchor.getZ() >> 4);
            if (chunk == null) {
                revision.retire();
                return null;
            }
            int y = anchor.getY();
            return revision.verify(level, chunk, chunk.getSection(chunk.getSectionIndex(y - 1)),
                    chunk.getSection(chunk.getSectionIndex(y + 2)));
        }
    }

    /** An unload can veto reuse, never authorize it. Ignore clients and unrelated chunks. */
    void unloaded(ChunkEvent.Unload event) {
        if (sessions.isEmpty() || !(event.getLevel() instanceof ServerLevel level)) return;
        var state = sessions.get(level.getServer());
        var run = state == null ? null : state.pending;
        if (run != null) run.captured.revision.unloaded(event.getChunk());
    }

    private record Run(CommandSourceStack source, Slice captured, int tick, long captureNs,
                       long launchNs, Query[] jobs, RoutePredictions.Batch batch, WorkBudget budget) {}

    boolean busy(MinecraftServer server) {
        State state = sessions.get(server);
        return state != null && state.pending != null;
    }

    void close(MinecraftServer server) {
        State state = sessions.remove(server);
        if (state != null) state.workers.close();
    }

    // A fixed coprime stride sweeps the plane once. Avoid trivial adjacent destinations.
    private static Query[] targets(Surface surface, int start) {
        Query[] selected = new Query[8];
        int count = 0;
        for (int n = 1; n < 256 && count < selected.length; n++) {
            int dest = (start + n * 73) & 255;
            int dx = (dest & 15) - (start & 15), dz = (dest >> 4) - (start >> 4);
            if (surface.open(dest) && dx*dx + dz*dz >= 16)
                selected[count++] = new Query(0, 0, start, dest, WALK);
        }
        return Arrays.copyOf(selected, count);
    }

    private static int fail(CommandSourceStack source, String reason) {
        source.sendFailure(Component.literal("ParallelTick | " + reason));
        return 0;
    }

    int start(CommandSourceStack source, SharedWorkers workers) {
        var server = source.getServer();
        if (!server.isSameThread() || busy(server)) return fail(source, "无法开始路径诊断。");
        WorkBudget budget = LiveSort.budget(server);
        int idle = workers == null ? 0 : workers.availableBackground();
        if (budget == null || !budget.ready(idle, RenderBudget.shouldYield(server))) {
            source.sendFailure(Component.literal("ParallelTick | 共享线程繁忙或正在为渲染退让，请稍后重试。"));
            return 0;
        }
        State state = sessions.computeIfAbsent(server, ignored -> new State(workers));
        int tick = server.getTickCount();
        if (state.requested && Integer.compareUnsigned(tick - state.last, 20) < 0)
            return fail(source, "每 20 刻最多一次路径诊断。");
        state.last = tick;
        state.requested = true;
        try {
            long begin = System.nanoTime();
            var feet = BlockPos.containing(source.getPosition());
            Slice captured = Slice.capture(source.getLevel(), feet);
            if (captured == null) return fail(source, "需要已加载的区块和有效高度。");
            var map = captured.map();
            int start = map.cell(feet.getX(), feet.getY(), feet.getZ());
            if (!map.open(start)) return fail(source, "请站在石头、圆石、泥土或草方块上，脚部起连续三格需为空气。");
            Query[] jobs = targets(map, start);
            if (jobs.length < 2) return fail(source, "同区块同高度需要至少两个距离达到四格的开阔目标。");
            long prepared = System.nanoTime();
            int lanes = budget.routeLanes(tick, idle, jobs.length);
            var batch = lanes == 0 ? null : state.workers.submit(tick, TTL, map, jobs, lanes);
            if (batch == null) return fail(source, "未提交路径任务。");
            budget.surveyed(Survey.ROUTES, tick, lanes);
            state.pending = new Run(source, captured, tick, prepared-begin,
                    System.nanoTime()-prepared, jobs, batch, budget);
            source.sendSuccess(() -> Component.literal("已在当前区块提交平面寻路诊断，结果仅供观察。"), false);
            return 1;
        } catch (RuntimeException failure) {
            close(server);
            LOG.warn("Route diagnostic canceled", failure);
            return fail(source, "路径采集失败。");
        }
    }

    void endTick(MinecraftServer server) {
        if (sessions.isEmpty()) return;
        State state = sessions.get(server);
        if (state == null || state.pending == null) return;
        var run = state.pending;
        int now = server.getTickCount();
        if (now == run.tick) return;
        boolean expired = Integer.compareUnsigned(now - run.tick, TTL) > 0;
        if (!expired && !run.batch.finished()) return;
        boolean verified = false;
        try {
            var original = run.captured;
            if (expired || !LiveSort.surveyEnabled(server) || run.batch.contributors() == 0) {
                fail(run.source, "诊断过期、未完成或已禁用，已丢弃。");
                return;
            }
            long begin = System.nanoTime();
            Surface current = original.verify();
            if (current == null) {
                fail(run.source, "地形、维度或区块已变化，已丢弃全部预测。");
                return;
            }
            int found = 0;
            for (int i = 0; i < run.jobs.length; i++) {
                if (run.batch.length(now, current, i, run.jobs[i]) > 0) found++;
            }
            long check = System.nanoTime() - begin;
            verified = true;
            String text = "ParallelTick | 仅平面模型，预测可达 " + found + "/" + run.jobs.length
                    + "，工作线程 " + run.batch.contributors() + "，耗时（微秒） 采集 " + run.captureNs/1000
                    + "，启动与提交 " + run.launchNs/1000 + "，最长分片 " + run.batch.longestSearchNanos()/1000
                    + "，复验 " + check/1000 + "，地形复验 1024 项。实际生物导航未改动。";
            run.source.sendSuccess(() -> Component.literal(text), false);
        } catch (RuntimeException failure) {
            LOG.warn("Cannot verify route sample", failure);
        } finally {
            run.budget.resolved(Survey.ROUTES, verified);
            state.pending = null;
        }
    }
}
