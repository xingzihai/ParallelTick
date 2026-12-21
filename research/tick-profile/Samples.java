package profile;

import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import jdk.jfr.consumer.*;

// Match Java execution samples to the enclosing timed server tick. No machine
// paths, wall-clock timestamps or unrelated JFR events leave the work folder.
public final class Samples {
    static final String[] names={"total","entity","push","pushQuery","pushData",
            "pushSelector","pushBox","pushSection","move","ai","brain","sensor","path","nearest","chunks"};
    record Window(int tick,Instant end,int[] counts){}
    static final TreeMap<Instant,Window> windows=new TreeMap<>();
    public static void main(String[] args)throws IOException{
        var file=Path.of(args[0]);
        try(var in=new RecordingFile(file)){
            while(in.hasMoreEvents()){
                var e=in.readEvent();
                if(!e.getEventType().getName().equals("pt.R1Tick"))continue;
                if(windows.put(e.getStartTime(),new Window(e.getInt("number"),
                        e.getEndTime(),new int[names.length]))!=null)throw new AssertionError();
            }
        }
        try(var in=new RecordingFile(file)){
            while(in.hasMoreEvents()){
                var e=in.readEvent();
                if(!e.getEventType().getName().equals("jdk.ExecutionSample") || e.getStackTrace()==null
                        || !"Server thread".equals(e.getThread("sampledThread").getJavaName()))continue;
                var entry=windows.floorEntry(e.getStartTime());
                if(entry==null||e.getStartTime().isAfter(entry.getValue().end))continue;
                int[] bucket=entry.getValue().counts;
                boolean[] marks=new boolean[Probe.METHODS.size()];
                boolean data=false,selector=false,box=false,section=false;
                for(var frame:e.getStackTrace().getFrames()){
                    var m=frame.getMethod();
                    var type=m.getType().getName().replace('.','/');
                    var name=m.getName();
                    int i=Probe.METHODS.indexOf(type+"."+name+m.getDescriptor());
                    if(i>=0)marks[i]=true;
                    if(type.equals("acb")&&name.equals("b")&&m.getDescriptor().endsWith(")Ljava/lang/Object;"))data=true;
                    if(type.equals("bfm"))selector=true;
                    if(type.equals("eed"))box=true;
                    if(type.equals("dfw"))section=true;
                }
                boolean query=marks[2]&&marks[3];
                boolean[] inScope={true,marks[1],marks[2],query,query&&data,query&&selector,
                        query&&box,query&&section,marks[5],marks[6],marks[7],marks[8],marks[10],marks[9],marks[11]};
                for(int j=0;j<inScope.length;j++)if(inScope[j])bucket[j]++;
            }
        }
        try(var out=Files.newBufferedWriter(Path.of(args[1]))){
            out.write("server_tick,"+String.join(",",names)+"\n");
            for(var w:windows.values()){
                out.write(""+w.tick);
                for(int n:w.counts)out.write(","+n);
                out.newLine();
            }
        }
    }
}
