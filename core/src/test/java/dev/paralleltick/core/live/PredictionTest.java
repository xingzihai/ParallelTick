package dev.paralleltick.core.live;

import dev.paralleltick.core.compat.*;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;

public final class PredictionTest {
    private static void check(boolean b) { if (!b) throw new AssertionError("Prediction invariant"); }

    private static Integer[] reference(double[] keys) {
        Integer[] order = new Integer[keys.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingDouble(i -> keys[i]));
        return order;
    }
    private static void equal(Prediction order, double[] current) {
        Integer[] ref = reference(current);
        boolean matches = true;
        for (int i = 0; i < ref.length; i++) matches &= order.index(i) == ref[i];
        check(matches == order.validFor(current, current.length));
    }
    private static double[] decode(int value) {
        double[] keys = new double[5];
        for (int i = 0; i < keys.length; i++, value /= 3) keys[i] = value % 3;
        return keys;
    }
    private static PredictionPool.Frame frame(int[] ids) {
        var snapshot = new PredictionPool.Frame(ids.length+1);
        snapshot.add(-1,0,0,0);
        for (int i=0;i<ids.length;i++) snapshot.add(ids[i],i,0,0);
        return snapshot;
    }

    private static void incremental() {
        var work = new Prediction.Workspace();
        for (int a = 0; a < 243; a++) {
            double[] initial = decode(a);
            Prediction hint = work.rank(initial,5);
            for (int b = 0; b < 243; b++) {
                double[] current = decode(b);
                Prediction repaired = work.rank(current,5,hint);
                equal(repaired,current);
                check(repaired.validFor(current,5) && hint.validFor(initial,5));
            }
        }
        Random r = new Random(8301201L);
        for (int n = 2; n <= 512; n++) {
            double[] initial = new double[n], changed = new double[n];
            for (int i=0;i<n;i++) { initial[i] = i; changed[i] = n-i; }
            Prediction hint = work.rank(initial,n);
            long repairs = work.repairs();
            Prediction reversed = work.rank(changed,n,hint);
            if (n > 5) check(work.repairs()==repairs);
            check(reversed.validFor(changed,n));
            for (int i=0;i<n;i++) changed[i] = switch (r.nextInt(11)) {
                case 0 -> Double.NaN;
                case 1 -> Double.NEGATIVE_INFINITY;
                case 2 -> -0.0;
                case 3 -> Double.POSITIVE_INFINITY;
                default -> (double) r.nextInt(7);
            };
            var next = work.rank(changed,n,reversed);
            check(next.validFor(changed,n) && hint.validFor(initial,n));
            equal(next,changed);
            if (n>2) check(work.rank(changed,n-1,hint).validFor(changed,n-1));
            double[] same = new double[n];
            var ties = work.rank(same,n,next);
            for (int i=0;i<n;i++) check(ties.index(i)==i);
        }
        System.out.println("PT_INCREMENTAL exhaustive=59049 sizes=511 reverse=true ties=true repairs="+work.repairs());
    }

    private static void repairBudget() {
        var work = new Prediction.Workspace();
        var random = new Random(20261221);
        int samples = 0;
        for (int n : new int[]{9, 10, 15, 16, 31, 64, 128, 256, 479, 512}) {
            double[] initial = new double[n];
            for (int i = 0; i < n; i++) initial[i] = i;
            Prediction hint = work.rank(initial, n);
            for (int k = 0; k < 96; k++) {
                double[] keys = initial.clone();
                if (k < 3) {
                    // Lehmer-style successive insertion: exactly 2n-1, 2n, 2n+1 shifts.
                    int left = 2 * n + k - 1;
                    var indices = new java.util.ArrayList<Integer>();
                    for (int i = n - 1; i >= 0; i--) {
                        int crossed = Math.min(left, indices.size());
                        indices.add(crossed, i);
                        left -= crossed;
                    }
                    for (int rank = 0; rank < n; rank++) keys[indices.get(rank)] = rank;
                } else {
                    for (int j = 0; j < k % 12 + 1; ++j) keys[random.nextInt(n)] = random.nextInt(n);
                }
                int inversions = 0;
                for (int i = 1; i < n; i++) for (int j = 0; j < i; j++)
                    if (Double.compare(keys[j],keys[i]) > 0) inversions++;
                if (k < 3) check(inversions == 2 * n + k - 1);
                long before = work.repairs();
                Prediction order = work.rank(keys, n, hint);
                check((work.repairs() != before) == (inversions <= 2*n));
                check(order.validFor(keys, n) && hint.validFor(initial, n));
                equal(order, keys);
                samples++;
            }
        }
        System.out.println("PT_BUDGET cases=" + samples + " exactCutoff=true");
    }

    private static void mergeRuns() {
        var random = new Random(0x1a4L);
        var work = new Prediction.Workspace();
        int samples = 0;
        for (int n = 2; n <= Prediction.LIMIT; n++) {
            for (int shape = 0; shape < 12; ++shape) {
                double[] keys = new double[n];
                for (int i = 0; i < n; i++) {
                    keys[i] = switch (shape) {
                        case 0 -> i / 9;
                        case 1 -> (n - i) / 7;
                        case 2 -> (i / 8) % 2;
                        case 3 -> (i & 1) == 0 ? -0.0 : +0.0;
                        case 4 -> (i % 7 == 0) ? Double.NaN : (double) (i % 5);
                        case 5 -> (i > n / 2 ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY);
                        case 6 -> Math.abs(n / 2 - i);
                        default -> Double.longBitsToDouble(random.nextLong());
                    };
                }
                var actual = work.rank(keys, n);
                check(actual.size() == n && actual.validFor(keys, n));
                equal(actual, keys);
                samples++;
            }
        }
        System.out.println("PT_RUNS cases=" + samples + " lengths=511 run=8");
    }

    private static void sampling() throws Exception {
        var off = new SortCosts(false);
        var on = new SortCosts(true);
        boolean[] positions = new boolean[512];
        for (int i = 0; i < 127*512; i++) {
            check(!off.call() && !off.sampleWave());
            off.submitted(6,8);
            check(on.sampleWave() == (i%17==0));
            on.submitted(6,8);
            if (on.call()) {
                check(!positions[i%512]);
                positions[i%512] = true;
                on.keys(2);
                on.validation(4);
                on.rank(9,true);
            }
        }
        check(off.stats().contains("costSamples=0 waveSamples=0"));
        check(on.stats().contains("costSamples=512 waveSamples=3825 keysNs=1024 verifyNs=2048"));
        check(on.stats().contains("retrySamples=512 retryNs=4608"));
        var sample = new SortCosts(true);
        try (var pool = new PredictionPool(2)) {
            var f = frame(new int[]{4,7});
            f.sampleTo(sample.sink());
            var layout = new PredictionPool.Layout(new int[]{4,7},2);
            var a = new PredictionPool.Job(-1,layout);
            var b = new PredictionPool.Job(-1,layout);
            check(pool.submit(f,new PredictionPool.Job[]{a,b},2));
            long until = System.nanoTime()+2_000_000_000L;
            while (!sample.stats().contains("laneSamples=2 ") && System.nanoTime()-until < 0) Thread.sleep(1);
            check(sample.stats().contains("workSamples=2 "));
            check(a.poll()!=null && b.poll()!=null && a.elapsedNs()>=0 && b.elapsedNs()>=0);
            check(sample.stats().contains("workNs="+(a.elapsedNs()+b.elapsedNs())+" "));
            try { f.sampleTo(null); throw new AssertionError("Sample after sealing"); }
            catch (IllegalStateException expected) { /* publication boundary */ }
        }
        System.out.println("PT_COST_TEST phases=512 lanes=2 disabled=true");
    }

    private static void dispatch() {
        var policy = new DispatchPolicy();
        var medium = policy.group(256, 1);
        medium.firstResult(false);
        check(medium.prefix(31) == 0);
        medium.firstResult(false);
        check(medium.prefix(31) == 1 && medium.prefix(15) == 0);
        for (int i = 0; i < 20; i++) medium.firstResult(false);
        check(medium.prefix(16) == 2 && policy.group(256,20).prefix(31) == 0);
        for (int i = 0; i < 12; i++) medium.firstResult(true);
        check(medium.prefix(16) == 1);
        for (int i = 0; i < 3; i++) medium.finish(i, 16, 0);
        check(medium.prefix(31) == 0);
        medium.firstResult(false);
        medium.firstResult(false);
        check(medium.finish(6,12,10) == DispatchPolicy.Event.RESUME && medium.prefix(31)==0);
        var lane = policy.group(384, 1);
        int tick = Integer.MAX_VALUE-1;
        check(lane == policy.group(511, 1));
        var other = policy.group(384,20);
        for (int i=0; i<130; i++) {
            check(lane.sampleNext()==(i%8==0));
            lane.submitted();
            check(other.sampleNext()==(i%8==0));
            other.submitted();
        }
        check(lane.firstSkip(0) && !lane.firstSkip(0) && lane.firstSkip(1));
        check(other.firstSkip(1) && !other.firstSkip(1));
        for (int i=0; i<2; i++) check(lane.finish(tick++,16,0) == DispatchPolicy.Event.CONTINUE);
        check(lane.finish(tick,16,7) == DispatchPolicy.Event.BACKOFF);
        check(policy.group(384,20).allowance(tick)==64 && policy.group(512,1).allowance(tick)==64);
        check(new DispatchPolicy().group(384,1).allowance(tick)==64);
        for (int delay : new int[]{4,8,16,32,64,64}) {
            check(lane.allowance(tick+delay-1)==0);
            tick+=delay;
            check(lane.allowance(tick)==12 && lane.probing());
            check(lane.finish(tick,12,0)==DispatchPolicy.Event.BACKOFF);
        }
        check(lane.allowance(tick+64)==12);
        check(lane.finish(tick+64,12,6)==DispatchPolicy.Event.RESUME);
        check(lane.allowance(tick+65)==64 && !lane.probing());
        var slow = policy.group(128,20);
        slow.timing(Long.MAX_VALUE, 1);
        for (int i=0; i<3; i++) slow.timing(10_000,500);
        check(slow.finish(0,16,16)==DispatchPolicy.Event.CONTINUE);
        check(slow.finish(20,16,16)==DispatchPolicy.Event.CONTINUE);
        check(slow.finish(40,16,16)==DispatchPolicy.Event.BACKOFF);
        check(slow.allowance(119)==0 && slow.allowance(120)==12);
        check(slow.finish(120,12,12)==DispatchPolicy.Event.RESUME);
        for (int i=0; i<100; i++) {
            slow.timing(400,1000);
            check(slow.finish(140+20*i,16,i%3==2 ? 15 : 0)==DispatchPolicy.Event.CONTINUE);
        }
        var a = new Prediction.Workspace();
        var b = new Prediction.Workspace();
        var random = new Random(6174123);
        int proofs=0, cases=0;
        for (int n=128; n<=512; n++) {
            double[] keys = new double[n];
            short[] raw = new short[n];
            for (int i=0; i<n; i++) { keys[i]=i; raw[i]=(short)i; }
            Prediction hint = Prediction.rank(keys);
            for (int j=0; j<12; j++) {
                for (int i=0; i<n; i++) keys[i] = switch (j) {
                    case 0 -> n-i;
                    case 1 -> i;
                    case 2 -> i%2==0 ? -0.0 : +0.0;
                    case 3 -> i%3==1 ? Double.NaN : 0.0;
                    case 4 -> i + random.nextInt(9);
                    case 5 -> i + random.nextInt(25);
                    default -> random.nextInt(32);
                };
                boolean proved = Prediction.Workspace.exceedsBudget(keys,raw);
                long before = a.repairs();
                var expected = a.rank(keys,n,hint);
                var actual = b.rankAfterFull(keys,n,hint);
                if (proved) {
                    proofs++;
                    check(a.repairs()==before);
                }
                check(actual.validFor(keys,n) && a.repairs()==b.repairs());
                for (int i=0; i<n; i++) check(actual.index(i)==expected.index(i));
                hint = actual;
                for (int i=0; i<n; i++) raw[i]=(short)hint.index(i);
                cases++;
            }
        }
        check(proofs>=385);
        System.out.println("PT_POLICY_TEST cases="+cases+" proofs="+proofs+" wrap=true isolation=true recovery=true");
    }

    public static void main(String[] args) throws Exception {
        SharedFrameTest.run();
        dispatch();
        sampling();
        incremental();
        mergeRuns();
        repairBudget();
        for (int a = 0; a < 243; ++a) {
            Prediction hint = Prediction.rank(decode(a));
            check(hint.validFor(decode(a), 5));
            check(!hint.validFor(decode(a), 4));
            check(!hint.validFor(new double[4], 5));
            for (int b = 0; b < 243; ++b) equal(hint, decode(b));
        }
        Random rnd = new Random(20261220L);
        for (int n = 2; n <= Prediction.LIMIT; n++) {
            double[] keys = new double[n];
            for (int i = 0; i < n; i++) keys[i] = switch (i % 13) {
                case 0 -> Double.NaN;
                case 1 -> -0.0;
                case 2 -> 0.0;
                case 3 -> Double.POSITIVE_INFINITY;
                default -> rnd.nextInt(90);
            };
            Prediction order = Prediction.rank(keys);
            equal(order, keys);
            check(order.validFor(keys, n));
            keys[rnd.nextInt(n)] = -1;
            equal(order, keys);
        }
        Prediction.Workspace work = new Prediction.Workspace();
        for (int n = 2; n <= Prediction.LIMIT; ++n) {
            double[] data = new double[Prediction.LIMIT];
            for (int i = 0; i < n; ++i) data[i] = rnd.nextInt(23);
            Prediction immutable = work.rank(data,n);
            work.rank(data,512);
            equal(immutable,Arrays.copyOf(data,n));
        }
        for (int threads : new int[]{1,2,4,8}) {
            PredictionPool pool = new PredictionPool(threads);
            try (pool) {
                int[] ids = {0, 4096, -4096, 17, -5};
                var layout = new PredictionPool.Layout(ids,5);
                var frame = frame(ids);
                Arrays.fill(ids,11);
                var requests = new PredictionPool.Job[64];
                for (int i = 0; i < requests.length; i++) requests[i] = new PredictionPool.Job(-1,layout);
                Prediction prior = Prediction.rank(new double[]{1,0,2,3,4});
                for (int i=1; i<requests.length; i+=2) requests[i] = new PredictionPool.Job(-1,layout,prior);
                check(frame.contains(-1) && !frame.contains(42));
                var submitted = requests.clone();
                check(pool.submit(frame,requests,requests.length));
                Arrays.fill(requests,null);
                try {
                    frame.add(90,2,4,6);
                    throw new AssertionError("Mutable after publication");
                } catch (IllegalStateException expected) { /* sealed */ }
                long deadline = System.nanoTime() + 4_000_000_000L;
                for (var request : submitted) {
                    while (request.poll() == null && System.nanoTime() < deadline) Thread.sleep(1);
                    check(request.poll()!=null && request.poll().validFor(new double[]{0,1,4,9,16},5));
                    check(request.workerId()!=Thread.currentThread().getId());
                }
                check(submitted[1].repaired() && !submitted[0].repaired());
                check(prior.index(0)==1 && prior.index(1)==0);
                check(pool.activeWorkers() <= threads && pool.failures()==0);
                int[] original = {0,4096,-4096,17,-5};
                var missing = new PredictionPool.Job(-1,new PredictionPool.Layout(new int[]{17,999},2));
                var cancelled = new PredictionPool.Job(-1,layout);
                cancelled.abandon();
                var changed = frame(original);
                check(pool.submit(changed,new PredictionPool.Job[]{missing,cancelled},2));
                deadline = System.nanoTime() + 4_000_000_000L;
                while (!missing.missing() && System.nanoTime() < deadline) Thread.sleep(1);
                check(missing.missing());
                for (int i=0;i<128;i++) {
                    var stale = frame(original);
                    stale.cancel();
                    pool.submit(stale,new PredictionPool.Job[]{cancelled},1);
                }
                check(missing.poll()==null && cancelled.poll()==null);
            }
            int[] five = {0,4096,-4096,17,-5};
            check(!pool.submit(frame(five),new PredictionPool.Job[]{
                    new PredictionPool.Job(-1,new PredictionPool.Layout(five,5))},1));
        }
        GameTarget target = new GameTarget("1.20.1", "forge", 47);
        var env = new GameEnvironment("1.20.1", "forge", "47.4.10",
                Map.of("minecraft", "1.20.1", "forge", "47.4.10", "paralleltick", "1.0.0"));
        var p = CompatibilityPolicy.l4(target, env, List.of());
        check(p.permits(Feature.DISTANCE_REUSE) && !p.permits(Feature.LIVE_ENTITY_UPDATE));
        check(!CompatibilityPolicy.l4(target, env, List.of((e, f) -> CompatibilityRule.Verdict.UNKNOWN))
                .permits(Feature.DISTANCE_REUSE));
        var pack = new java.util.HashMap<>(env.mods());
        pack.put("other", "1.0");
        check(!CompatibilityPolicy.l4(target, new GameEnvironment("1.20.1","forge","47.4.10", pack),
                List.of()).permits(Feature.DISTANCE_REUSE));
        System.out.println("PredictionTest passed (59049 pairs, sizes 2..512, 1/2/4/8 workers)");
    }
}
