package dev.ptlab;

import net.minecraftforge.fml.common.Mod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.fml.ModList;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@Mod("ptlab")
@GameTestHolder("paralleltick")
@PrefixGameTestTemplate(false)
public final class Compat {
    public Compat(){}
    static float speed(Object kinetic) {
        try {
            return ((Number)kinetic.getClass().getMethod("getSpeed").invoke(kinetic)).floatValue();
        } catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    private static final class Sensor extends NearestLivingEntitySensor<Villager>{
        void observe(ServerLevel level,Villager observer){super.doTick(level,observer);}
    }
    @GameTest(batch = "compat", template = "test_room", timeoutTicks = 100)
    public static void smoke(GameTestHelper test){
        String loaded=ModList.get().getMods().stream().map(m->m.getModId()+"@"+m.getVersion()).sorted().collect(java.util.stream.Collectors.joining(","));
        System.out.println("PT_COMPAT mods="+loaded);
        for (String id : System.getProperty("ptlab.mods","paralleltick").split(",")) {
           test.assertTrue(ModList.get().isLoaded(id),"Expected mod "+id+" not found");
        }
        boolean create=ModList.get().isLoaded("create");
        boolean twilight=ModList.get().isLoaded("twilightforest");
        var motorPos=new BlockPos(1,1,2);
        var shaftPos=motorPos.east();
        if (create) {
            var motor=ForgeRegistries.BLOCKS.getValue(new ResourceLocation("create","creative_motor"));
            var shaft=ForgeRegistries.BLOCKS.getValue(new ResourceLocation("create","shaft"));
            test.setBlock(motorPos,motor.defaultBlockState().setValue(BlockStateProperties.FACING,Direction.EAST));
            test.setBlock(shaftPos,shaft.defaultBlockState().setValue(BlockStateProperties.AXIS,Direction.Axis.X));
        }
        var villager=test.spawn(EntityType.VILLAGER,1,1,1);
        villager.setNoAi(true); villager.setNoGravity(true);
        var prey=twilight?ForgeRegistries.ENTITY_TYPES.getValue(new ResourceLocation("twilightforest","deer")):EntityType.COW;
        var animal=(LivingEntity)test.spawn(prey,2,1,1);
        animal.setNoGravity(true);
        var sensor=new Sensor();
        test.runAtTickTime(20,()->{
            test.assertTrue(animal.isAlive() && animal.tickCount>0, "unticked animal");
            sensor.observe(test.getLevel(),villager);
            test.assertTrue(villager.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow().contains(animal), "sensor failed");
            System.out.println("PT_ANIMAL entity="+ForgeRegistries.ENTITY_TYPES.getKey(animal.getType())+" tick="+animal.tickCount+" found=true");
            if(create) {
                float motor=speed(test.getBlockEntity(motorPos));
                float shaft=speed(test.getBlockEntity(shaftPos));
                test.assertTrue(Float.isFinite(shaft)&&motor!=0&&motor==shaft,"spin mismatch");
                System.out.println("PT_CREATE motor="+motor+" shaft="+shaft+" tick=20");
                test.setBlock(motorPos,Blocks.AIR);
            }
        });
        test.runAtTickTime(40,()->{
            if(create) {
                float shaft=speed(test.getBlockEntity(shaftPos));
                test.assertTrue(shaft==0,"shaft failed to stop");
                System.out.println("PT_CREATE shaft="+shaft+" tick=40");
                test.setBlock(shaftPos,Blocks.AIR);
            }
            animal.discard();villager.discard();
            test.succeed();
        });
    }
}
