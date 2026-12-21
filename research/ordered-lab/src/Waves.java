package lab;

import java.util.*;
import java.util.concurrent.*;

/** A levelized dependency graph for fixed traces over PRIVATE scratch objects.
 * Run one level at a time. The input order breaks conflicts. No game threading.
 */
final class Waves {
    record Task(Object receiver, Effects.Footprint effect, Runnable run) {
        Task {
            Objects.requireNonNull(receiver);
            Objects.requireNonNull(effect);
            Objects.requireNonNull(run);
        }
    }
    record Batch(boolean barrier, List<Runnable> work) {}
    private static final class Clock { int reads, write; }
    private final IdentityHashMap<Object,Map<String,Clock>> objects=new IdentityHashMap<>();
    private final List<Batch> levels=new ArrayList<>();
    private int floor=0;

    void add(Task task) {
        var fx=task.effect();
        if (!fx.known()) {
            levels.add(new Batch(true,List.of(task.run())));
            floor=levels.size();
            objects.clear();
            return;
        }
        var fields=objects.computeIfAbsent(task.receiver(),x->new HashMap<>());
        int level=floor;
        for (String key: fx.reads())
            level=Math.max(level, fields.computeIfAbsent(key,k->new Clock()).write);
        for (String key: fx.writes()) {
            Clock c=fields.computeIfAbsent(key,k->new Clock());
            level=Math.max(level,Math.max(c.write,c.reads));
        }
        for (String key: fx.reads()) {
            Clock c=fields.get(key);
            c.reads=Math.max(c.reads,level+1);
        }
        for (String key: fx.writes()) fields.get(key).write=level+1;
        if (level==levels.size()) levels.add(new Batch(false,new ArrayList<>()));
        levels.get(level).work.add(task.run());
    }

    int depth() { return levels.size(); }
    int width() { return levels.stream().mapToInt(b->b.work.size()).max().orElse(0); }

    /** A batch completes before the next one starts. Exceptions fail the whole trial.
     * No retries of visible callbacks. Each worker processes a contiguous stripe.
     */
    static void split(ExecutorService pool,int lanes,int count,java.util.function.IntConsumer run)
            throws InterruptedException,ExecutionException {
        if (lanes<1) throw new IllegalArgumentException("lanes");
        int parts=Math.min(count,lanes);
        List<Callable<Void>> calls=new ArrayList<>();
        for (int p=0;p<parts;p++) {
            int start=p*count/parts, end=(p+1)*count/parts;
            calls.add(()->{for(int i=start;i<end;i++) run.accept(i);return null;});
        }
        for (var future: pool.invokeAll(calls)) future.get();
    }

    void execute(ExecutorService pool,int lanes) throws Exception {
        for (Batch batch: levels) {
            var work=batch.work;
            if (batch.barrier || work.size()<2) work.forEach(Runnable::run);
            else split(pool,lanes,work.size(),i->work.get(i).run());
        }
    }
}
