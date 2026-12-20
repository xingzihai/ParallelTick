package dev.paralleltick.forge.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.paralleltick.core.client.FrameWindow;
import dev.paralleltick.core.client.RenderBudget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.lang.ref.WeakReference;

/** Local-only diagnostics. The physical server never loads this class. */
@Mod.EventBusSubscriber(modid = "paralleltick", value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class FrameCommands {
    private static FrameWindow window;
    private static WeakReference<ClientLevel> level;
    private static String result = "idle";

    private FrameCommands() {}

    @SubscribeEvent
    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("ptframes")
                .executes(ctx -> begin(300))
                .then(Commands.argument("frames", IntegerArgumentType.integer(FrameWindow.MIN, FrameWindow.MAX))
                        .executes(ctx -> begin(IntegerArgumentType.getInteger(ctx, "frames"))))
                .then(Commands.literal("status").executes(ctx -> status()))
                .then(Commands.literal("cancel").executes(ctx -> cancel())));
    }

    private static int begin(int frames) {
        Minecraft mc = Minecraft.getInstance();
        if (window != null) return say("已有采样正在运行。用 /ptframes status 查看进度。", 0);
        if (mc.level == null || mc.player == null) return say("请进入世界后再采样。", 0);
        window = new FrameWindow(frames);
        level = new WeakReference<>(mc.level);
        result = "running";
        return say("将记录 " + frames + " 个帧间隔。暂停或窗口失焦时中断计时。", 1);
    }

    private static int status() {
        Object local = Minecraft.getInstance().getSingleplayerServer();
        String budget = local == null ? "remote" : RenderBudget.shouldYield(local) ? "yield" : "normal";
        return say((window == null ? result : "running " + window.summary()) + " budget=" + budget, 1);
    }

    private static int cancel() {
        if (window == null) return say("没有正在运行的采样。", 0);
        reset("cancelled");
        return say("已取消帧间隔采样。", 1);
    }

    private static int say(String message, int code) {
        Minecraft.getInstance().gui.getChat().addMessage(Component.literal("ParallelTick | " + message));
        return code;
    }

    private static void reset(String status) {
        result = status;
        window = null;
        level = null;
    }

    @SubscribeEvent
    public static void frame(TickEvent.RenderTickEvent event) {
        if (window == null || event.phase != TickEvent.Phase.START) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !level.refersTo(mc.level)) {
            reset("level-changed");
            return;
        }
        if (mc.player == null || mc.isPaused() || !mc.isWindowActive() || mc.getOverlay() != null) {
            window.interrupt();
            return;
        }
        window.frame(System.nanoTime());
        if (window.done()) {
            reset("done " + window.summary());
            status();
        }
    }

    @SubscribeEvent
    public static void budget(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        if (server == null || mc.level == null || mc.player == null || mc.isPaused()
                || !mc.isWindowActive() || mc.getOverlay() != null) {
            RenderBudget.clear();
            return;
        }
        RenderBudget.update(server, mc.getFps(), mc.options.framerateLimit().get());
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        reset("idle");
        RenderBudget.clear();
    }
}
