import dev.ptlab.Arena;
import net.minecraft.server.MinecraftServer;
import java.util.List;
import java.nio.file.Path;
import java.io.IOException;

public final class VanillaBench extends Arena<bgb> {
    public static void start() throws IOException {
        aa.a();
        acs.a();
        var world=dyy.b(Path.of(".")).d("world");
        var packs=akl.a(world);
        var test=new qi("profile","runtime","test_room",3000,0L,true,
                h->new VanillaBench(h,h.i(gu.b)).begin());
        var batch=new pm("profile",List.of(test),null,null);
        MinecraftServer.a(thread->{
            var server=pw.a(thread,world,packs,List.of(batch),new gu(0,-60,0));
            aa.aS=true;
            return server;
        });
    }
    final pq helper;
    final aif level;
    VanillaBench(pq h,gu pos){
        super(pos.u(),pos.w());
        helper=h;
        level=h.a();
        if(level.A()!=0L) throw new AssertionError("Seed");
        if(!level.u().contains(clt.c(pos.u()>>4,pos.w()>>4)))level.a(pos.u()>>4,pos.w()>>4,true);
        level.X().a(cmi.t).a(0,level.n());
    }
    protected void stone(int x,int y,int z){level.b(new gu(x,y,z),cpo.b.n());}
    protected bgb spawn(boolean villager,boolean mobile,double x,double z){
        bgb e=villager?new byb(bfn.bf,level):new bsc(bfn.av,level);
        if(!villager&&!mobile)e.t(true);
        if(!mobile){
            e.e(true);
            e.a(bhg.d).a(0.0);
        }
        e.fF();
        e.e(x,Y,z);
        if(!level.b(e))throw new AssertionError("Spawn");
        return e;
    }
    protected boolean valid(bgb e,int age,int x,int z,boolean pile){
        return e.bs()&&e.ag>=age&&e.dk().e==(x>>4)&&e.dk().f==(z>>4)
            &&(!pile||(e.dn()==x+8&&e.dp()==Y&&e.dt()==z+8));
    }
    protected void discard(bgb e){e.ai();}
    protected int tick(){return level.n().ag();}
    protected long[] ring(){return level.n().k;}
    protected void later(){helper.b(1L,this::advance);}
    protected void finish(){helper.g();}
}
