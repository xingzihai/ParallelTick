package dev.ptlab;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class LiveLab extends Arena<Mob> {
    @GameTest(batch="profile",template="test_room",timeoutTicks=3000)
    public static void profile(GameTestHelper h){
        new LiveLab(h,h.absolutePos(BlockPos.ZERO)).begin();
    }
    final GameTestHelper helper;
    final ServerLevel level;
    LiveLab(GameTestHelper h, BlockPos pos){
        super(pos.getX(),pos.getZ());
        helper=h;
        level=h.getLevel();
        if(level.getSeed()!=0L) throw new AssertionError("Seed");
        if(!level.getForcedChunks().contains(net.minecraft.world.level.ChunkPos.asLong(x>>4,z>>4)))
            level.setChunkForced(x>>4,z>>4,true);
        level.getGameRules().getRule(GameRules.RULE_MAX_ENTITY_CRAMMING).set(0,level.getServer());
    }
    protected void stone(int x,int y,int z){
        level.setBlockAndUpdate(new BlockPos(x,y,z),Blocks.STONE.defaultBlockState());
    }
    protected Mob spawn(boolean villager,boolean mobile,double x,double z){
        Mob e=villager?new Villager(EntityType.VILLAGER,level):new Pig(EntityType.PIG,level);
        if(!villager&&!mobile)e.setNoAi(true);
        if(!mobile){
            e.setNoGravity(true);
            e.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
        }
        e.setPersistenceRequired();
        e.setPos(x,Y,z);
        if(!level.addFreshEntity(e))throw new AssertionError("Spawn");
        return e;
    }
    protected boolean valid(Mob e,int age,int x,int z,boolean pile){
        return e.isAlive()&&e.tickCount>=age&&e.chunkPosition().x==(x>>4)&&e.chunkPosition().z==(z>>4)
            &&(!pile||(e.getX()==x+8&&e.getY()==Y&&e.getZ()==z+8));
    }
    protected void discard(Mob e){e.discard();}
    protected int tick(){return level.getServer().getTickCount();}
    protected long[] ring(){return level.getServer().tickTimes;}
    protected void later(){helper.runAfterDelay(1L,this::advance);}
    protected void finish(){
        var server=level.getServer();
        if(!Boolean.getBoolean("r1.forge")){
            var op=server.createCommandSourceStack().withLevel(level).withPermission(2);
            if(server.getCommands().performPrefixedCommand(op,"paralleltick status")!=1)
                throw new AssertionError("Missing ParallelTick");
        }
        helper.succeed();
    }
}
