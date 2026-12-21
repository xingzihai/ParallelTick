package lab;

import java.lang.invoke.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Method names select calls only. The scheduler gets no hand-written field lists. */
public final class TraceTest {
    static final class Actor {
        int x,y;
        volatile int flag;
        static int global;
        long set(int n) { x=n;return n; }
        long read(int n) { return x+n; }
        long shift(int n) { y+=n;return y; }
        long move(int n) { x+=y+n;return x; }
        long sense(int n) { return x>y ? x+y+n : x-y; }
        long callback(int n) { return observe(this,n); }
        long shared(int n) { return global+n; }
        long listen(int n) { return flag+n; }
        long unsafe(int n) { return x/n; }
        synchronized long sync(int n) { return x; }
        long other(Actor a) { return a.x; }
        long loop(int n) { while(n>0)n--;return n; }
        long array(int n) { return new int[n].length; }
    }
    static final Thread OWNER=Thread.currentThread();
    static final List<Long> events=new ArrayList<>();
    static long observe(Actor a,int n) {
        require(Thread.currentThread()==OWNER,"callback thread");
        events.add((((long)a.x)<<32) ^ a.y);
        a.y=n-a.x;
        return a.y;
    }
    static void require(boolean ok,String what) { if(!ok) throw new AssertionError(what); }

    record Operation(Effects.Footprint effect, MethodHandle code) {
        long apply(Actor a,int arg) {
            try { return (long)code.invokeExact(a,arg); }
            catch (Throwable e) { throw new AssertionError(e); }
        }
    }
    static final Map<String,Operation> ops=new HashMap<>();
    static final String[] names={"set","read","shift","move","sense"};
    static void checkGraph() {
        Actor a=new Actor(), b=new Actor();
        Waves graph=new Waves();
        for(String name: new String[]{"set","read","read","set","set"})
            graph.add(new Waves.Task(a,ops.get(name).effect,()->{}));
        require(graph.depth()==4 && graph.width()==2,"RAW WAR WAW");
        graph.add(new Waves.Task(a,ops.get("shift").effect,()->{}));
        graph.add(new Waves.Task(b,ops.get("move").effect,()->{}));
        require(graph.depth()==4 && graph.width()==3,"independent fields and objects");
        graph.add(new Waves.Task(a,ops.get("callback").effect,()->{}));
        graph.add(new Waves.Task(b,ops.get("read").effect,()->{}));
        require(graph.depth()==6,"barrier");
    }

    public static void main(String[] args) throws Exception {
        Class<?> type=Actor.class;
        var cls=Effects.of(type);
        for(String name:new String[]{"set","read","shift","move","sense","callback",
                                     "shared","listen","unsafe","sync","loop","array"}) {
            var fx=Effects.find(cls,name,"(I)J");
            require(fx.known()==List.of(names).contains(name),name);
            ops.put(name,new Operation(fx, MethodHandles.lookup().findVirtual(type,name,
                    MethodType.methodType(long.class,int.class))));
        }
        require(!Effects.find(cls,"other","(Llab/TraceTest$Actor;)J").known(),"reference argument");
        checkGraph();
        Extract.check();
        int total=0,hooks=0;
        for (int lanes:new int[]{1,2,4,8}) {
            var pool=Executors.newFixedThreadPool(lanes);
            try {
                for(int trial=0;trial<32;trial++) {
                    var rng=new Random(1701L+trial);
                    int size=trial%4==0?1:64;
                    Actor[] ref=new Actor[size], subjects=new Actor[size];
                    for(int i=0;i<size;i++){ref[i]=new Actor(); subjects[i]=new Actor();}
                    // Two logical indices map to every receiver. Identity determines conflict.
                    Actor[] aliases=new Actor[2*size];
                    for(int i=0;i<aliases.length;i++) aliases[i]=subjects[i%size];
                    long[] expected=new long[1024], observed=new long[1024];
                    var graph=new Waves();
                    events.clear();
                    for(int i=0;i<expected.length;i++) {
                        int index=rng.nextInt(aliases.length), arg=rng.nextInt(), slot=i;
                        Actor self=aliases[index];
                        Operation op=ops.get(i%127==126?"callback":names[rng.nextInt(names.length)]);
                        expected[i]=op.apply(ref[index%size],arg);
                        graph.add(new Waves.Task(self,op.effect,()->observed[slot]=op.apply(self,arg)));
                    }
                    var wantEvents=List.copyOf(events);
                    events.clear();
                    graph.execute(pool,lanes);
                    require(Arrays.equals(expected,observed),"ordered values "+trial);
                    require(events.equals(wantEvents),"callback observations "+trial);
                    for(int i=0;i<size;i++) require(ref[i].x==subjects[i].x && ref[i].y==subjects[i].y,"final state");
                    total+=expected.length;
                    hooks+=events.size();
                }
                AtomicInteger calls=new AtomicInteger();
                Waves failed=new Waves();
                failed.add(new Waves.Task(new Actor(),ops.get("read").effect,()->{throw new IllegalStateException();}));
                failed.add(new Waves.Task(new Actor(),ops.get("read").effect,()->{}));
                failed.add(new Waves.Task(new Actor(),ops.get("callback").effect,calls::incrementAndGet));
                try { failed.execute(pool,lanes);throw new AssertionError("swallowed failure"); }
                catch(ExecutionException expected){require(calls.get()==0,"crossed failed batch");}
            } finally {pool.shutdownNow();}
        }
        System.out.println("TRACE lanes=1,2,4,8 traces=128 results="+total+" callbacks="+hooks+
                " faultChecks=4 mismatches=0");
    }
}
