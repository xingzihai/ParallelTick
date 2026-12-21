package dev.paralleltick.forge;

import dev.paralleltick.core.live.SharedWorkers;
import dev.paralleltick.core.live.WorkBudget;
import dev.paralleltick.core.client.RenderBudget;
import dev.paralleltick.core.profile.Workload;
import dev.paralleltick.core.live.Prediction;
import dev.paralleltick.core.live.SortCosts;
import dev.paralleltick.core.live.DispatchPolicy;
import dev.paralleltick.core.live.PredictionPool;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.animal.Cat;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.Villager;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.WeakHashMap;

/** Single owner per logical server. No game object is reachable from a worker. */
public final class LiveSort {
    public interface Installed {}
    private static final ThreadLocal<LiveSort> LOCAL = new ThreadLocal<>();
    private static final int MIN = 64, MIN_PARALLEL = 128, MIN_PEERS = 8, MAX_OBSERVERS = 512;
    private final MinecraftServer server;
    private final PredictionPool pool;
    private final SharedWorkers workers;
    private final WorkBudget budget;
    private final boolean ownsWorkers;
    private final String reason;
    private final SortCosts costs;
    private boolean measuredWave;
    private final WeakHashMap<ServerLevel, DispatchPolicy> policies = new WeakHashMap<>();
    private DispatchPolicy.Bucket active;
    private long policySkip, policyProbe, policyBackoff, policyResume, policySamples;
    private long policyDispatchNs, policyRankNs, policyWaves, policyFullUsed;
    private long dispatchTime, localLeads;
    private boolean timeTrigger;
    private final LinkedHashMap<Integer, Slot> slots = new LinkedHashMap<>(64, .75f, true);
    private final double[] keys = new double[Prediction.LIMIT];
    private final int[] ids = new int[Prediction.LIMIT];
    private final LivingEntity[] scratch = new LivingEntity[Prediction.LIMIT];
    private final Prediction.Workspace work = new Prediction.Workspace();
    private final PredictionPool.Job[] jobs = new PredictionPool.Job[PredictionPool.MAX_JOBS];
    // Scan is bounded by the slot cache. The much smaller job cap applies
    // only after checking that each observer is actually in the snapshot.
    private final Slot[] targets = new Slot[MAX_OBSERVERS];
    private final long[] contributors = new long[16];
    private PredictionPool.Frame frame;
    private PredictionPool.Layout learned;
    private static final boolean SENSE_OFF = Boolean.getBoolean("paralleltick.disableSense");
    private final LiveSense sense = new LiveSense();
    private long sharedFrames, netherOrders, cartQueries, sizedQueries, changedSizes, stalePauses;
    private int invalidInWave;
    private long applied, submitted, fallback, rejected, dropped, bypass, failures;
    private long reused, direct, parallel, parallelRepairs, batches, late, invalid, cooldowns;
    private long fullChanges, localOnly, smallGroups;
    private int lastTick, count, fullUsed, maxContributors, distinct;
    private boolean attempted, inside, suspended;

    private static final class Slot {
        final int observerId;
        final WeakReference<LivingEntity> observer;
        final WeakReference<ServerLevel> level;
        Prediction order;
        PredictionPool.Layout layout;
        PredictionPool.Job job;
        int seen;
        boolean lastSortExpensive;
        Slot(ServerLevel world, LivingEntity entity) {
            observerId = entity.getId();
            observer = new WeakReference<>(entity);
            level = new WeakReference<>(world);
        }
    }

    private LiveSort(MinecraftServer server, SharedWorkers workers, String veto, boolean owned) {
        this.server = server;
        if (veto == null && !Installed.class.isAssignableFrom(NearestLivingEntitySensor.class))
            veto = "not-injected";
        reason = veto == null ? "verified" : veto;
        costs = new SortCosts(veto == null && Boolean.parseBoolean(
                System.getProperty("paralleltick.costSampling", "false")));
        this.workers = workers;
        budget = new WorkBudget(workers == null ? 0 : workers.size());
        ownsWorkers = owned;
        pool = veto == null && workers != null ? new PredictionPool(workers) : null;
        lastTick = server.getTickCount();
    }

    // Standalone entry for replay fixtures. Normal Forge sessions own their pool.
    static void start(MinecraftServer server, int workers, String veto) {
        start(server, workers > 0 ? new SharedWorkers(workers) : null, veto, true);
    }

    static void start(MinecraftServer server, SharedWorkers workers, String veto) {
        start(server, workers, veto, false);
    }

    private static void start(MinecraftServer server, SharedWorkers workers, String veto, boolean owned) {
        LiveSort previous = LOCAL.get();
        if (previous != null) stop(previous.server);
        LOCAL.set(new LiveSort(server, workers, veto, owned));
    }

    static void stop(MinecraftServer server) {
        LiveSort state = LOCAL.get();
        if (state == null || state.server != server) return;
        LOCAL.remove();
        state.finishWave();
        state.slots.clear();
        state.policies.clear();
        if (state.pool != null) state.pool.close();
        if (state.ownsWorkers && state.workers != null) state.workers.close();
    }

    private boolean enabled() { return !suspended && reason.equals("verified"); }

    private String feedback() {
        return "policyWaves=" + policyWaves + " policyFullUsed=" + policyFullUsed
                + " localLeads=" + localLeads + " policySkip=" + policySkip + " policyProbe=" + policyProbe
                + " policyBackoff=" + policyBackoff + " policyResume=" + policyResume
                + " policySamples=" + policySamples + " policyDispatchNs=" + policyDispatchNs
                + " policyRankNs=" + policyRankNs;
    }

    private static final boolean SPATIAL_OFF = Boolean.getBoolean("paralleltick.disableSpatial");
    private final PushSections sections = new PushSections();

    static PushSections spatial(ServerLevel level) {
        LiveSort s = LOCAL.get();
        return !SPATIAL_OFF && s != null && s.enabled() && level.getClass() == ServerLevel.class
                && level.getServer() == s.server ? s.sections : null;
    }

    static PushSections pendingSpatial() {
        LiveSort s = LOCAL.get();
        return s == null ? null : s.sections;
    }

    private long brainBuilds, brainHits;

    public static boolean trackBrain(ServerLevel level, LivingEntity mob, boolean build) {
        LiveSort s = LOCAL.get();
        if (s == null || !s.enabled() || level.getClass() != ServerLevel.class
                || level.getServer() != s.server || mob.level() != level || mob.isRemoved()) return false;
        Class<?> c = mob.getClass();
        if (c != net.minecraft.world.entity.npc.Villager.class
                && c != net.minecraft.world.entity.monster.piglin.Piglin.class
                && c != net.minecraft.world.entity.monster.piglin.PiglinBrute.class) return false;
        if (build) s.brainBuilds++; else s.brainHits++;
        return true;
    }

    private Workload workload;
    private String lastWorkload = "workload=idle";

    static WorkBudget budget(MinecraftServer server) {
        return workers(server) == null ? null : LOCAL.get().budget;
    }

    static SharedWorkers workers(MinecraftServer server) {
        LiveSort s = LOCAL.get();
        return s != null && s.server == server && s.enabled() && s.pool != null ? s.workers : null;
    }

    static boolean surveyEnabled(MinecraftServer server) {
        return workers(server) != null;
    }

    static boolean measuring() {
        LiveSort s = LOCAL.get();
        return s != null && s.workload != null;
    }

    static String workload(MinecraftServer server, int ticks, boolean sensors) {
        LiveSort s = LOCAL.get();
        if (s == null || s.server != server || !server.isSameThread()) return "workload=inactive";
        if (ticks > 0 && s.workload == null) s.workload = new Workload(ticks, sensors && s.enabled());
        return s.workload == null ? s.lastWorkload : s.workload.report();
    }

    static void tickWorkload(MinecraftServer server, boolean beginning) {
        LiveSort s = LOCAL.get();
        if (s == null || s.server != server || s.workload == null) return;
        Workload w = s.workload;
        long calls = s.applied + s.fallback + s.bypass;
        if (beginning) {
            w.begin(calls, s.fullChanges, s.submitted, s.parallel);
        } else {
            int tick = server.getTickCount();
            long[] times = server.tickTimes;
            long ns = times.length == 100 && tick >= 0 ? times[tick % 100] : -1;
            w.end(ns, calls, s.fullChanges, s.submitted, s.parallel, s.enabled());
            if (w.done()) {
                s.lastWorkload = w.report();
                s.workload = null;
            }
        }
    }

    public static String costReport() {
        LiveSort s = LOCAL.get();
        return s == null ? "inactive" : s.feedback() + " " + s.costs.stats();
    }

    public static long backgroundLanes(MinecraftServer server) {
        var shared = workers(server);
        return shared == null ? 0 : shared.backgroundLanes();
    }

    /**
     * Only change the initial capacity of this query's newly allocated result.
     * The unbounded typed query is the same overload used by Level in Forge 47.4.10.
     * The previous size cannot limit traversal. Every Brain keeps its own fresh list.
     */
    public static List<LivingEntity> nearby(ServerLevel level, LivingEntity observer, AABB bounds,
                                          Predicate<? super LivingEntity> original, int lastSize) {
        LiveSort s = LOCAL.get();
        if (SENSE_OFF || s == null || !s.enabled() || s.inside || s.server != level.getServer()
                || level.getClass() != ServerLevel.class)
            return level.getEntitiesOfClass(LivingEntity.class, bounds, original);
        var filter = s.sense.filter(level, observer, original);
        if (filter == original || lastSize < 16 || lastSize > Prediction.LIMIT)
            return level.getEntitiesOfClass(LivingEntity.class, bounds, filter);
        var result = new ArrayList<LivingEntity>(lastSize);
        level.getEntities(EntityTypeTest.forClass(LivingEntity.class), bounds, filter, result);
        s.sizedQueries++;
        if (result.size() != lastSize) s.changedSizes++;
        return result;
    }

    /** Only the active, owner-thread session can narrow the ArmorStand call site. */
    public static boolean cartIndex(net.minecraft.world.level.Level level) {
        if (!(level instanceof ServerLevel world)) return false;
        LiveSort s = LOCAL.get();
        if (s == null || !s.enabled() || s.server != world.getServer()) return false;
        s.cartQueries++;
        return true;
    }

    static dev.paralleltick.core.profile.TickAnalysis.Orders orders() {
        LiveSort s = LOCAL.get();
        return s == null || !s.reason.equals("verified") ? null :
                new dev.paralleltick.core.profile.TickAnalysis.Orders(s.submitted, s.parallel, s.invalid, s.late, s.failures);
    }

    public static String stats() {
        LiveSort s = LOCAL.get();
        if (s == null) return "live=false reason=inactive";
        return "live=" + s.enabled() + " reason=" + (s.suspended ? "fault" : s.reason)
                + " applied=" + s.applied + " submitted=" + s.submitted + " fallback=" + s.fallback
                + " rejected=" + s.rejected + " throttled=" + s.dropped + " bypass=" + s.bypass
                + " faults=" + (s.failures + (s.pool == null ? 0 : s.pool.failures()))
                + " backgroundLanes=" + backgroundLanes(s.server)
                + " workerLimit=" + (s.pool == null ? 0 : s.workers.size())
                + " orderThreads=" + (s.pool == null ? 0 : s.pool.activeWorkers())
                + " reused=" + s.reused + " direct=" + s.direct + " parallelUsed=" + s.parallel
                + " directRepairs=" + s.work.repairs() + " parallelRepairs=" + s.parallelRepairs
                + " fullChanges=" + s.fullChanges + " localOnly=" + s.localOnly + " smallGroups=" + s.smallGroups
                + " batches=" + s.batches + " late=" + s.late + " invalid=" + s.invalid
                + " sharedFrames=" + s.sharedFrames + " netherOrders=" + s.netherOrders
                + " partitionRanks=" + s.work.partitions() + " cartQueries=" + s.cartQueries + s.sense.stats() + s.sections.stats()
                + " brainBuilds=" + s.brainBuilds + " brainHits=" + s.brainHits
                + " sizedQueries=" + s.sizedQueries + " changedSizes=" + s.changedSizes + " stalePauses=" + s.stalePauses
                + " cooldowns=" + s.cooldowns + " maxContributors=" + s.maxContributors
                + " completed=" + (s.pool == null ? 0 : s.pool.completed())
                + " " + s.feedback() + " " + s.costs.stats()
                + " " + s.budget.stats()
                + " policy=" + (!s.enabled() ? "off" : s.pool == null ? "serial" : "adaptive");
    }

    public static boolean apply(ServerLevel level, LivingEntity observer, List<LivingEntity> candidates) {
        LiveSort s = LOCAL.get();
        if (s == null || !s.enabled() || s.inside || level.getServer() != s.server) return false;
        Class<?> observerType = observer.getClass();
        boolean nether = observerType == Piglin.class || observerType == PiglinBrute.class;
        if ((!nether && observerType != Villager.class) || observer.level() != level || observer.isRemoved()
                || candidates.getClass() != ArrayList.class || candidates.size() < MIN
                || candidates.size() > Prediction.LIMIT) {
            s.bypass++;
            return false;
        }
        s.inside = true;
        Workload window = s.workload;
        boolean timing = window != null && window.recording();
        long started = timing ? System.nanoTime() : 0;
        try {
            if (!s.prepare(level, observer, (ArrayList<LivingEntity>) candidates)) {
                s.fallback++;
                return false;
            }
        } catch (RuntimeException | LinkageError unexpected) {
            // Nothing has been written yet. Only the original comparator can touch this list now.
            s.failures++;
            s.suspended = true;
            s.finishWave();
            if (s.pool != null) s.pool.close();
            com.mojang.logging.LogUtils.getLogger().warn("Suspended ParallelTick ordering for this session", unexpected);
            s.fallback++;
            Arrays.fill(s.scratch, null);
            return false;
        } finally {
            if (timing) window.prepared(System.nanoTime() - started);
            s.inside = false;
        }
        for (int i = 0; i < candidates.size(); ++i) {
            candidates.set(i, s.scratch[i]);
            s.scratch[i] = null;
        }
        if (nether) s.netherOrders++;
        s.applied++;
        return true;
    }

    private void finishWave() {
        if (frame != null) {
            frame.cancel();
            frame = null;
            policyWaves++;
            policyFullUsed += fullUsed;
            int interval = active.valuableCadence(count, fullUsed);
            if (interval != 0) budget.valuedOrder(lastTick, interval);
            switch (active.finish(lastTick, count, fullUsed, invalidInWave)) {
                case STALE -> { cooldowns++; policyBackoff++; stalePauses++; }
                case BACKOFF -> { cooldowns++; policyBackoff++; }
                case RESUME -> policyResume++;
                case CONTINUE -> { }
            }
            active = null;
            timeTrigger = false;
        }
        for (int i = 0; i < count; ++i) {
            targets[i].job = null;
            targets[i] = null;
            jobs[i] = null;
        }
        count = fullUsed = distinct = invalidInWave = 0;
    }

    // Keep the long candidate loops separate from scheduling and feedback.
    // The exact-class check at entry excludes modded list implementations.
    private boolean readDistances(LivingEntity observer, ArrayList<LivingEntity> list, int n) {
        double[] current = keys;
        for (int i = 0; i < n; ++i) {
            LivingEntity candidate = list.get(i);
            Class<?> type = candidate.getClass();
            if (type != ArmorStand.class && type != Villager.class && type != ServerPlayer.class
                    && type != Cat.class && type != IronGolem.class && type != Zombie.class
                    && type != Piglin.class && type != PiglinBrute.class) return false;
            current[i] = observer.distanceToSqr(candidate);
        }
        return true;
    }

    private void gather(ArrayList<LivingEntity> list, Prediction order, int n) {
        for (int i = 0; i < n; i++) scratch[i] = list.get(order.index(i));
    }

    private boolean prepare(ServerLevel level, LivingEntity observer, ArrayList<LivingEntity> list) {
        int now = server.getTickCount();
        if (now != lastTick) {
            if (frame != null) finishWave();
            learned = null;
            if (pool != null && pool.failures() != 0) throw new IllegalStateException("Prediction worker failed");
            lastTick = now;
            attempted = false;
        }
        int id = observer.getId(), n = list.size();
        Slot slot = slots.get(id);
        if (slot == null || !slot.observer.refersTo(observer) || !slot.level.refersTo(level)
                || Integer.compareUnsigned(now - slot.seen, 200) > 0) {
            if (slot == null && slots.size() >= MAX_OBSERVERS) slots.remove(slots.keySet().iterator().next());
            slot = new Slot(level, observer);
            slots.put(id, slot);
        }
        int interval = now - slot.seen;
        slot.seen = now;
        boolean sample = costs.call();
        long start = sample ? System.nanoTime() : 0;
        if (!readDistances(observer, list, n)) {
            slot.lastSortExpensive = false;
            slot.layout = null;
            slot.order = null;
            return false;
        }
        if (sample) {
            long next = System.nanoTime();
            costs.keys(next-start);
            start = next;
        }
        boolean dense = pool != null && n >= MIN_PARALLEL;
        Prediction order = slot.order;
        PredictionPool.Job job = slot.job;
        slot.job = null;
        boolean reuse = order != null && order.validFor(keys,n);
        if (sample) costs.validation(System.nanoTime()-start);
        if (reuse) {
            slot.lastSortExpensive = false;
            if (job != null) job.abandon();
            reused++;
        } else {
            if (order != null) rejected++;
            boolean comparable = order != null && order.size() == n;
            if (dense && comparable && !attempted) {
                // A failed hint need not be expensive. Only predict peers after
                // observing full sorts at the same size and a matching tick cadence.
                if (slot.lastSortExpensive && (interval == 1 || interval == 20)) {
                    launch(level, observer, list, now, interval);
                } else {
                    localOnly++;
                }
            }
            boolean staleLayout = false;
            boolean repaired;
            order = job == null ? null : job.poll();
            if (n < 384 && count >= 14 && job != null && job == jobs[0]
                    && active != null && !job.missing()) {
                active.firstResult(order != null);
            }
            if (sample) start = System.nanoTime();
            boolean adopt = order != null && order.validFor(keys,n);
            if (sample && order != null) costs.validation(System.nanoTime()-start);
            if (adopt) {
                if (measuredWave) costs.adopted(job.elapsedNs());
                parallel++;
                repaired = job.repaired();
                if (repaired) parallelRepairs++;
                if (!repaired) fullUsed++;
                recordWorker(job.workerId());
            } else {
                if (job != null) {
                    job.abandon();
                    if (order == null) late++;
                    else { invalid++; invalidInWave++; }
                    // Relearn when a peer left the group, even if no permutation
                    // could be produced. Never retain live candidate references.
                    staleLayout = order != null || job.missing();
                }
                long before = work.repairs();
                if (sample || timeTrigger) start = System.nanoTime();
                order = slot.lastSortExpensive ? work.rankAfterFull(keys, n, slot.order)
                        : work.rank(keys, n, slot.order);
                if (sample || timeTrigger) {
                    long end = System.nanoTime();
                    long elapsed = end - start;
                    if (sample) costs.rank(elapsed, job != null);
                    if (timeTrigger) {
                        timeTrigger = false;
                        policySamples++;
                        policyRankNs += elapsed;
                        policyDispatchNs += dispatchTime;
                        // A cheap local repair is not representative of full sorting cost.
                        if (batches > 1 && work.repairs() == before) active.timing(dispatchTime, elapsed);
                    }
                    start = end;
                }
                repaired = work.repairs() != before;
                if (!order.validFor(keys, n)) throw new IllegalStateException("Invalid local permutation");
                if (sample) costs.validation(System.nanoTime()-start);
                direct++;
            }
            // First sightings and size changes cannot tell us the cost of
            // reordering a stable population. Do not allocate ID arrays for them.
            slot.lastSortExpensive = comparable && !repaired;
            if (slot.lastSortExpensive) {
                fullChanges++;
                if (workload != null) workload.fullReorder(level, n, interval);
                if (dense && (staleLayout || slot.layout == null || slot.layout.size() != n)) {
                    remember(slot, list);
                }
            } else if (staleLayout) {
                slot.layout = null;
            }
            slot.order = order;
        }
        gather(list, order, n);
        return true;
    }

    private void remember(Slot slot, List<LivingEntity> list) {
        for (int i = 0; i < list.size(); i++) ids[i] = list.get(i).getId();
        learned = PredictionPool.Layout.remember(slot.observerId, ids, list.size(), learned);
        slot.layout = learned;
    }

    private void recordWorker(long id) {
        for (int i = 0; i < distinct; i++) if (contributors[i] == id) return;
        if (distinct < contributors.length) contributors[distinct++] = id;
        maxContributors = Math.max(maxContributors, distinct);
    }

    private void launch(ServerLevel level, LivingEntity observer, List<LivingEntity> list, int now, int interval) {
        var bucket = policies.computeIfAbsent(level, ignored -> new DispatchPolicy()).group(list.size(), interval);
        int limit = bucket.allowance(now);
        if (limit == 0) {
            if (bucket.firstSkip(now)) policySkip++;
            return;
        }
        // A cooling bucket must not consume other dimensions' opportunity.
        attempted = true;
        boolean measure = bucket.sampleNext();
        int eligible = 0;
        long begin = measure ? System.nanoTime() : 0;
        int idle = workers.availableBackground();
        if (!budget.ready(idle, RenderBudget.shouldYield(server))) {
            dropped++;
            return;
        }
        // Only include observers with demonstrated work at this cadence.
        // The current observer was marked seen this tick and is excluded.
        for (Slot peer : slots.values()) {
            int age = now - peer.seen;
            if (age != interval || !peer.lastSortExpensive || !peer.level.refersTo(level)
                    || peer.layout == null || peer.layout.size() != list.size()) continue;
            LivingEntity entity = peer.observer.get();
            if (entity == null || entity.isRemoved() || entity.level() != level) continue;
            targets[eligible++] = peer;
        }
        if (eligible < MIN_PEERS) {
            smallGroups++;
            Arrays.fill(targets, 0, eligible, null);
            return;
        }
        boolean sample = costs.sampleWave();
        long start = sample ? System.nanoTime() : 0;
        var data = new PredictionPool.Frame(list.size()+1, targets[0].layout);
        data.add(observer.getId(),observer.getX(),observer.getY(),observer.getZ());
        for (int i = 0; i < list.size(); i++) {
            LivingEntity e = list.get(i);
            data.add(e.getId(),e.getX(),e.getY(),e.getZ());
        }
        // Do not enqueue peers in an unrelated cluster with the same list size.
        int kept = 0;
        for (int i = 0; i < eligible && kept < limit; i++) {
            Slot peer = targets[i];
            LivingEntity e = peer.observer.get();
            if (e == null || !data.contains(e.getId())) continue;
            targets[kept] = peer;
            kept++;
        }
        // Access order predicts the next calls. Only cut after identity checks,
        // so another group with equal width cannot consume our lead-in.
        int local = list.size() < 384 ? bucket.prefix(kept) : 0;
        count = kept - local;
        for (int i = 0; i < count; i++) {
            Slot peer = targets[i + local];
            targets[i] = peer;
            jobs[i] = new PredictionPool.Job(peer.observerId, peer.layout, peer.order);
        }
        Arrays.fill(targets, count, eligible, null);
        if (count < MIN_PEERS) {
            smallGroups++;
            finishWave();
            return;
        }
        if (sample) data.sampleTo(costs.sink());
        long built = sample ? System.nanoTime() : 0;
        int lanes = budget.orderLanes(now, idle, list.size(), count, bucket.cautious());
        if (lanes == 0 || !pool.submit(data, jobs, count, lanes)) {
            dropped++;
            finishWave();
            return;
        }
        long submittedAt = sample || measure ? System.nanoTime() : 0;
        costs.submitted(built-start, sample ? submittedAt-built : 0);
        timeTrigger = measure;
        if (measure) dispatchTime = submittedAt-begin;
        localLeads += local;
        bucket.submitted();
        budget.ordered(now, lanes);
        active = bucket;
        if (bucket.probing()) policyProbe++;
        measuredWave = sample;
        frame = data;
        for (int i = 0; i < count; i++) targets[i].job = jobs[i];
        if (data.sharedIds()) sharedFrames++;
        batches++;
        submitted += count;
    }
}
