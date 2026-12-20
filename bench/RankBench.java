import dev.paralleltick.core.live.Prediction;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.Comparator;

/** Local cache + stable ranking crossover, using the same distances as the scale replay. */
public final class RankBench {
    private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
    private static final int OBS = 32, FRAMES = 16, REPEATS = 8;
    private static volatile long sink;

    // Index order is spawn order. Like TickSeries.Replay, omit the observer.
    private static double[][] inputs(int n, boolean turn) {
        int stands = n + 1 - OBS;
        double[][] keys = new double[FRAMES * OBS][n];
        double[] x = new double[n+1], y = new double[n+1], z = new double[n+1];
        for (int f=0; f<FRAMES; f++) {
            for (int i=0; i<=n; i++) {
                int j = i - stands;
                double offset = j%4 == 0 ? (Math.abs(f-8)-4)*.09375 : 0;
                x[i] = i<stands ? .5+i*37%16 : turn ? 1+2*((j+3*f)&7) : 1+2*(j%8)+offset;
                y[i] = i<stands ? 220 : 216;
                z[i] = i<stands ? .5+i*53/16%16 : 2+4*(j/8);
            }
            for (int i=stands; i<=n; i++) {
                int k=0;
                for (int j=0; j<=n; j++) if (j!=i) {
                    double dx=x[i]-x[j], dy=y[i]-y[j], dz=z[i]-z[j];
                    keys[f*OBS+i-stands][k++] = dx*dx+dy*dy+dz*dz;
                }
            }
        }
        return keys;
    }

    private static final class Earlier {
        final old.Prediction.Workspace work = new old.Prediction.Workspace();
        final old.Prediction[] hints = new old.Prediction[OBS];
        old.Prediction apply(int i, double[] keys) {
            old.Prediction order = hints[i];
            if (order == null || !order.validFor(keys,keys.length)) {
                order = work.rank(keys,keys.length,order);
                if (!order.validFor(keys,keys.length)) throw new AssertionError();
                hints[i] = order;
            }
            return order;
        }
    }

    private static final class Current {
        final Prediction.Workspace work = new Prediction.Workspace();
        final Prediction[] hints = new Prediction[OBS];
        Prediction apply(int i, double[] keys) {
            Prediction order = hints[i];
            if (order == null || !order.validFor(keys,keys.length)) {
                order = work.rank(keys,keys.length,order);
                if (!order.validFor(keys,keys.length)) throw new AssertionError();
                hints[i] = order;
            }
            return order;
        }
    }

    private static void sample(String scene, int n, boolean turn) {
        Earlier a = new Earlier();
        Current b = new Current();
        double[][] keys=inputs(n,turn);
        for (int i=0; i<keys.length; i++) {
            double[] v=keys[i];
            var first=a.apply(i%OBS,v);
            var second=b.apply(i%OBS,v);
            Integer[] ref = new Integer[n];
            Arrays.setAll(ref,k->k);
            Arrays.sort(ref,Comparator.comparingDouble(k->v[k]));
            for (int k=0; k<n; k++) {
                if (first.index(k)!=ref[k] || second.index(k)!=ref[k]) throw new AssertionError(scene);
            }
        }
        for (int pair=-6; pair<12; pair++) {
            long[] ns=new long[2], sums=new long[2];
            for (int j=0; j<2; j++) {
                int arm=(pair+j)&1;
                long sum=0, start=CPU.getCurrentThreadCpuTime();
                if (arm==0) {
                    for (int r=0; r<REPEATS; r++) for(int i=0; i<keys.length; i++)
                        sum+=a.apply(i%OBS,keys[i]).index(n/2);
                } else {
                    for (int r=0; r<REPEATS; r++) for(int i=0; i<keys.length; i++)
                        sum+=b.apply(i%OBS,keys[i]).index(n/2);
                }
                ns[arm]=CPU.getCurrentThreadCpuTime()-start;
                sink=sums[arm]=sum;
            }
            if (sums[0]!=sums[1] || a.work.repairs()!=b.work.repairs() || Math.min(ns[0],ns[1])<=0)
                throw new AssertionError(scene);
            if (pair>=0) System.out.println(scene+","+pair+","+(keys.length*REPEATS)+","+ns[0]+","+ns[1]+","+sink);
        }
    }

    public static void main(String[] args) {
        if (!CPU.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("CPU timer required");
        if (!CPU.isThreadCpuTimeEnabled()) CPU.setThreadCpuTimeEnabled(true);
        System.out.println("scene,pair,calls,a3_ns,a4_ns,checksum");
        sample("churn",159,false);
        sample("crowd",479,false);
        for(int n:new int[]{256,384,512}) sample("turn"+n,n,true);
    }
}
