package dev.paralleltick.benchmark;

import java.util.Arrays;

/** Full ticks with a fixed number of ordinary, non-marker, gravity-free armor stands.
 * The vendor-specific fixture checks EVERY actor before and after each timed window.
 * No manual tick calls and no skipping, sleeping or batching the server simulation.
 */
public final class Density {
    public interface World extends TickSeries.Fixture {
        void checkStands(int count, int advance);
    }

    private static final int[] COUNTS = {128,512,1024,2048,4096};
    private static final int WARM = 12, N = 48;
    private final long[] ns = new long[N];
    private final Cost cost = new Cost();
    private final TickSeries.Window jvm = new TickSeries.Window();
    private final World world;
    private final boolean vanilla;
    private final String order;
    private int scene,block,age,last;

    public Density(World world,boolean vanilla) {
        this.world = world;
        this.vanilla = vanilla;
        // Six measured windows per arm, alternating AB and BA across pairs.
        order = vanilla ? "VVVVVVV" : "AB" + "ABBAABBAABBA";
        System.out.println("PTSCALE,density"+(vanilla ? 16 : 18)+","+order);
    }

    public boolean advance() {
        int now = world.tick();
        if (last!=0 && now!=last+1) throw new AssertionError("Missed tick");
        last = now;
        int count = COUNTS[scene];
        String name = "stands"+count;
        String mode = switch (order.charAt(block)) {
            case 'V' -> "vanilla";
            case 'A' -> "alpha17";
            case 'B' -> "release";
            default -> throw new AssertionError();
        };
        if (age==0) {
            if (block==0) world.setup(name);
            world.reset(mode);
        }
        int pre = vanilla ? 1 : 2;
        int sample = age-(block<pre ? 60 : WARM);
        if (block>=pre && sample==0) {
            world.checkStands(count,0);
            world.counters(name,true);
            jvm.begin();
            cost.begin();
        }
        if (block>=pre && sample>0) ns[sample-1] = world.tickTimes()[(now-1)%100];
        if (sample==(block<pre ? 0 : N)) {
            if (block>=pre) {
                String time = cost.end();
                System.out.println("PTCOST,"+name+","+(block-pre)+","+mode+","+N+","+time);
                System.out.println(jvm.finish(name,0,N));
                world.counters(name,false);
                System.out.println("PTNS,"+Arrays.toString(ns));
                world.checkStands(count,N);
                System.out.println("PTREPLAY,"+name+","+count+","+(count*N));
            }
            age=0;
            if (++block==order.length()) {
                world.clear();
                block=0;
                if (++scene==COUNTS.length) return true;
            }
        } else age++;
        return false;
    }
}
