package dev.paralleltick.forge;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.logging.LogUtils;
import dev.paralleltick.core.probe.DistanceProbe;
import dev.paralleltick.forge.boot.ProfileGate;
import dev.paralleltick.core.runtime.L4Session;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

import java.util.Map;
import java.util.List;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.concurrent.ConcurrentHashMap;

@Mod(ParallelTick.ID)
public final class ParallelTick {
    public static final String ID = "paralleltick";
    private static final Logger LOG = LogUtils.getLogger();
    private final Map<MinecraftServer, L4Session<ServerLevel>> sessions = new ConcurrentHashMap<>();
    private final Map<MinecraftServer, ObserverHooks> profiles = new ConcurrentHashMap<>();
    private final BoxSurvey boxes = new BoxSurvey();
    private final RouteSurvey routes = new RouteSurvey();
    private final ForgeConfigSpec.BooleanValue allowSamples;
    private final ForgeConfigSpec.IntValue workers;
    private final ForgeConfigSpec.BooleanValue allowLive;
    private final ForgeConfigSpec.ConfigValue<List<? extends String>> disabledFor;

    public ParallelTick(FMLJavaModLoadingContext context) {
        var config = new ForgeConfigSpec.Builder();
        allowSamples = config.comment("Allow bounded, operator-triggered L4 diagnostics. Does not control internal sort timing. Use -Dparalleltick.costSampling=true for detailed timing.")
                .worldRestart().define("allowSamples", true);
        allowLive = config.comment("Use verified stable order reuse on the supported Forge installation.",
                        "To disable injection at launch, use -Dparalleltick.disableLive=true.")
                .worldRestart().define("allowLive", true);
        workers = config.comment("Shared workers per server (1-9). 0 selects 1-4 automatically, up to 2 in single-player.")
                .worldRestart().defineInRange("workers", 0, 0, 9);
        disabledFor = config.comment("If any listed mod ID is loaded, limit profile to server tick times.",
                        "This controls sampling only. Omit the deepProfile JVM option to avoid injecting observers.")
                .worldRestart().defineListAllowEmpty(List.of("deepDisabledForMods"), List.<String>of(),
                        value -> value instanceof String id && id.matches("[a-z][a-z0-9_]{1,63}"));
        context.registerConfig(ModConfig.Type.SERVER, config.build());

        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(this::started);
        bus.addListener(this::tick);
        bus.addListener(this::registerCommands);
        bus.addListener(routes::unloaded);
        bus.addListener(this::stopping);
        bus.addListener(this::stopped);
    }

    private void started(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        int max = workerCount();
        if (!server.isDedicatedServer() && workers.get() == 0) max = Math.min(2, max);
        var adapter = new Forge1201Adapter(allowSamples.get(), disabledFor.get());
        L4Session<ServerLevel> session;
        try {
            session = new L4Session<>(adapter, max);
        } catch (RuntimeException | LinkageError failure) {
            close(server);
            LOG.warn("ParallelTick disabled for this session. Cannot verify the environment.", failure);
            return;
        }
        var old = sessions.put(server, session);
        if (old != null) old.close();
        String veto = ProfileGate.DEEP ? "deep-profile" : ProfileGate.OFF ? "jvm-off"
                : !allowLive.get() ? "world-off" : session.orderVeto();
        LiveSort.start(server, Boolean.getBoolean("paralleltick.serial") ? null : session.workers(), veto);
        LOG.info("ParallelTick {} | detail={}", session.status(LiveSort.stats()), detail(session));
    }

    private int workerCount() {
        int max = workers.get();
        return max == 0 ? Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 2)) : max;
    }

    private static String detail(L4Session<?> session) {
        if (!session.timingAllowed()) return "disabled";
        return ProfileGate.DEEP && session.observationAllowed() ? "deep" : "ticks";
    }

    private void tick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            boxes.endTick(event.getServer());
            routes.endTick(event.getServer());
        }
        LiveSort.tickWorkload(event.getServer(), event.phase == TickEvent.Phase.START);
        if (profiles.isEmpty()) return;
        var server = event.getServer();
        var profile = profiles.get(server);
        if (profile == null || profile.done()) return;
        if (event.phase == TickEvent.Phase.START) profile.beginTick();
        else {
            // Forge 47 writes tickTimes before posting the END event.
            int tick = server.getTickCount();
            long[] times = server.tickTimes;
            profile.endTick(tick, times.length == 100 && tick >= 0 ? times[tick % 100] : -1);
        }
    }

    private void stopping(ServerStoppingEvent event) { close(event.getServer()); }
    private void stopped(ServerStoppedEvent event) { close(event.getServer()); }

    private void close(MinecraftServer server) {
        boxes.close(server);
        routes.close(server);
        LiveSort.stop(server);
        var profile = profiles.remove(server);
        if (profile != null) profile.close();
        var removed = sessions.remove(server);
        if (removed != null) {
            removed.close();
            LOG.info("ParallelTick L4 session closed");
        }
    }

    private void registerCommands(RegisterCommandsEvent event) {
        // Command trees can be rebuilt before or after the session starts.
        event.getDispatcher().register(Commands.literal(ID)
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                .then(Commands.literal("costs").executes(ctx -> {
                    String report = "ParallelTick | 排序抽样（累计纳秒） " + LiveSort.costReport();
                    ctx.getSource().sendSuccess(() -> Component.literal(report), false);
                    return 1;
                }))
                .then(Commands.literal("compat")
                        .executes(ctx -> compat(ctx.getSource(), null))
                        .then(Commands.argument("modid", StringArgumentType.word()).executes(ctx ->
                                compat(ctx.getSource(), StringArgumentType.getString(ctx, "modid")))))
                .then(Commands.literal("workload")
                        .executes(ctx -> workload(ctx.getSource(), 0))
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(20, 1200))
                                .executes(ctx -> workload(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "ticks")))))
                .then(Commands.literal("analyze")
                        .executes(ctx -> beginProfile(ctx.getSource(), 200, true))
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(20, 1200))
                                .executes(ctx -> beginProfile(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "ticks"), true))))
                .then(Commands.literal("bottleneck").executes(ctx -> report(ctx.getSource(), "bottleneck")))
                .then(Commands.literal("efficiency").executes(ctx -> report(ctx.getSource(), "efficiency")))
                .then(Commands.literal("slowticks").executes(ctx -> report(ctx.getSource(), "slowticks")))
                .then(Commands.literal("profile")
                        .executes(ctx -> profile(ctx.getSource(), 100))
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(20, 1200))
                                .executes(ctx -> profile(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "ticks")))))
                .then(Commands.literal("routes").executes(ctx -> {
                    var source = ctx.getSource();
                    if (!surveyAllowed(source.getServer())) return failure(source, "诊断已禁用、正在运行或环境未验证。");
                    return routes.start(source, LiveSort.workers(source.getServer()));
                }))
                .then(Commands.literal("boxes").executes(ctx -> {
                    var source = ctx.getSource();
                    if (!surveyAllowed(source.getServer())) return failure(source, "诊断已禁用、正在运行或环境未验证。");
                    return boxes.start(source, LiveSort.workers(source.getServer()));
                }))
                .then(Commands.literal("sample")
                        .executes(ctx -> sample(ctx.getSource(), DistanceProbe.MAX_POINTS))
                        .then(Commands.argument("limit", IntegerArgumentType.integer(2, DistanceProbe.MAX_POINTS))
                                .executes(ctx -> sample(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "limit"))))));
    }

    private int status(CommandSourceStack source) {
        var session = sessions.get(source.getServer());
        if (session == null) return failure(source, "当前服务端会话未就绪。");
        var profile = profiles.get(source.getServer());
        String message = "ParallelTick " + session.status(LiveSort.stats()) + " | detail=" + detail(session)
                + (profile == null ? " | profile=idle" : " | " + profile.summary());
        source.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    private int compat(CommandSourceStack source, String id) {
        var session = sessions.get(source.getServer());
        if (session == null) return failure(source, "当前服务端会话未就绪。");
        var ids = id == null ? List.of("twilightforest", "create", "modernfix", "kubejs", "ae2", "mekanism", "embeddium")
                : List.of(id);
        StringBuilder out = new StringBuilder("ParallelTick L4 | ").append(LiveSort.stats()).append(" | detail=").append(detail(session))
                .append(" | deepRequested=").append(ProfileGate.DEEP);
        if (!session.observationAllowed()) out.append(" | ").append(session.observationReason());
        out.append(" | 加载版本（兼容性需另行验证）");
        for (String mod : ids) out.append(" ").append(mod).append("=").append(session.modVersion(mod));
        source.sendSuccess(() -> Component.literal(out.toString()), false);
        return 1;
    }

    private int workload(CommandSourceStack source, int ticks) {
        if (ticks > 0 && (boxes.busy(source.getServer()) || routes.busy(source.getServer()))) return failure(source, "已有空间诊断正在运行。");
        var server = source.getServer();
        var session = sessions.get(server);
        if (session == null || !server.isSameThread()) return failure(source, "当前服务端会话未就绪。");
        if (!session.timingAllowed()) return failure(source, "当前兼容策略禁止采样。");
        var profile = profiles.get(server);
        if (ticks > 0 && (LiveSort.measuring() || session.busy() || (profile != null && !profile.done())))
            return failure(source, "已有诊断正在运行。");
        String result = LiveSort.workload(server, ticks, session.observationAllowed());
        String help = ticks > 0 ? " 从下一刻开始，包含诊断耗时。用 /paralleltick workload 查看结果。" : "";
        source.sendSuccess(() -> Component.literal("ParallelTick | " + result + help), false);
        return 1;
    }

    private boolean surveyAllowed(MinecraftServer server) {
        if (!server.isSameThread()) return false;
        var session = sessions.get(server);
        var profile = profiles.get(server);
        return session != null && allowSamples.get() && allowLive.get()
                && !ProfileGate.OFF && !ProfileGate.DEEP && !Boolean.getBoolean("paralleltick.serial")
                && session.orderVeto() == null && session.observationAllowed()
                && LiveSort.surveyEnabled(server) && !LiveSort.measuring()
                && !session.busy() && !boxes.busy(server) && !routes.busy(server)
                && (profile == null || profile.done());
    }

    private int report(CommandSourceStack source, String command) {
        var server = source.getServer();
        if (!server.isSameThread()) return failure(source, "仅限服务端主线程。");
        ObserverHooks window = profiles.get(server);
        String result = window == null ? null : window.report(command);
        if (result == null) return failure(source, "请先运行 /paralleltick analyze 200。");
        source.sendSuccess(() -> Component.literal("ParallelTick | " + result), false);
        return 1;
    }

    private int profile(CommandSourceStack source, int ticks) {
        return beginProfile(source, ticks, false);
    }

    private int beginProfile(CommandSourceStack source, int ticks, boolean analyze) {
        if (boxes.busy(source.getServer()) || routes.busy(source.getServer())) return failure(source, "已有空间诊断正在运行。");
        var server = source.getServer();
        var session = sessions.get(server);
        if (session == null || !server.isSameThread()) return failure(source, "当前服务端会话未就绪。");
        if (!session.timingAllowed()) return failure(source, "当前兼容策略禁止采样。");
        var previous = profiles.get(server);
        if (LiveSort.measuring() || session.busy() || (previous != null && !previous.done())) return failure(source, "已有诊断正在运行。");
        if (previous != null) previous.close();
        boolean deep = ProfileGate.DEEP && session.observationAllowed();
        profiles.put(server, new ObserverHooks(ticks, Math.min(8, session.workers().size()), deep, analyze));
        if (analyze) {
            String info = deep ? "含分项计时，独占时间只扣除已观测子调用。" : "仅记录整刻和计数器。";
            source.sendSuccess(() -> Component.literal("ParallelTick | analysis=running 从下一刻起采集 " + ticks
                    + " 刻。" + info + " 用 /paralleltick bottleneck、efficiency、slowticks 查看。"), false);
            return 1;
        }
        source.sendSuccess(() -> Component.literal((deep ? "深度对照" : "整刻耗时") + "，从下一刻起计时 " + ticks
                + " 刻，包含诊断开销。用 /paralleltick status 查看结果。"), false);
        return 1;
    }

    private int sample(CommandSourceStack source, int limit) {
        if (boxes.busy(source.getServer()) || routes.busy(source.getServer())) return failure(source, "已有空间诊断正在运行。");
        var profile = profiles.get(source.getServer());
        if (LiveSort.measuring() || (profile != null && !profile.done())) return failure(source, "已有诊断正在运行。");
        var session = sessions.get(source.getServer());
        if (session == null) return failure(source, "当前服务端会话未就绪。");
        try {
            return switch (session.sample(source.getLevel(), limit)) {
                case ACCEPTED -> {
                    source.sendSuccess(() -> Component.literal("已提交只读对照。用 /paralleltick status 查看结果。"), false);
                    yield 1;
                }
                case TOO_FEW -> failure(source, "当前维度至少需要两个已加载的实体。");
                case DISABLED -> failure(source, session.status(LiveSort.stats()));
                case REJECTED -> failure(source, "任务尚未结束或坐标无效，本次未提交。");
                case OFF_THREAD, CLOSED -> failure(source, "本次请求不在有效的服务端会话中。");
            };
        } catch (RuntimeException | LinkageError failure) {
            LOG.warn("Cannot capture a diagnostic sample", failure);
            return failure(source, "无法读取样本，已取消本次诊断。请查看日志。");
        }
    }

    private static int failure(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal("ParallelTick | " + message));
        return 0;
    }
}
