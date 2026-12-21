package lab;

import java.io.IOException;
import java.util.jar.JarFile;

/** Static coverage by class, never loaded. These are development mappings before runtime mixins. */
final class Focus {
    public static void main(String[] args) throws IOException {
        System.out.println("class,declared,known,readOnlyIncludingScalar,tickMethods,knownTickMethods");
        try(var jar=new JarFile(args[0],false)) {
            for (String path:new String[]{"server/level/ServerLevel","world/level/Level","world/entity/Entity",
                    "world/entity/LivingEntity","world/entity/Mob","world/entity/npc/Villager","world/entity/ai/Brain",
                    "world/entity/ai/sensing/NearestLivingEntitySensor","world/level/block/entity/HopperBlockEntity",
                    "world/entity/ai/village/poi/PoiManager","world/level/pathfinder/PathFinder",
                    "world/phys/AABB","world/phys/Vec3"}) {
                try(var in=jar.getInputStream(jar.getJarEntry("net/minecraft/"+path+".class"))) {
                    var cls=Effects.read(in);
                    int known=0,read=0,ticks=0,knownTicks=0;
                    for(var m:cls.methods) {
                        boolean tick=m.name.equals("tick") || m.name.equals("doTick") || m.name.equals("aiStep");
                        if(tick) ticks++;
                        var f=Effects.inspect(cls,m);
                        if(f.known()) {
                            known++;
                            if(f.writes().isEmpty()) read++;
                            if(tick) knownTicks++;
                        }
                    }
                    System.out.println(path+","+cls.methods.size()+","+known+","+read+","+ticks+","+knownTicks);
                }
            }
        }
    }
}
