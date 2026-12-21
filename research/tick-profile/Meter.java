package profile;

import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import jdk.jfr.*;

public final class Meter {
    @Name("pt.R1Tick") @StackTrace(false)
    static final class Tick extends Event { int number; }
    static Tick event;
    static boolean audit,sample;
    static Thread owner;
    static final String[] keys={"other","entity","push","query","typed","move","ai","brain",
            "sensor","nearest","path","chunks","blocks","pushQuery"};
    static final int PUSH_QUERY=13, K=keys.length, A=2*K;
    static final long[][] rows=new long[3200][A+11];
    static final int[] stack=new int[128];
    static int top;
    static long stamp;
    static long[] row;
    static final IdentityHashMap<Object,Object> first=new IdentityHashMap<>(1024);
    static final IdentityHashMap<Object,Integer> ids=new IdentityHashMap<>();
    static long order, pushScans;
    static int identity(Object e){
        Integer id=ids.get(e);
        if(id==null){id=ids.size()+1;ids.put(e,id);}
        return id;
    }
    static void open(boolean auditMode,boolean sampleMode) throws Exception {
        audit=auditMode;
        sample=sampleMode;
        if(sample){
            var recording=new Recording();
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(1)).withStackTrace();
            recording.enable(Tick.class);
            recording.setDestination(Path.of("samples.jfr"));
            recording.setDumpOnExit(true);
            recording.start();
        }else Runtime.getRuntime().addShutdownHook(new Thread(Meter::dump));
    }
    static void dump(){
        try(var out=Files.newBufferedWriter(Path.of("profile.csv"))){
            out.write("server_tick");
            for(String suffix:new String[]{"_ns","_calls"})for(String k:keys)out.write(","+k+suffix);
            out.write(",scans,hits,revisits,changed,pushScans,pushHits,pushResults,maxPush,widePush,order,distinct\n");
            for(int t=0;t<rows.length;t++)if(rows[t][K]==1){
                out.write(Integer.toString(t));
                for(long n:rows[t])out.write(","+n);
                out.newLine();
            }
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    public static void begin(int tick){
        if(sample){
            event=new Tick();
            event.number=tick;
            event.begin();
            return;
        }
        if(owner!=null||top!=0||rows[tick][K]!=0)throw new AssertionError("Tick overlap");
        owner=Thread.currentThread();
        row=rows[tick];
        row[K]=1;
        if(audit){first.clear();order=17;}
        stamp=System.nanoTime();
    }
    public static void enter(int id){
        if(Thread.currentThread()!=owner)return;
        int parent=stack[top];
        if(id==3 && parent==2)id=PUSH_QUERY;
        long now=System.nanoTime();
        row[parent]+=now-stamp;
        stamp=now;
        stack[++top]=id;
        row[id+K]++;
        if(audit&&id==PUSH_QUERY)pushScans=row[A+4];
    }
    public static void exit(int id){
        if(sample){
            event.end();
            event.commit();
            return;
        }
        if(Thread.currentThread()!=owner)return;
        int actual=stack[top];
        if(actual!=id&&!(actual==PUSH_QUERY&&id==3))throw new AssertionError("Unbalanced scopes");
        long now=System.nanoTime();
        row[actual]+=now-stamp;
        stamp=now;
        if(id==0){
            if(top!=0)throw new AssertionError("Unclosed scope");
            if(audit){row[A+9]=order;row[A+10]=first.size();}
            owner=null;
        }else top--;
    }
    public static void box(Object entity,Object box){
        if(Thread.currentThread()!=owner)return;
        row[A]++;
        Object prior=first.get(entity);
        if(prior==null)first.put(entity,box);
        else {
            row[A+2]++;
            if(!prior.equals(box))row[A+3]++;
        }
        if(stack[top]==PUSH_QUERY)row[A+4]++;
    }
    public static void hit(boolean intersects){
        if(intersects&&Thread.currentThread()==owner){
            row[A+1]++;
            if(stack[top]==PUSH_QUERY)row[A+5]++;
        }
    }
    public static void result(List<?> result){
        if(Thread.currentThread()!=owner||stack[top]!=PUSH_QUERY)return;
        long scanned=row[A+4]-pushScans;
        row[A+6]+=result.size();
        row[A+7]=Math.max(row[A+7],scanned);
        if(scanned>=128)row[A+8]++;
        order=order*31+result.size();
        for(var e:result)order=order*31+identity(e);
    }
}
