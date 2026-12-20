import dev.paralleltick.benchmark.TickSeries;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Comparator;
import java.util.Locale;

/** Direct calls to the public API in Mojang's unmodified 1.20.1 server bundle. */
public final class VanillaBench {
    private static final int WARMUP = 3000, GROUPS = 101, CALLS = 128;

    public static void start() throws IOException {
        aa.a();  // SharedConstants.tryDetectVersion
        acs.a(); // Bootstrap.bootStrap
        var world = dyy.b(Path.of(".")).d("world"); // LevelStorageSource
        var packs = akl.a(world); // ServerPacksSource.createPackRepository
        var test = new qi("bench", "sensor", "test_room", 45000, 0L, true, VanillaBench::compare);
        var batch = new pm("bench", List.of(test), null, null);
        MinecraftServer.a(thread -> {
            var server = pw.a(thread, world, packs, List.of(batch), new gu(0, -60, 0));
            // MinecraftServer advances GameTestTicker only when IS_RUNNING_IN_IDE is set.
            aa.aS = true;
            return server;
        });
    }

    // NearestLivingEntitySensor<Villager>. No reflection in the timing loop.
    static final class Sensor extends bpy<byb> {
        void measure(aif level, byb villager) {
            super.a(level, villager);
        }
    }

    private static void compare(pq helper) {
        var origin = helper.i(gu.b); // GameTestHelper.absolutePos(BlockPos.ZERO)
        var level = helper.a();
        int x = origin.u() & ~15, z = origin.w() & ~15;
        require(level.A() == 0L, "Unexpected GameTest world seed");
        System.out.println("PTMODE,vanilla,0");
        aa.aS = false; // Preserve the release flag during the synchronous sensor benchmark.
        try {
            run(level, x, z);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            aa.aS = true;
        }
        advance(helper, new TickSeries(new Fixture(level, x, z)));
    }

    private static void advance(pq helper, TickSeries series) {
        if (series.advance()) {
            helper.g(); // GameTestHelper.succeed
        } else {
            // GameTestInfo removes the current Runnable after it has returned.
            helper.b(1L, () -> advance(helper, series)); // GameTestHelper.runAfterDelay
        }
    }

    /** Same single-chunk workloads as the Forge fixture, using vanilla server symbols. */
    private static final class Fixture implements TickSeries.Fixture {
        private final aif level;
        private final int x, z;
        private TickSeries.Replay<bfz> replay;
        @Override public TickSeries.Replay<bfz> replay() { return replay; }

        private final List<byb> villagers = new ArrayList<>();
        private final List<gu> blocks = new ArrayList<>();
        private final List<gu> hoppers = new ArrayList<>();

        Fixture(aif level, int x, int z) {
            this.level = level;
            this.x = x;
            this.z = z;
            // StructureUtils.forceLoadChunks normally covers this chunk.
            if (!level.u().contains(clt.c(x >> 4, z >> 4))) level.a(x >> 4, z >> 4, true);
            System.out.println("PTWORLD," + level.A() + "," + x + "," + z);
        }

        @Override public int tick() { return level.n().ag(); }
        @Override public long[] tickTimes() { return level.n().k; }

        private void place(gu pos, cpn block) {
            require(level.b(pos, block.n()), "Could not place fixture block");
            blocks.add(pos);
        }

        @Override public void setup(String scene) {
            switch (scene) {
                case "idle" -> { }
                case "villagers" -> {
                    for (int i = 0; i < 48; ++i) {
                        int px = x + 1 + 2 * (i % 8), pz = z + 1 + 2 * (i / 8);
                        place(new gu(px, 219, pz), cpo.b); // STONE
                        var villager = new byb(bfn.bf, level);
                        villager.e(true); // setNoGravity
                        villager.a(bhg.d).a(0.0); // MOVEMENT_SPEED.setBaseValue
                        villager.e(px + .5, 220.0, pz + .5);
                        require(level.b(villager), "AI villager not spawned");
                        villagers.add(villager);
                    }
                }
                case "hoppers" -> {
                    for (int i = 0; i < 64; ++i) {
                        var pos = new gu(x + 1 + 2 * (i % 8), 220, z + 1 + 2 * (i / 8));
                        place(pos.d(), cpo.nU); // BARREL
                        place(pos, cpo.hc); // HOPPER
                        ((dal) level.c_(pos)).a(0, new cfz(cgc.b, 64)); // setItem(0, 64 stone)
                        hoppers.add(pos);
                    }
                }
                case "fixed", "moving", "churn", "crowd" -> {
                    replay = new TickSeries.Replay<>(scene, x, z) {
                        private final Sensor sensor = new Sensor();
                        @Override protected bfz spawn(boolean observer, double x, double y, double z) {
                            bfz entity;
                            if (observer) {
                                var v = new byb(bfn.bf, level);
                                v.t(true); // setNoAi
                                entity = v;
                            } else {
                                entity = new bux(bfn.d, level);
                            }
                            entity.e(true); // setNoGravity
                            place(entity, x, y, z);
                            require(level.b(entity), "Replay spawn failed");
                            return entity;
                        }
                        @Override protected void place(bfz e, double x, double y, double z) { e.e(x, y, z); }
                        @Override protected boolean at(bfz e, double x, double y, double z) {
                            return e.bs() && e.dn() == x && e.dp() == y && e.dt() == z;
                        }
                        @Override protected List<bfz> measure(bfz v) {
                            sensor.measure(level, (byb) v);
                            return v.dK().c(bpb.g).orElseThrow();
                        }
                        @Override protected void discard(bfz e) { e.ai(); }
                    };
                    replay.setup();
                }
                default -> throw new IllegalArgumentException(scene);
            }
        }

        @Override public void verify(String scene) {
            switch (scene) {
                case "idle" -> { }
                case "villagers" -> {
                    require(villagers.size() == 48, "Unexpected villager count");
                    for (var villager : villagers) {
                        require(villager.bs() && villager.ag >= 120, "Villager not ticking");
                        var chunk = villager.dk();
                        require(chunk.e == x >> 4 && chunk.f == z >> 4, "Villager left fixture chunk");
                    }
                    System.out.println("PTVILLAGERS," + villagers.size() + "," + villagers.get(0).ag);
                }
                case "hoppers" -> {
                    require(hoppers.size() == 64, "Unexpected hopper count");
                    int total = 0;
                    for (var pos : hoppers) {
                        int received = ((czg) level.c_(pos.d())).a_(cgc.b); // Barrel.countItem(STONE)
                        int remaining = ((dal) level.c_(pos)).a_(cgc.b);
                        require(received > 0 && received + remaining == 64, "Hopper transfer mismatch");
                        total += received;
                    }
                    System.out.println("PTHOPPER," + total);
                }
                default -> throw new IllegalArgumentException(scene);
            }
        }

        @Override public void clear() {
            replay = null;
            villagers.forEach(byb::ai);
            villagers.clear();
            for (var pos : blocks) {
                if (level.c_(pos) instanceof bdq container) container.a(); // clearContent
                level.a(pos, false); // removeBlock
            }
            blocks.clear();
            hoppers.clear();
        }
    }

    private static void run(aif level, int x, int z) throws IOException {
        System.out.printf(Locale.ROOT, "Vanilla 1.20.1, Java %s, CPU count %d, flags %s%n",
                Runtime.version(), Runtime.getRuntime().availableProcessors(),
                java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                        .filter(flag -> flag.startsWith("-X")).toList());
        int tick = level.n().ag();
        var villager = new byb(bfn.bf, level); // new Villager(EntityType.VILLAGER, level)
        villager.e(x + 8.0, 220.0, z + 8.0);
        villager.t(true); // setNoAi
        require(level.b(villager), "Villager not spawned");
        var sensor = new Sensor();
        StringBuilder csv = new StringBuilder("scenario,candidates,warmup,groups,calls_per_group,p50_us,p95_us\n");
        StringBuilder raw = new StringBuilder("scenario,group,elapsed_ns\n");
        var window = new TickSeries.Window();
        for (int count : new int[]{0, 8, 64, 128, -128}) {
            boolean preheat = count == 0;
            if (preheat) count = 128;
            String label = count < 0 ? "ties128" : "grid" + count;
            var stands = new ArrayList<bux>();
            for (int i = 0; i < Math.abs(count); i++) {
                var stand = new bux(bfn.d, level); // new ArmorStand(EntityType.ARMOR_STAND, level)
                stand.e(x + (count < 0 ? 9 : .5 + i * 37 % 16), 220.0,
                        z + (count < 0 ? 8 : .5 + i * 53 / 16 % 16));
                require(level.b(stand), "Armor stand not spawned");
                stands.add(stand);
            }
            for (int i = 0; i < (preheat ? 50000 : WARMUP); ++i) sensor.measure(level, villager);
            var memory = bpb.g; // MemoryModuleType.NEAREST_LIVING_ENTITIES
            var expected = new ArrayList<>(stands);
            expected.sort(Comparator.comparingDouble((bux stand) -> villager.f((bfj) stand))); // Entity.distanceToSqr
            require(expected.equals(villager.dK().c(memory).orElseThrow()), "Different candidate order");
            if (preheat) {
                stands.forEach(bux::ai);
                continue;
            }
            for (String scene : count < 0 ? new String[]{label, "tiesWarm128", "tiesRepeat128"} : new String[]{label}) {
                int warmup = scene.equals(label) ? WARMUP : 30000;
                if (!scene.equals(label)) for (int i = 0; i < warmup; i++) sensor.measure(level, villager);
                String[] events = new String[5];
                long[] times = new long[GROUPS];
                for (int g = 0; g < GROUPS; g++) {
                    if (g % 20 == 0 && g < 100) window.begin();
                    long begin = System.nanoTime();
                    for (int i = 0; i < CALLS; ++i) sensor.measure(level, villager);
                    times[g] = System.nanoTime() - begin;
                    require(expected.equals(villager.dK().c(memory).orElseThrow()), "Order changed");
                    if (g == 100 || (g < 99 && g % 20 == 19)) {
                        int stage = Math.min(4, g / 20);
                        events[stage] = window.finish(scene, stage * 20, g + 1 - stage * 20);
                    }
                }
                for (String event : events) System.out.println(event);
                for (int g = 0; g < GROUPS; g++) {
                    System.out.printf(Locale.ROOT, "PTBENCH,%s,%d,%d%n", scene, g, times[g]);
                    raw.append(scene).append(',').append(g).append(',').append(times[g]).append('\n');
                }
                Arrays.sort(times);
                csv.append(String.format(Locale.ROOT, "%s,%d,%d,%d,%d,%.6f,%.6f%n", scene,
                        Math.abs(count), warmup, GROUPS, CALLS, perCall(times, .50), perCall(times, .95)));
            }
            stands.forEach(bux::ai); // Entity.discard
        }
        villager.ai();
        require(tick == level.n().ag(), "Tick count changed");
        System.out.println("Validated all sensor candidate sets and ordering within server tick " + tick);
        System.out.println(csv);
        Files.writeString(Path.of("vanilla.csv"), csv);
        Files.writeString(Path.of("samples.csv"), raw);
    }

    private static double perCall(long[] sorted, double quantile) {
        return sorted[(int) Math.ceil(quantile * sorted.length) - 1] / (CALLS * 1e3);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
