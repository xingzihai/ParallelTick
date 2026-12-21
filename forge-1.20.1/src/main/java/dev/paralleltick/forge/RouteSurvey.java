package dev.paralleltick.forge;

import dev.paralleltick.core.live.SharedWorkers;
import com.mojang.logging.LogUtils;
import dev.paralleltick.core.navigation.FlatRoutes.Profile;
import dev.paralleltick.core.navigation.FlatRoutes.Query;
import dev.paralleltick.core.navigation.FlatRoutes.Surface;
import dev.paralleltick.core.navigation.RoutePredictions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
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
        Run pending;
        State(SharedWorkers workers) { this.workers = new RoutePredictions(workers, 2); }
    }

    /** Keep every sampled state on the server thread. Workers get only the numeric surface. */
    public static final class Slice {
        private final ServerLevel level;
        private final BlockPos anchor;
        private final BlockState[] states;
        private final Surface map;

        private Slice(ServerLevel level, BlockPos anchor, BlockState[] states, byte[] cells) {
            this.level = level;
            this.anchor = anchor;
            this.states = states;
            // The world identity is checked by reference in unchanged(), never by a hash.
            this.map = new Surface(0, anchor.getX(), anchor.getY(), anchor.getZ(), 16, 16, cells);
        }

        public Surface map() { return map; }

        public boolean unchanged(Slice check) {
            if (check == null || level != check.level || !map.same(check.map)) return false;
            for (int i = 0; i < states.length; i++) if (states[i] != check.states[i]) return false;
            return true;
        }

        /** No chunk tickets, shape queries, entity calls, predicates, navigation or RNG. */
        public static Slice capture(ServerLevel level, BlockPos feet) {
            if (!level.getServer().isSameThread()) throw new IllegalStateException("Off-thread terrain read");
            int y = feet.getY(), x = feet.getX() & ~15, z = feet.getZ() & ~15;
            if (y <= level.getMinBuildHeight() || y > level.getMaxBuildHeight() - 3) return null;
            var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) return null;
            var pos = new BlockPos.MutableBlockPos();
            var states = new BlockState[1024];
            byte[] cells = new byte[256];
            for (int i = 0; i < 256; i++) {
                int j = i * 4;
                for (int h = 0; h < 4; h++) {
                    pos.set(x + (i & 15), y - 1 + h, z + (i >> 4));
                    states[j+h] = chunk.getBlockState(pos);
                }
                var floor = states[j].getBlock();
                if ((floor == Blocks.STONE || floor == Blocks.COBBLESTONE
                        || floor == Blocks.DIRT || floor == Blocks.GRASS_BLOCK)
                        && states[j+1].getBlock() == Blocks.AIR && states[j+2].getBlock() == Blocks.AIR
                        && states[j+3].getBlock() == Blocks.AIR) cells[i] = 1;
            }
            return new Slice(level, new BlockPos(x, y, z), states, cells);
        }
    }

    private record Run(CommandSourceStack source, Slice captured, int tick, long captureNs,
                       long launchNs, Query[] jobs, RoutePredictions.Batch batch) {}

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
        if (workers == null || workers.availableBackground() == 0) {
            source.sendFailure(Component.literal("ParallelTick | 共享线程繁忙，请稍后重试。"));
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
            var map = captured.map;
            int start = map.cell(feet.getX(), feet.getY(), feet.getZ());
            if (!map.open(start)) return fail(source, "请站在石头、圆石、泥土或草方块上，脚部起连续三格需为空气。");
            Query[] jobs = targets(map, start);
            if (jobs.length < 2) return fail(source, "同区块同高度需要至少两个距离达到四格的开阔目标。");
            long prepared = System.nanoTime();
            var batch = state.workers.submit(tick, TTL, map, jobs);
            if (batch == null) return fail(source, "未提交路径任务。");
            state.pending = new Run(source, captured, tick, prepared-begin,
                    System.nanoTime()-prepared, jobs, batch);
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
        try {
            var original = run.captured;
            if (expired || !LiveSort.surveyEnabled(server) || run.batch.contributors() == 0 || server.getLevel(original.level.dimension()) != original.level) {
                fail(run.source, "诊断过期、未完成或维度已更换，已丢弃。");
                return;
            }
            long begin = System.nanoTime();
            Slice current = Slice.capture(original.level, original.anchor);
            if (!original.unchanged(current)) {
                fail(run.source, "地形变化或区块已卸载，已丢弃全部预测。");
                return;
            }
            int found = 0;
            for (int i = 0; i < run.jobs.length; i++) {
                if (run.batch.length(now, current.map, i, run.jobs[i]) > 0) found++;
            }
            long check = System.nanoTime() - begin;
            String text = "ParallelTick | 仅平面模型，预测可达 " + found + "/" + run.jobs.length
                    + "，工作线程 " + run.batch.contributors() + "，耗时（微秒） 采集 " + run.captureNs/1000
                    + "，启动与提交 " + run.launchNs/1000 + "，最长分片 " + run.batch.longestSearchNanos()/1000
                    + "，复验 " + check/1000 + "。实际生物导航未改动。";
            run.source.sendSuccess(() -> Component.literal(text), false);
        } catch (RuntimeException failure) {
            LOG.warn("Cannot verify route sample", failure);
        } finally {
            state.pending = null;
        }
    }
}
