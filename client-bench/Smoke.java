package dev.paralleltick.clienttest;

import dev.paralleltick.core.client.RenderBudget;
import dev.paralleltick.forge.LiveSort;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;

/** Included only by the isolated client smoke project. Never runs in a distributed JAR. */
@Mod.EventBusSubscriber(modid = "paralleltick", value = Dist.CLIENT)
public final class Smoke {
    private static final String ID = "pt-test-" + UUID.randomUUID();
    private static int state, age, frames, pausedFrames, atPause;
    private static volatile boolean requested, stopRequested, stopped;
    private static volatile int verified;
    private static Fixture fixture; // Integrated server thread only

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @SubscribeEvent
    public static void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        check(++age <= 5000, "Test did not finish");
        if (mc.getOverlay() != null) return;
        if (state == 0 && mc.screen instanceof TitleScreen) {
            check(!mc.getLevelSource().levelExists(ID), "Level already exists");
            state = 1;
            String version = ModList.get().getModContainerById("paralleltick")
                    .orElseThrow().getModInfo().getVersion().toString();
            System.out.println("PTCLIENT creating version=" + version);
            mc.createWorldOpenFlows().createFreshLevel(ID,
                    new LevelSettings(ID, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                            true, new GameRules(), WorldDataConfiguration.DEFAULT),
                    new WorldOptions(0L, false, false),
                    regs -> regs.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                            .createWorldDimensions());
        } else if (state == 1 && mc.player != null && mc.screen == null && mc.level != null) {
            check(mc.getSingleplayerServer() != null, "Missing integrated server");
            state = 2;
            requested = true;
            System.out.println("PTCLIENT ready");
        } else if (state == 4 && stopped) {
            state = 5;
            mc.level.disconnect();
            mc.clearLevel();
            System.out.println("PTCLIENT done");
            mc.stop();
        }
    }

    private static void command(String input) {
        check(ClientCommandHandler.runCommand(input), "Local command did not run: " + input);
    }

    @SubscribeEvent
    public static void frame(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END || state < 2 || state >= 4) return;
        Minecraft mc = Minecraft.getInstance();
        if (state == 3) {
            if (mc.isPaused() && mc.screen instanceof PauseScreen) {
                if (++pausedFrames == 10) atPause = verified;
                if (pausedFrames == 30) {
                    check(verified == atPause, "Simulation progressed while paused");
                    System.out.println("PTCLIENT paused frames=30 stable=true");
                    mc.setScreen(null);
                    state = 2;
                }
            }
            return;
        }
        if (mc.screen != null || mc.getOverlay() != null || mc.player == null || mc.isPaused()
                || !mc.isWindowActive() || verified < 20) return;
        if (++frames == 90) {
            command("ptframes 60");
            command("ptframes cancel");
            command("ptframes 600");
        } else if (frames == 290) {
            state = 3;
            mc.pauseGame(false);
        } else if (frames == 710) {
            check(verified > atPause + 20, "Simulation did not resume");
            command("ptframes status");
            state = 4;
            stopRequested = true;
        }
    }

    @SubscribeEvent
    public static void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !requested || stopped) return;
        var server = event.getServer();
        check(server.isSameThread() && !server.isDedicatedServer(), "Wrong logical side");
        if (fixture == null) fixture = new Fixture(server.overworld());
        if (stopRequested) {
            fixture.finish();
            fixture = null;
            stopped = true;
        } else {
            fixture.verify();
            verified++;
        }
    }

    /** Second height in the very same chunk. Keep the original small fixture alive. */
    private static final class Dense extends NearestLivingEntitySensor<Villager> {
        private final ArrayList<ArmorStand> stands = new ArrayList<>();
        private final ArrayList<Villager> villagers = new ArrayList<>();
        private final ServerLevel level;
        private final int x, z;
        private int checks;
        private final long before = counter("parallelUsed");
        private final long submitted = counter("submitted");

        Dense(ServerLevel level, int x, int z) {
            this.level = level;
            this.x = x;
            this.z = z;
            for (int i=0; i<256; i++) {
                var e = new ArmorStand(EntityType.ARMOR_STAND, level);
                e.setNoGravity(true);
                e.setPos(x + 0.5 + i%16, 260, z + 0.5 + i/16);
                check(level.addFreshEntity(e), "Cannot spawn dense target");
                stands.add(e);
            }
            for (int i=0; i<24; i++) {
                var e = new Villager(EntityType.VILLAGER, level);
                e.setNoAi(true);
                e.setNoGravity(true);
                e.setPos(x + 1 + (i%8)*2, 260, z + 2 + (i/8)*4);
                check(level.addFreshEntity(e), "Cannot spawn dense observer");
                villagers.add(e);
            }
        }

        static long counter(String name) {
            for (String item : LiveSort.stats().split(" ")) {
                if (item.startsWith(name+"=")) return Long.parseLong(item.substring(name.length()+1));
            }
            throw new AssertionError(name);
        }

        void verify(int tick) {
            if (tick == 128) {
                check(counter("submitted") == submitted, "Unexpected speculation for cheap motion");
                System.out.println("PTCLIENT easy=279 checks=3072 submitted=0");
            }
            if (tick >= 128) {
                for (int i = 0; i < villagers.size(); i++) {
                    villagers.get(i).setPos(x + 1 + 2 * ((i + tick * 3) & 7), 260, z + 2 + (i/8)*4);
                }
            } else for (int i=0; i<villagers.size(); i+=4) {
                double shift = (tick & 1)==0 ? -0.25 : 0.25;
                villagers.get(i).setPos(x + 1 + (i%8)*2 + shift, 260, z + 2 + (i/8)*4);
            }
            for (var v : villagers) {
                var box = v.getBoundingBox().inflate(radiusXZ(),radiusY(),radiusXZ());
                var expected = level.getEntitiesOfClass(LivingEntity.class, box, e -> e != v && e.isAlive());
                expected.sort(Comparator.comparingDouble((LivingEntity e) -> v.distanceToSqr(e)));
                super.doTick(level, v);
                var actual = v.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
                check(actual.size()==279 && expected.size()==279, "Dense membership at "+tick);
                for (int i=0; i<279; i++) check(actual.get(i)==expected.get(i), "Dense order");
                checks++;
            }
        }

        void finish() {
            long adopted = counter("parallelUsed") - before;
            System.out.println("PTCLIENT dense=279 checks=" + checks + " adopted=" + adopted +
                    " contributors=" + counter("maxContributors") + " faults=" + counter("faults"));
            check(checks==24*256 && counter("faults")==0, "Dense fixture interrupted");
            if (Boolean.getBoolean("paralleltick.disableLive")) {
                check(adopted==0 && counter("submitted")==0, "Disabled session dispatched work");
            } else {
                check(adopted>0, "No integrated worker adopted. Check local render pressure.");
            }
            villagers.forEach(Villager::discard);
            stands.forEach(ArmorStand::discard);
        }
    }

    private static final class Fixture extends NearestLivingEntitySensor<Villager> {
        private final ServerLevel level;
        private final Villager observer;
        private final ArrayList<ArmorStand> stands = new ArrayList<>();
        private final int x, z;
        private int yielding;
        private Dense dense;
        private boolean denseDone;

        Fixture(ServerLevel world) {
            level = world;
            check(level.getSeed() == 0L && level.players().size() == 1, "Unexpected world");
            var chunk = level.players().get(0).chunkPosition();
            x = chunk.getMinBlockX();
            z = chunk.getMinBlockZ();
            observer = new Villager(EntityType.VILLAGER, level);
            observer.setNoGravity(true);
            observer.setNoAi(true);
            observer.setPos(x + 8, 220, z + 8);
            check(level.addFreshEntity(observer), "Cannot spawn villager");
            for (int i = 0; i < 64; i++) {
                ArmorStand stand = new ArmorStand(EntityType.ARMOR_STAND, level);
                stand.setNoGravity(true);
                int slot = i * 17 % 64;
                stand.setPos(x + 0.5 + 2 * (slot % 8), 220, z + 0.5 + 2 * (slot / 8));
                check(level.addFreshEntity(stand), "Cannot spawn stand");
                stands.add(stand);
            }
        }

        void verify() {
            if (verified == 96) dense = new Dense(level, x, z);
            if (dense != null) {
                dense.verify(verified - 96);
                if (verified == 351) {
                    dense.finish();
                    dense = null;
                    denseDone = true;
                }
            }
            if (RenderBudget.shouldYield(level.getServer())) yielding++;
            if (verified % 50 == 0) {
                double offset = verified % 100 == 0 ? 0.5 : 8.125;
                stands.get(0).setPos(x + offset, 220, z + offset);
            }
            var expected = new ArrayList<>(stands);
            expected.sort(Comparator.comparingDouble(s -> observer.distanceToSqr(s)));
            super.doTick(level, observer);
            var actual = observer.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES).orElseThrow();
            check(expected.equals(actual), "Candidate order changed at call " + verified);
        }

        void finish() {
            check(denseDone, "Dense fixture missing");
            String stats = LiveSort.stats();
            System.out.println("PTCLIENT sensors=64 verified=" + verified + " yielding=" + yielding + " " + stats);
            check(stats.contains("faults=0"), "Unhandled worker fault");
            if (Boolean.getBoolean("paralleltick.disableLive")) {
                check(stats.startsWith("live=false") && stats.contains("applied=0"), "Unexpected live result");
            } else {
                check(stats.startsWith("live=true") && !stats.contains("applied=0"), "No applied prediction");
                check(!stats.contains("rejected=0"), "No changed input was rejected");
            }
            stands.forEach(ArmorStand::discard);
            observer.discard();
        }
    }
}
