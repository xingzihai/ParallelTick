package dev.paralleltick.forge;

import dev.paralleltick.core.profile.TickAnalysis;
import java.lang.management.CompilationMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.List;

/** Optional JVM counters. Never enable process-wide monitoring from a game command. */
final class ServerMetrics {
    private ThreadMXBean thread;
    private CompilationMXBean compiler;
    private List<GarbageCollectorMXBean> collectors = List.of();

    ServerMetrics() {
        try {
            thread = ManagementFactory.getThreadMXBean();
            compiler = ManagementFactory.getCompilationMXBean();
            collectors = ManagementFactory.getGarbageCollectorMXBeans();
        } catch (RuntimeException | LinkageError unsupported) {
            // Counter availability is independent of the tick measurements.
        }
    }

    TickAnalysis.Sample sample() {
        long cpu = -1, jit = -1, gc = -1;
        try {
            if (thread != null && thread.isCurrentThreadCpuTimeSupported() && thread.isThreadCpuTimeEnabled())
                cpu = thread.getCurrentThreadCpuTime();
            if (compiler != null && compiler.isCompilationTimeMonitoringSupported())
                jit = compiler.getTotalCompilationTime();
            long total = 0;
            for (var bean : collectors) {
                long time = bean.getCollectionTime();
                if (time < 0) { total = -1; break; }
                total += time;
            }
            if (!collectors.isEmpty()) gc = total;
        } catch (RuntimeException | LinkageError unsupported) {
            // An unavailable counter is never reported as zero.
        }
        return new TickAnalysis.Sample(cpu, gc, jit, LiveSort.orders());
    }
}
