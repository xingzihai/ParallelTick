package dev.paralleltick.benchmark;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

final class ForgeFixture implements TickSeries.Fixture {
    private final ServerLevel level;
    private final int x, z;
    private TickSeries.Replay<LivingEntity> replay;
    @Override public TickSeries.Replay<LivingEntity> replay() { return replay; }

    @Override public void reset(String mode) {
        dev.paralleltick.forge.BenchControl.reset(level.getServer(),mode);
    }
    @Override public void counters(String scene,boolean begin) {
        System.out.println((begin ? "PTBEFORE," : "PTAFTER,") + dev.paralleltick.forge.LiveSort.stats());
    }

    private final List<Villager> villagers = new ArrayList<>();
    private final List<BlockPos> floors = new ArrayList<>();
    private final List<BlockPos> hoppers = new ArrayList<>();

    ForgeFixture(ServerLevel level, int x, int z) {
        this.level = level;
        this.x = x;
        this.z = z;
        if (level.getSeed() != 0L) throw new IllegalStateException("Unexpected GameTest seed");
        if (!level.getForcedChunks().contains(net.minecraft.world.level.ChunkPos.asLong(x >> 4, z >> 4)))
            level.setChunkForced(x >> 4, z >> 4, true);
        System.out.println("PTWORLD," + level.getSeed() + "," + x + "," + z);
    }

    @Override public int tick() { return level.getServer().getTickCount(); }
    @Override public long[] tickTimes() { return level.getServer().tickTimes; }

    private BlockPos at(int i) { return new BlockPos(x + 1 + 2 * (i % 8), 220, z + 1 + 2 * (i / 8)); }

    @Override public void setup(String scene) {
        switch (scene) {
            case "idle" -> {}
            case "villagers" -> {
                for (int i = 0; i < 48; i++) {
                    var pos = at(i);
                    floors.add(pos.below());
                    level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
                    var v = new Villager(EntityType.VILLAGER, level);
                    v.setNoGravity(true);
                    v.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
                    v.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
                    if (!level.addFreshEntity(v)) throw new IllegalStateException("Villager not added");
                    villagers.add(v);
                }
            }
            case "hoppers" -> {
                for (int i = 0; i < 64; i++) {
                    var pos = at(i);
                    level.setBlockAndUpdate(pos.below(), Blocks.BARREL.defaultBlockState());
                    level.setBlockAndUpdate(pos, Blocks.HOPPER.defaultBlockState());
                    inventory(pos).setItem(0, new ItemStack(Items.STONE, 64));
                    hoppers.add(pos);
                }
            }
            case "fixed", "moving", "churn", "crowd" -> {
                replay = new TickSeries.Replay<>(scene, x, z) {
                    private final SensorBenchmark.Sensor sensor = new SensorBenchmark.Sensor();
                    @Override protected LivingEntity spawn(boolean observer, double x, double y, double z) {
                        LivingEntity entity;
                        if (observer) {
                            var v = new Villager(EntityType.VILLAGER, level);
                            v.setNoAi(true);
                            entity = v;
                        } else {
                            entity = new ArmorStand(EntityType.ARMOR_STAND, level);
                        }
                        entity.setNoGravity(true);
                        place(entity, x, y, z);
                        if (!level.addFreshEntity(entity)) throw new IllegalStateException("Replay spawn failed");
                        return entity;
                    }
                    @Override protected void place(LivingEntity e, double x, double y, double z) {
                        e.setPos(x, y, z);
                    }
                    @Override protected boolean at(LivingEntity e, double x, double y, double z) {
                        return e.isAlive() && e.getX() == x && e.getY() == y && e.getZ() == z;
                    }
                    @Override protected List<LivingEntity> measure(LivingEntity v) {
                        sensor.measure(level, (Villager) v);
                        return v.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
                    }
                    @Override protected void discard(LivingEntity e) { e.discard(); }
                };
                replay.setup();
            }
            default -> throw new IllegalArgumentException(scene);
        }
    }

    private Container inventory(BlockPos pos) { return (Container) level.getBlockEntity(pos); }

    @Override public void verify(String scene) {
        if (scene.equals("villagers")) {
            for (var v : villagers) {
                if (!v.isAlive() || v.tickCount < 120 || (v.getBlockX() & ~15) != x || (v.getBlockZ() & ~15) != z)
                    throw new IllegalStateException("Villager workload changed: " + v.tickCount);
            }
            System.out.println("PTVILLAGERS," + villagers.size() + "," + villagers.get(0).tickCount);
        }
        if (scene.equals("hoppers")) {
            int transferred = 0;
            for (var pos : hoppers) {
                int arrived = inventory(pos.below()).countItem(Items.STONE);
                if (arrived <= 0 || arrived + inventory(pos).countItem(Items.STONE) != 64)
                    throw new IllegalStateException("Hopper workload changed: " + arrived);
                transferred += arrived;
            }
            System.out.println("PTHOPPER," + transferred);
        }
    }

    @Override public void clear() {
        replay = null;
        villagers.forEach(Villager::discard);
        villagers.clear();
        floors.forEach(pos -> level.removeBlock(pos, false));
        floors.clear();
        for (var pos : hoppers) {
            inventory(pos).clearContent();
            inventory(pos.below()).clearContent();
            level.removeBlock(pos, false);
            level.removeBlock(pos.below(), false);
        }
        hoppers.clear();
    }
}
