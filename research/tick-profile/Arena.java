package dev.ptlab;

import java.util.*;
import java.nio.file.*;
import java.io.*;

// Both launchers enter this loop from the GameTest callback once per server tick.
public abstract class Arena<E> {
    public static final int Y = 220;
    static final int WARM = 120, LENGTH = 180;
    record Scene(String name, int count, boolean villagers, boolean pile, boolean mobile) {}
    final List<Scene> scenes = new ArrayList<>(List.of(
        new Scene("empty",0,false,false,false),
        new Scene("grid64",64,false,false,false),
        new Scene("pile256",256,false,true,false),
        new Scene("pile512",512,false,true,false),
        new Scene("pen256",256,false,false,true),
        new Scene("village96",96,true,false,true),
        new Scene("brain192",192,true,true,false)));
    final ArrayList<E> actors = new ArrayList<>();
    final int x,z;
    final long[][] ns = new long[scenes.size()][LENGTH];
    final int[] first = new int[scenes.size()];
    int index, previous=-1, start=-1;
    protected Arena(int x,int z) {
        this.x=x&~15;
        this.z=z&~15;
        if (Boolean.getBoolean("r1.reverse")) Collections.reverse(scenes);
    }
    protected abstract void stone(int x,int y,int z);
    protected abstract E spawn(boolean villager,boolean mobile,double x,double z);
    protected abstract boolean valid(E actor,int age,int x,int z,boolean pile);
    protected abstract void discard(E actor);
    protected abstract int tick();
    protected abstract long[] ring();
    protected abstract void later();
    protected abstract void finish();
    public final void begin(){
        for(int i=0;i<16;i++) for(int j=0;j<16;j++){
            stone(x+i,Y-1,z+j);
            if(i==0||i==15||j==0||j==15) for(int k=0;k<4;k++)stone(x+i,Y+k,z+j);
        }
        advance();
    }
    protected final void advance(){
        int now=tick();
        if(previous!=-1 && now!=previous+1)throw new AssertionError("Tick gap");
        previous=now;
        var s=scenes.get(index);
        if(start<0){
            start=now;
            first[index]=now+WARM;
            int width=(int)Math.ceil(Math.sqrt(s.count));
            for(int i=0;i<s.count;i++){
                double a=s.pile?8:1.75+(i%width)*12.5/(width-1);
                double b=s.pile?8:1.75+(i/width)*12.5/(width-1);
                actors.add(spawn(s.villagers,s.mobile,x+a,z+b));
            }
        }
        int i=now-first[index]-1;
        if(i>=0){
            if(ring().length!=100 || (ns[index][i]=ring()[(now-1)%100])<=0)
                throw new AssertionError("Missing time");
            if(i==LENGTH-1){
                for(E e:actors) if(!valid(e,now-start-1,x,z,s.pile))
                    throw new AssertionError("Inactive or escaped actor in "+s.name+" "+e+" expected age "+(now-start-1));
                actors.forEach(this::discard);
                actors.clear();
                System.out.println("R1_OK "+s.name+" "+s.count+" "+first[index]);
                start=-1;
                if(++index==scenes.size()){
                    try(var w=Files.newBufferedWriter(Path.of("ticks.csv"))){
                        w.write("scene,server_tick,ns\n");
                        for(int j=0;j<index;j++)for(int k=0;k<LENGTH;k++)
                            w.write(scenes.get(j).name+","+(first[j]+k)+","+ns[j][k]+"\n");
                    }catch(IOException ex){throw new UncheckedIOException(ex);}
                    finish();
                    return;
                }
            }
        }
        later();
    }
}
