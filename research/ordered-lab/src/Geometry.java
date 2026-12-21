package lab;

import java.lang.invoke.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Synthetic one-section workload using the original 1.20.1 server's AABB predicate.
 * The trace is fixed, but each row must see the effects of all earlier rows.
 * No server, Forge hooks, collision resolution or game tick is simulated here.
 */
public final class Geometry {
    private static final MethodHandle CONSTRUCT, TEST;
    static {
        try {
            // Official 1.20.1 mappings. A named package keeps the signed game classes separate.
            var cls=Class.forName("eed");
            var code=Effects.of(cls);
            var fx=Effects.find(code,"a","(DDDDDD)Z");
            if (!fx.known() || !fx.writes().isEmpty() || fx.reads().size()!=6)
                throw new AssertionError("not a read-only six-field kernel");
            for (String key:fx.reads()) {
                if (code.fields.stream().noneMatch(f->key.equals(f.name+":D") && f.desc.equals("D")
                        && (f.access & ACC_FINAL)!=0)) throw new AssertionError("non-final input");
            }
            var lookup=MethodHandles.publicLookup();
            Class<?> d=double.class;
            var signature=MethodType.methodType(boolean.class,d,d,d,d,d,d);
            CONSTRUCT=lookup.findConstructor(cls,signature.changeReturnType(void.class))
                    .asType(signature.changeReturnType(Object.class));
            TEST=lookup.findVirtual(cls,"a",signature).asType(signature.insertParameterTypes(0,Object.class));
        } catch(Exception e) {throw new ExceptionInInitializerError(e);}
    }

    private static final class Box {
        final double x,y,z,u,v,w;
        final Object body;
        Box(double x,double y,double z) {
            this.x=x;this.y=y;this.z=z;u=x+0.65;v=y+1.8;w=z+0.65;
            try { body=(Object)CONSTRUCT.invokeExact(x,y,z,u,v,w); }
            catch(Throwable ex){throw new AssertionError(ex);}
        }
        boolean touches(Box q) {
            try {return (boolean)TEST.invokeExact(body,q.x,q.y,q.z,q.u,q.v,q.w);}
            catch(Throwable ex){throw new AssertionError(ex);}
        }
    }

    static Box randomBox(Random rng) {
        return new Box(rng.nextDouble()*15.3,0,rng.nextDouble()*15.3);
    }
    static final class World {
        final Box[] objects, edits;
        final int[] target;
        final int n, stride;
        World(int count,int interval,long seed,boolean stacked) {
            n=count;
            stride=(n+63)/64;
            objects=new Box[n];
            edits=new Box[n];target=new int[n];
            var rng=new Random(seed);
            for(int i=0;i<n;i++) objects[i]=stacked ? new Box(8,0,8) : randomBox(rng);
            for(int i=0;i<n;i++) if(interval>0 && (i+1)%interval==0) {
                target[i]=rng.nextInt(n);
                edits[i]=stacked ? new Box(8+rng.nextDouble()*0.2,0,8) : randomBox(rng);
            }
        }
        long mask(Box[] boxes,int row,int tile) {
            Box query=boxes[row];
            long hits=0;
            for(int i=tile*64,end=Math.min(n,i+64);i<end;i++)
                if (i!=row && boxes[i].touches(query)) hits|=1L<<(i&63);
            return hits;
        }
        long serial(long[] out) {
            Box[] live=objects.clone();
            for(int i=0;i<n;i++) {
                for(int b=0;b<stride;b++) out[i*stride+b]=mask(live,i,b);
                if(edits[i]!=null) live[target[i]]=edits[i];
            }
            return 0;
        }
        long parallel(long[] out,ExecutorService pool,int lanes,boolean exact) throws Exception {
            Box[] live=objects.clone();
            Box[] captured=live.clone();
            // Manually batched read-only rows. No candidate is skipped based on its old hit bit.
            Waves.split(pool,lanes,n,i->{
                for(int b=0;b<stride;b++) out[i*stride+b]=mask(captured,i,b);
            });
            if(exact) return patch(captured,live,out);
            boolean[] dirty=new boolean[stride];
            long repairs=0;
            for(int i=0;i<n;i++) {
                for(int b=0;b<stride;b++) {
                    // A moved observer invalidates the whole row. A changed target
                    // (including a new positive hit) invalidates the entire tile.
                    if (live[i]!=captured[i] || dirty[b]) {
                        out[i*stride+b]=mask(live,i,b);
                        repairs+=Math.min(n-b*64,64)-(b==i/64?1:0);
                    }
                }
                if(edits[i]!=null) {
                    live[target[i]]=edits[i];
                    dirty[target[i]/64]=true;
                }
            }
            return repairs;
        }
        // The input array has fixed identity/order. Replacement by a new immutable box is
        // the only edit. Enumerate changed targets ONCE, even after repeated replacements.
        long patch(Box[] captured,Box[] live,long[] out) {
            int[] changed=new int[n];
            int count=0;
            long checks=0;
            for(int i=0;i<n;i++) {
                if (live[i]!=captured[i]) {
                    for(int b=0;b<stride;b++) out[i*stride+b]=mask(live,i,b);
                    checks+=n-1;
                } else {
                    for (int slot=0;slot<count;slot++) {
                        int j=changed[slot], word=i*stride+(j>>>6);
                        long bit=1L<<(j&63);
                        if (live[j].touches(live[i])) out[word]|=bit;
                        else out[word]&=~bit;
                        checks++;
                    }
                }
                if(edits[i]!=null) {
                    int j=target[i];
                    if(live[j]==captured[j]) changed[count++]=j;
                    live[j]=edits[i];
                }
            }
            return checks;
        }

        // Serial control for the bounded fixture. Each X/Z extent is 0.65, so a
        // hit can only occur in the same or an adjacent unit cell. Rebuild inside timing.
        static int cell(Box box) {return (1+(int)box.z)*18+1+(int)box.x;}
        long grid(long[] out) {
            Box[] live=objects.clone();
            int[] head=new int[18*18], next=new int[n], prev=new int[n];
            Arrays.fill(head,-1);
            for(int i=0;i<n;i++) insert(i,cell(live[i]),head,next,prev);
            long tested=0;
            for(int i=0;i<n;i++) {
                int center=cell(live[i]);
                for(int dz=-18;dz<=18;dz+=18) for(int dx=-1;dx<=1;dx++)
                    for(int j=head[center+dz+dx];j>=0;j=next[j]) if (j!=i) {
                        tested++;
                        if(live[j].touches(live[i])) out[i*stride+(j>>>6)]|=1L<<(j&63);
                    }
                if(edits[i]!=null) {
                    int j=target[i];
                    if(prev[j]<0) head[cell(live[j])]=next[j];
                    else next[prev[j]]=next[j];
                    if(next[j]>=0) prev[next[j]]=prev[j];
                    live[j]=edits[i];
                    insert(j,cell(live[j]),head,next,prev);
                }
            }
            return tested;
        }
        static void insert(int j,int cell,int[] head,int[] next,int[] prev) {
            prev[j]=-1; next[j]=head[cell];
            if(head[cell]>=0) prev[head[cell]]=j;
            head[cell]=j;
        }
    }

    static void verifyEdges(ExecutorService pool) throws Exception {
        for (int size:new int[]{1,2,63,64,65,80,127,128,129,257}) {
            for(int interval:new int[]{0,1,3,16}) {
                var world=new World(size,interval,460L+size,false);
                if (size>=65) {
                    world.objects[1]=new Box(0,0,0);
                    world.objects[64]=new Box(0.65,0,0); // touching faces only
                    world.edits[0]=new Box(0.1,0,0);
                    world.target[0]=64;  // absent from row 1 until row 0 commits
                    if(world.objects[1].touches(world.objects[64])) throw new AssertionError("boundary");
                }
                var ref=new long[size*world.stride];
                var out=new long[ref.length];
                world.serial(ref);
                world.parallel(out,pool,4,false);
                if (!Arrays.equals(ref,out)) throw new AssertionError("tile edge");
                world.parallel(out,pool,4,true);
                if (!Arrays.equals(ref,out)) throw new AssertionError("patch edge");
                Arrays.fill(out,0);
                world.grid(out);
                if (!Arrays.equals(ref,out) || (size>=65 && (out[world.stride+1]&1)==0))
                    throw new AssertionError("edge "+size+"/"+interval);
            }
        }
        System.err.println("AABB readFields=6 writes=0 boundaryFixtures=40 mismatches=0");
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        int workers=8;
        var pool=Executors.newFixedThreadPool(workers);
        var os=(com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
        try {
            verifyEdges(pool);
            System.out.println("layout,n,editInterval,trial,mode,lanes,frames,wallNs,processCpuNs,checks,tested");
            record Mode(String name,int threads) {}
            Mode[] modes={new Mode("serial",0),new Mode("grid",0),new Mode("tile",8),
                    new Mode("patch",1),new Mode("patch",2),new Mode("patch",4),new Mode("patch",8)};
            boolean reverse=args.length==1 && args[0].equals("reverse");
            for (boolean stacked:new boolean[]{reverse,!reverse})
            for (int n:new int[]{80,256,512,1024,2048}) {
                for (int interval:new int[]{0,16,1}) {
                    if (stacked && (n==256 || n==1024 || interval==16)) continue;
                    // Keep input identical across modes. Rotate which mode runs first.
                    int frames=Math.max(1,240000/(n*n));
                    for(int k=-7;k<21;k++) {
                        var w=new World(n,interval,87654L+n*37+k,stacked);
                        long[] oracle=new long[n*w.stride];
                        w.serial(oracle);
                        for(int offset=0;offset<modes.length;offset++) {
                            int ix=Math.floorMod(k+offset,modes.length);
                            Mode mode=modes[reverse?modes.length-1-ix:ix];
                            int lanes=mode.threads();
                            long[][] got=new long[frames][oracle.length];
                            long checks=(long)frames*n*(n-1);
                            long cpu=os.getProcessCpuTime(),t=System.nanoTime(),tested=0;
                            for(long[] result:got) {
                                long pairs=(long)n*(n-1);
                                tested+=switch(mode.name()) {
                                    case "serial" -> pairs+w.serial(result);
                                    case "grid" -> w.grid(result);
                                    case "tile" -> pairs+w.parallel(result,pool,lanes,false);
                                    case "patch" -> pairs+w.parallel(result,pool,lanes,true);
                                    default -> throw new AssertionError();
                                };
                            }
                            long elapsed=System.nanoTime()-t;
                            cpu=os.getProcessCpuTime()-cpu;
                            for(long[] result:got) if(!Arrays.equals(oracle,result))
                                throw new AssertionError("different membership "+n+"/"+k+"/"+lanes);
                            if(k>=0) System.out.printf("%s,%d,%d,%d,%s,%d,%d,%d,%d,%d,%d%n",
                                stacked?"stacked":"spread",n,interval,k,mode.name(),lanes,frames,elapsed,cpu,
                                checks,tested);
                        }
                    }
                }
            }
        } finally {pool.shutdownNow();}
    }
}
