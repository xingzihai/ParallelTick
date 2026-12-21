package dev.paralleltick.benchmark;

/** Executed immediately before and after a complete timing window. No forced AI calls. */
public final class Roaming {
    public static final int COUNT = 80;
    private final int[] age = new int[COUNT];
    private final double[] startX = new double[COUNT], startZ = new double[COUNT];
    private int moved, crossed, entries;

    public void begin() {
        moved = crossed = entries = 0;
    }

    public void inspect(boolean first, int i, int ticks, double x, double y, double z, boolean alive, int n) {
        if (i != entries || !alive || !(x>=1 && x<23 && z>=1 && z<15 && y>=220 && y<223))
            throw new AssertionError("Missing, dead or out of bounds villager "+i);
        entries++;
        if (first) {
            startX[i] = x;
            startZ[i] = z;
            age[i] = ticks;
        } else {
            if (ticks-age[i] != n) throw new AssertionError("Variable entity tick count");
            double dx = x-startX[i], dz = z-startZ[i];
            if (dx*dx + dz*dz >= 1.0) moved++;
            if ((x < 16) != (startX[i] < 16)) crossed++;
        }
    }

    public void finish(boolean first, int n) {
        if (entries != COUNT) throw new AssertionError("Population changed");
        if (!first)
            System.out.println("PTREPLAY,roam,"+COUNT+","+(COUNT*n)+","+moved+","+crossed);
    }
}
