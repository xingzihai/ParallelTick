package dev.paralleltick.forge;

import dev.paralleltick.core.live.SharedWorkers;
import dev.paralleltick.core.live.WorkBudget;
import dev.paralleltick.core.live.WorkBudget.Survey;
import dev.paralleltick.core.client.RenderBudget;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Permission-gated, opt-in, one-shot occupancy survey. No automatic world scans. */
final class BoxSurvey {
    private record Run(CommandSourceStack source, ServerLevel level, AABB area, List<AABB> queries,
                       NearbyBoxes.Prediction prediction, int tick, WorkBudget budget, String direct) {}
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
        WorkBudget budget = LiveSort.budget(server);
        int idle = workers == null ? 0 : workers.availableBackground();
        if (budget == null || !budget.ready(idle, RenderBudget.shouldYield(server))) {
            source.sendFailure(Component.literal("ParallelTick | 共享线程繁忙或正在为渲染退让，请稍后重试。"));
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
        var bodies = level.getEntitiesOfClass(LivingEntity.class, area);
        int lanes = budget.boxLanes(now, idle, bodies.size(), queries.size());
        if (lanes == WorkBudget.DIRECT) {
            String text = summary(NearbyBoxes.direct(level, bodies, queries), null);
            state.pending = new Run(source, level, area, queries, null, now, budget, text);
            source.sendSuccess(() -> Component.literal("ParallelTick | 小批次已在主线程完成，刻末报告。"), false);
            return 1;
        }
        var prediction = lanes == 0 ? null : state.boxes.submit(level, area, queries, bodies, lanes);
        if (prediction == null) {
            source.sendFailure(Component.literal("ParallelTick | 无可用批次。区域内需有 1 到 4096 个有效生物。"));
            return 0;
        }
        budget.surveyed(Survey.BOXES, now, lanes);
        state.pending = new Run(source, level, area, queries, prediction, now, budget, null);
        source.sendSuccess(() -> Component.literal("ParallelTick | 已提交当前区块的 64 个包围盒查询。"), false);
        return 1;
    }

    void endTick(MinecraftServer server) {
        if (sessions.isEmpty()) return;
        State state = sessions.get(server);
        if (state == null) return;
        Run run = state.pending;
        if (run == null || (run.prediction != null && server.getTickCount() == run.tick && !run.prediction.ready())) return;
        state.pending = null;
        boolean accepted = false;
        try {
            if (server.getLevel(run.level.dimension()) == run.level && LiveSort.surveyEnabled(server)) {
                String message = run.direct;
                if (run.prediction != null) {
                    var result = state.boxes.resolve(run.prediction, run.level, run.area, run.queries);
                    accepted = result.outcome() == NearbyBoxes.Outcome.ACCEPTED;
                    message = summary(result, run.prediction);
                }
                String text = message;
                run.source.sendSuccess(() -> Component.literal(text), false);
            }
        } catch (RuntimeException | LinkageError failure) {
            System.getLogger(BoxSurvey.class.getName()).log(System.Logger.Level.WARNING,
                    "Abandoned occupancy survey", failure);
        } finally {
            state.boxes.discard(run.prediction);
            if (run.prediction != null) run.budget.resolved(Survey.BOXES, accepted);
        }
    }

    private static String summary(NearbyBoxes.Result result, NearbyBoxes.Prediction prediction) {
        int peak = 0, occupied = 0;
        for (var row : result.rows()) {
            peak = Math.max(peak, row.size());
            if (!row.isEmpty()) occupied++;
        }
        return "ParallelTick | 区域生物 " + result.bodies() + "，有生物的格子 " + occupied
                + "/64，单格最多 " + peak + "，有效工作线程 " + result.workers()
                + "，索引复用 " + (prediction != null && result.outcome() == NearbyBoxes.Outcome.ACCEPTED ? prediction.reusedBodies() : 0)
                + "，" + (prediction == null ? "主线程即时查询" : result.outcome());
    }

    void close(MinecraftServer server) {
        State state = sessions.remove(server);
        if (state != null) state.boxes.close();
    }
}
