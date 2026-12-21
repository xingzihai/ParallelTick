package dev.paralleltick.forge;

import dev.paralleltick.core.live.SharedWorkers;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Permission-gated, opt-in, one-shot occupancy survey. No automatic world scans. */
final class BoxSurvey {
    private record Run(CommandSourceStack source, ServerLevel level, AABB area, List<AABB> queries,
                       NearbyBoxes.Prediction prediction, int tick) {}
    private static final class State {
        final NearbyBoxes boxes;
        Run pending;
        int previous;
        boolean requested;
        State(SharedWorkers workers) { boxes = new NearbyBoxes(workers); }
    }
    private final Map<MinecraftServer, State> sessions = new ConcurrentHashMap<>();

    boolean busy(MinecraftServer server) {
        State state = sessions.get(server);
        return state != null && state.pending != null;
    }

    int start(CommandSourceStack source, SharedWorkers workers) {
        MinecraftServer server = source.getServer();
        if (!server.isSameThread()) return 0;
        if (workers == null || workers.availableBackground() == 0) {
            source.sendFailure(Component.literal("ParallelTick | 共享线程繁忙，请稍后重试。"));
            return 0;
        }
        State state = sessions.computeIfAbsent(server, key -> new State(workers));
        int now = server.getTickCount();
        if (state.pending != null || (state.requested && Integer.compareUnsigned(now - state.previous, 20) < 0)) {
            source.sendFailure(Component.literal("ParallelTick | 每 20 刻最多一次包围盒诊断。"));
            return 0;
        }
        state.previous = now;
        state.requested = true;
        var pos = source.getPosition();
        int x = (int)Math.floor(pos.x) & ~15, z = (int)Math.floor(pos.z) & ~15;
        AABB area = new AABB(x, pos.y - 8, z, x + 16, pos.y + 8, z + 16);
        List<AABB> queries = new ArrayList<>(64);
        for (int i = 0; i < 16; i += 2) {
            for (int j = 0; j < 16; j += 2) {
                queries.add(new AABB(x + i, area.minY, z + j, x + i + 2, area.maxY, z + j + 2));
            }
        }
        ServerLevel level = source.getLevel();
        var prediction = state.boxes.submit(level, area, queries);
        if (prediction == null) {
            source.sendFailure(Component.literal("ParallelTick | 无可用批次。区域内需有 1 到 4096 个有效生物。"));
            return 0;
        }
        state.pending = new Run(source, level, area, queries, prediction, now);
        source.sendSuccess(() -> Component.literal("ParallelTick | 已提交当前区块的 64 个包围盒查询。"), false);
        return 1;
    }

    void endTick(MinecraftServer server) {
        if (sessions.isEmpty()) return;
        State state = sessions.get(server);
        if (state == null) return;
        Run run = state.pending;
        if (run == null || (server.getTickCount() == run.tick && !run.prediction.ready())) return;
        state.pending = null;
        try {
            if (server.getLevel(run.level.dimension()) == run.level && LiveSort.surveyEnabled(server)) {
                finish(state, run);
            }
        } catch (RuntimeException | LinkageError failure) {
            System.getLogger(BoxSurvey.class.getName()).log(System.Logger.Level.WARNING,
                    "Abandoned occupancy survey", failure);
        } finally {
            state.boxes.discard(run.prediction);
        }
    }

    private static void finish(State state, Run run) {
        var result = state.boxes.resolve(run.prediction, run.level, run.area, run.queries);
        int peak = 0, occupied = 0;
        for (var row : result.rows()) {
            peak = Math.max(peak, row.size());
            if (!row.isEmpty()) occupied++;
        }
        String message = "ParallelTick | 区域生物 " + result.bodies() + "，有生物的格子 " + occupied
                + "/64，单格最多 " + peak + "，有效工作线程 " + result.workers()
                + "，索引复用 " + (result.outcome() == NearbyBoxes.Outcome.ACCEPTED ? run.prediction.reusedBodies() : 0)
                + "，" + result.outcome();
        run.source.sendSuccess(() -> Component.literal(message), false);
    }

    void close(MinecraftServer server) {
        State state = sessions.remove(server);
        if (state != null) state.boxes.close();
    }
}
