package dev.paralleltick.benchmark;

import dev.paralleltick.forge.BenchControl;
import dev.paralleltick.forge.LiveSort;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.npc.Villager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Random;

/** A differential correctness trial only. Never time the duplicate reference query. */
final class SenseAudit extends NearestLivingEntitySensor<LivingEntity> {
    private final GameTestHelper test;
    private final ServerLevel level;
    private final int x,z;
    private final ArrayList<Mob> observers = new ArrayList<>();
    private final ArrayList<ArmorStand> targets = new ArrayList<>();
    private final Random rng = new Random(17012001);
    private int tick, last, checks, compared, replaced, crossed, zeros;

    SenseAudit(GameTestHelper test,int x,int z) {
        this.test=test;
        level=test.getLevel();
        this.x=x;
        this.z=z;
        level.setChunkForced(x>>4,z>>4,true);
        System.out.println("PTWORLD,"+level.getSeed()+","+x+","+z);
        for (int i=0;i<32;i++) {
            Mob m=switch(i%3) {
                case 0 -> new Villager(EntityType.VILLAGER,level);
                case 1 -> new Piglin(EntityType.PIGLIN,level);
                default -> new PiglinBrute(EntityType.PIGLIN_BRUTE,level);
            };
            if (m instanceof AbstractPiglin p) p.setImmuneToZombification(true);
            m.setNoAi(true);
            m.setNoGravity(true);
            m.setPersistenceRequired();
            m.setPos(x+.5+i%8*2,214,z+.5+i/8*3);
            test.assertTrue(level.addFreshEntity(m),"observer");
            observers.add(m);
        }
        for (int i=0;i<128;i++) targets.add(spawn(i,-1));
    }

    private ArmorStand spawn(int index,int id) {
        var e=new ArmorStand(EntityType.ARMOR_STAND,level);
        if (id>=0) e.setId(id);
        e.setNoGravity(true);
        e.setPos(x+.5+index%16,217,z+.5+index/16);
        test.assertTrue(level.addFreshEntity(e),"target");
        return e;
    }

    void advance() {
        try {
            int now=level.getServer().getTickCount();
            if (tick==0) {
                BenchControl.reset(level.getServer(),"parallel");
                System.out.println("PTBEFORE,"+LiveSort.stats());
            } else test.assertTrue(now==last+1,"tick gap");
            last=now;
            for(int i=0;i<32;i++) {
                Mob viewer=observers.get((i+tick)%32);
                int j=rng.nextInt(targets.size());
                ArmorStand e=targets.get(j);
                switch(i%8) {
                    case 0 -> { e.setHealth(0); zeros++; }
                    case 1 -> e.setHealth(1+rng.nextInt(4));
                    case 2 -> {
                        int id=e.getId();
                        e.discard();
                        e=spawn(j,id);
                        targets.set(j,e);
                        replaced++;
                    }
                    case 3 -> {
                        double boundary=viewer.getBoundingBox().maxX+radiusXZ()+e.getBbWidth()/2;
                        e.setPos(boundary+((tick%3)-1)*1e-7,217,z+5);
                        crossed++;
                    }
                    case 4 -> e.setPos(x+8,217,z+8);
                    case 5 -> e.setInvisible(!e.isInvisible());
                    case 6 -> { e.setHealth(0); e.setHealth(2); }
                    default -> e.setPos(x+.5+rng.nextInt(16),217,z+.5+rng.nextInt(16));
                }
                var area=viewer.getBoundingBox().inflate(radiusXZ(),radiusY(),radiusXZ());
                var expected=level.getEntitiesOfClass(LivingEntity.class,area,a->a!=viewer && a.isAlive());
                expected.sort(Comparator.comparingDouble((LivingEntity target)->viewer.distanceToSqr(target)));
                super.doTick(level,viewer);
                var actual=viewer.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
                test.assertTrue(actual.size()==expected.size() && actual.size()>=64, "membership "+checks);
                for(int k=0;k<expected.size();k++)
                    test.assertTrue(actual.get(k)==expected.get(k),"order "+checks+"/"+k);
                compared+=expected.size();
                checks++;
                if (i%8==0) e.setHealth(3);
                if (i%8==3) e.setPos(x+15.5,217,z+5);
            }
            if (++tick<128) test.runAfterDelay(1,this::advance);
            else {
                System.out.println("PTAFTER,"+LiveSort.stats());
                System.out.println("PTREPLAY,sense,"+tick+","+checks+","+compared+","+replaced+","+crossed+","+zeros);
                cleanup();
                test.succeed();
            }
        } catch(RuntimeException|Error failure) {
            cleanup();
            throw failure;
        }
    }

    private void cleanup() {
        targets.forEach(ArmorStand::discard);
        observers.forEach(Mob::discard);
        level.setChunkForced(x>>4,z>>4,false);
    }
}
