package dev.ptlab;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.regex.Pattern;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.Villager;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class LiveLab {
    private static final class Probe extends NearestLivingEntitySensor<Villager>{
        void observe(ServerLevel level,Villager observer){super.doTick(level,observer);}
    }
    private static final class Output implements CommandSource {
        private String message;
        @Override public void sendSystemMessage(Component text){message=text.getString();}
        @Override public boolean acceptsSuccess(){return true;}
        @Override public boolean acceptsFailure(){return true;}
        @Override public boolean shouldInformAdmins(){return false;}
    }
    private static long value(String msg, String key) {
        var m=Pattern.compile(" "+key+"=(\\d+)").matcher(msg);
        if(!m.find())throw new IllegalStateException("No "+key+" in "+msg);
        return Long.parseLong(m.group(1));
    }
    @GameTest(batch = "forgelab", template = "test_room", timeoutTicks = 130)
    public static void live(GameTestHelper test) {
        var level=test.getLevel();
        var server=level.getServer();
        var output=new Output();
        var op=server.createCommandSourceStack().withLevel(level).withSource(output).withPermission(2);
        var commands=server.getCommands();
        var pos=test.absolutePos(BlockPos.ZERO);
        int x=(pos.getX() & ~15)+8;
        int z=(pos.getZ() & ~15)+8;
        var villager=new Villager(EntityType.VILLAGER,level);
        villager.setNoAi(true);
        villager.setNoGravity(true);
        villager.setPos(x,220,z);
        test.assertTrue(level.addFreshEntity(villager),"villager spawn");
        var actors=new ArrayList<ArmorStand>();
        for(int i=0;i<64;i++){
            var stand=new ArmorStand(EntityType.ARMOR_STAND,level);
            stand.setPos(x+.25+(i*37%7),220,z+.25+(i*17%5));
            stand.setNoGravity(true);
            test.assertTrue(level.addFreshEntity(stand),"stand spawn");
            actors.add(stand);
        }
        var sensor=new Probe();
        boolean active=Boolean.getBoolean("ptlab.active");
        boolean baseline=Boolean.getBoolean("ptlab.baseline");
        long initialApplied=0,initialRejected=0;
        if(!baseline){
            test.assertTrue(commands.performPrefixedCommand(op,"paralleltick status")==1,"status command failed");
            test.assertTrue(output.message.contains("live="+active),output.message);
            if(active){
                initialApplied=value(output.message,"applied");
                initialRejected=value(output.message,"rejected");
            }
        }
        final long baseApplied=initialApplied,baseRejected=initialRejected;
        long[] trace={7};
        for(int tick=1;tick<=100;tick++) {
            int t=tick;
            test.runAtTickTime(t,()->{
                if(t==30)actors.get(0).setPos(x+7,220,z+7);
                if(t==60){
                    var prev=actors.remove(4);
                    prev.discard();
                    var added=new ArmorStand(EntityType.ARMOR_STAND,level);
                    added.setNoGravity(true);
                    added.setPos(x,220,z);
                    test.assertTrue(level.addFreshEntity(added),"replacement failed");
                    actors.add(added);
                }
                if(t==80)for(var e:actors)e.setPos(x+1,220,z+1);
                sensor.observe(level,villager);
                var found=villager.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
                var expected=new ArrayList<>(actors);
                expected.sort(Comparator.comparingDouble(villager::distanceToSqr));
                if(!found.equals(expected))throw new IllegalStateException("order at tick="+t);
                for(var entity:found)trace[0]=31*trace[0]+actors.indexOf(entity);
                if(t==100){
                    // Check reuse and two invalidations in a single actual production tick.
                    // The 100-tick trace signature above remains comparable across releases.
                    var target=actors.get(3);
                    float health=target.getHealth();
                    for(int stage=0;stage<3;stage++){
                        if(stage==1)target.setHealth(0);
                        if(stage==2)target.setHealth(health);
                        sensor.observe(level,villager);
                        var actual=villager.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
                        var wanted=new ArrayList<>(expected);
                        if(stage==1)wanted.remove(target);
                        test.assertTrue(actual.equals(wanted),"same-tick health stage "+stage);
                    }
                    if(!baseline){
                        test.assertTrue(commands.performPrefixedCommand(op,"paralleltick status")==1,"status command failed");
                        test.assertTrue(output.message.contains("live="+active),output.message);
                        if(active){
                            test.assertTrue(value(output.message,"applied")>baseApplied && value(output.message,"rejected")>baseRejected
                                  && value(output.message,"faults")==0,output.message);
                        }
                        System.out.println("PT_LABSTATUS "+output.message);
                    }
                    System.out.println("PT_TRACE ticks=100 count=64 move=30 replace=60 overlap=80 orderHash="+Long.toHexString(trace[0]));
                    actors.forEach(ArmorStand::discard);
                    villager.discard();
                    test.succeed();
                }
            });
        }
    }
}
