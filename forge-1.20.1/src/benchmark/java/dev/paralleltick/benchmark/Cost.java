package dev.paralleltick.benchmark;
import java.lang.management.ManagementFactory;
import java.util.*;

final class Cost {
    private static final com.sun.management.ThreadMXBean BEAN = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
    private static final com.sun.management.OperatingSystemMXBean OS = ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
    private static final long[] EMPTY = new long[0];
    private static long[] ids() {
        var infos=BEAN.getThreadInfo(BEAN.getAllThreadIds());
        return Arrays.stream(infos).filter(i->i!=null&&i.getThreadName().startsWith("ParallelTick-order-"))
            .mapToLong(i->i.getThreadId()).sorted().toArray();
    }
    private static long sum(long[] threads,boolean bytes) {
        long n=0;
        for(long t:threads) {
            long v=bytes?BEAN.getThreadAllocatedBytes(t):BEAN.getThreadCpuTime(t);
            if(v<0)throw new IllegalStateException("expired worker "+t);
            n+=v;
        }
        return n;
    }
    private long cpu,heap,workers,wh,proc,elapsed;
    private long[] threads=EMPTY;
    void begin(){
        if(!BEAN.isThreadCpuTimeEnabled() || !BEAN.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("metrics");
        threads=ids();
        wh=sum(threads,true);
        workers=sum(threads,false);
        proc=OS.getProcessCpuTime();
        heap=BEAN.getCurrentThreadAllocatedBytes();
        elapsed=System.nanoTime();
        cpu=BEAN.getCurrentThreadCpuTime();
    }
    String end(){
        long c=BEAN.getCurrentThreadCpuTime()-cpu;
        long dt=System.nanoTime()-elapsed;
        long h=BEAN.getCurrentThreadAllocatedBytes()-heap;
        long p=OS.getProcessCpuTime()-proc;
        long w=sum(threads,false)-workers;
        long bytes=sum(threads,true)-wh;
        if(!Arrays.equals(threads,ids()))throw new IllegalStateException("worker swap");
        return threads.length+","+c+","+w+","+p+","+h+","+bytes+","+dt;
    }
}
