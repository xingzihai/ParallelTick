package dev.paralleltick.core.client;

public final class FrameWindowTest {
    private static final long S = 1_000_000_000L;

    public static void main(String[] args) throws InterruptedException {
        for (int invalid : new int[]{-1, 0, FrameWindow.MIN - 1, FrameWindow.MAX + 1}) {
            try {
                new FrameWindow(invalid);
                throw new AssertionError("accepted invalid frame count");
            } catch (IllegalArgumentException expected) { }
        }
        FrameWindow window = new FrameWindow(100);
        long time = Long.MAX_VALUE - 5_000_000L;
        window.frame(time);
        window.frame(time);
        assert window.summary().equals("frames=0/100 gaps=0");
        for (long ms = 100; ms > 0; ms--) {
            if (ms == 50) {
                window.interrupt();
                window.interrupt();
                time += 30 * S;
                window.frame(time);
                assert window.summary().equals("frames=50/100 gaps=1");
            }
            time += ms * 1_000_000L;
            window.frame(time);
        }
        window.interrupt();
        window.frame(time + 20 * S);
        assert window.done();
        assert window.summary().equals("frames=100/100 gaps=1 fps=19.8 avg=50.500ms "
                + "p50=50.000ms p95=95.000ms p99=99.000ms max=100.000ms") : window.summary();
        FrameWindow max = new FrameWindow(FrameWindow.MAX);
        for (int i = 0; i <= FrameWindow.MAX; i++) max.frame(10_000_000L * i);
        assert max.summary().contains("fps=100.0");
        // Equal values, distinct server identities. Only the active server sees the signal.
        Object a = new String("world"), b = new String("world");
        assert !RenderBudget.shouldYield(a);
        RenderBudget.updateAt(a, 1, 60, 0);
        for (int i = 1; i <= 40; i++) RenderBudget.updateAt(a, 30, 30, i * S / 20);
        assert !RenderBudget.shouldYieldAt(a, 2 * S);
        RenderBudget.updateAt(a, 30, 60, 3 * S);
        RenderBudget.updateAt(a, 30, 60, 3 * S + 1);
        assert !RenderBudget.shouldYieldAt(a, 3 * S + 1);
        RenderBudget.updateAt(a, 30, 60, 4 * S);
        assert RenderBudget.shouldYieldAt(a, 4 * S);
        assert !RenderBudget.shouldYieldAt(null, 4 * S);
        assert !RenderBudget.shouldYieldAt(b, 4 * S);
        RenderBudget.updateAt(a, 47, 60, 5 * S);
        assert RenderBudget.shouldYieldAt(a, 5 * S);
        assert !RenderBudget.shouldYieldAt(a, 8 * S);
        RenderBudget.updateAt(a, 50, 60, 6 * S);
        assert !RenderBudget.shouldYieldAt(a, 6 * S);
        RenderBudget.updateAt(a, 20, 60, 7 * S);
        RenderBudget.updateAt(b, 20, 60, 8 * S);
        assert !RenderBudget.shouldYieldAt(b, 8 * S);
        long base = System.nanoTime();
        for (int i = 2; i >= 0; i--) RenderBudget.updateAt(a, 20, 60, base - i * S);
        boolean[] visible = {false};
        Thread server = new Thread(() -> visible[0] = RenderBudget.shouldYield(a));
        server.start();
        server.join();
        assert visible[0];
        RenderBudget.clear();
        assert !RenderBudget.shouldYield(a);
        System.out.println("FrameWindowTest passed");
    }
}
