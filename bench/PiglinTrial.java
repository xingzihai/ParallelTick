package dev.paralleltick.benchmark;

import dev.paralleltick.forge.BenchControl;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.core.BlockPos;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Staged only in the benchmark JVM. No manual sensor calls, AI remains enabled. */
public final class PiglinTrial {
    private static final String[] NAMES = {"original","alpha17","release","serial"};
    private static final String SCHEDULE = "ABCD" + "ABDC" + "BCAD" + "CDBA" + "DACB";
    private static final int WARM = 60, N = 200;
    private static PiglinTrial active;

    private final GameTestHelper test;
    private final ServerLevel level;
    private final int x,z;
    private final ArrayList<AbstractPiglin> actors = new ArrayList<>();
    private final ArrayList<ArmorStand> targets = new ArrayList<>();
    private final long[] times = new long[N];
    private final TickSeries.Window window = new TickSeries.Window();
    private final Cost cost = new Cost();
    private int block, age, last, calls, audited, auditStart;
    private boolean original = true, audit;

    PiglinTrial(GameTestHelper test, int x, int z) {
        this.test = test;
        level = test.getLevel();
        this.x = x;
        this.z = z;
        level.setChunkForced(x >> 4, z >> 4, true);
        test.assertTrue(level.getSeed()==0 && active==null, "Unexpected world");
        for (int i=0; i<80; i++) {
            AbstractPiglin mob = i%2==0 ? new Piglin(EntityType.PIGLIN,level) :
                    new PiglinBrute(EntityType.PIGLIN_BRUTE,level);
            BlockPos at = new BlockPos(x+2*(i%8),220,z+1+i/8);
            level.setBlockAndUpdate(at.below(), Blocks.STONE.defaultBlockState());
            mob.setImmuneToZombification(true);
            mob.setPersistenceRequired();
            mob.setNoGravity(true);
            mob.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
            mob.setPos(at.getX()+.5,220,at.getZ()+.5);
            test.assertTrue(level.addFreshEntity(mob),"Spawn failed");
            actors.add(mob);
        }
        for (int i=0; i<80; i++) {
            ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND,level);
            stand.setNoGravity(true);
            stand.setPos(x+.5+i%16,223,z+.5+i/16);
            test.assertTrue(level.addFreshEntity(stand),"Target failed");
            targets.add(stand);
        }
        active = this;
        System.out.println("PTWORLD,0,"+x+","+z);
    }

    /** Redirect in the isolated benchmark only. Audit full vanilla list order outside timing. */
    public static void sort(ServerLevel level, LivingEntity owner, List<LivingEntity> list,
                            Comparator<? super LivingEntity> comparator) {
        PiglinTrial a = active;
        if (a == null || !(owner instanceof AbstractPiglin)) {
            list.sort(comparator);
            return;
        }
        if (a.level!=level || list.size()!=159) throw new AssertionError("Unexpected sensor size "+list.size());
        a.calls++;
        var expected = a.audit ? new ArrayList<>(list) : null;
        if (a.original || !BenchControl.apply(level,owner,list)) list.sort(comparator);
        if (expected!=null) {
            expected.sort(comparator);
            for (int i=0; i<expected.size(); i++)
                if (list.get(i)!=expected.get(i)) throw new AssertionError("Rank mismatch");
            a.audited++;
        }
    }

    void advance() {
        int now = level.getServer().getTickCount();
        if (last!=0 && now!=last+1) throw new AssertionError("Tick gap");
        last = now;
        String mode = NAMES[SCHEDULE.charAt(block)-'A'];
        if (age==0) {
            original = mode.equals("original");
            BenchControl.original = original;
            BenchControl.reset(level.getServer(), original ? "serial" : mode);
            audit = true;
            auditStart = audited;
        }
        int i = age-WARM;
        if (i==0) {
            audit = false;
            test.assertTrue(audited-auditStart==240, "Warm-up count "+(audited-auditStart));
            calls = 0;
            if (block>=4) {
                System.out.println("PTBEFORE,"+BenchControl.stats());
                window.begin();
                cost.begin();
            }
        }
        if (i>0) times[i-1]=level.getServer().tickTimes[(now-1)%100];
        if (i==N) {
            if (block>=4) {
                String counters = cost.end();
                System.out.println("PTCOST,piglins,"+(block-4)+","+mode+","+N+","+counters+","+calls);
                System.out.println(window.finish("piglins",0,N));
                System.out.println("PTAFTER,"+BenchControl.stats());
                System.out.println("PTNS,"+Arrays.toString(times));
            }
            test.assertTrue(calls==800,"AI sensor count "+calls);
            for (AbstractPiglin p : actors)
                test.assertTrue(p.isAlive() && !p.isNoAi() && p.chunkPosition().equals(new ChunkPos(x>>4,z>>4)),
                        "Piglin left trial");
            if (++block==SCHEDULE.length()) {
                System.out.println("PTREPLAY,piglins,80,80,159,"+audited);
                active = null;
                actors.forEach(AbstractPiglin::discard);
                targets.forEach(ArmorStand::discard);
                test.succeed();
                return;
            }
            age = 0;
        } else {
            // Only the stands move. All observers keep their normal Brain schedule.
            if (age%5==0) for (int j=0;j<80;j++)
                targets.get(j).setPos(x+.5+((j+age/5)&15),223,z+.5+j/16);
            age++;
        }
        test.runAfterDelay(1,this::advance);
    }
}
