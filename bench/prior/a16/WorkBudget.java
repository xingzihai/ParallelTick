package dev.paralleltick.core.live;

/**
 * One owner per logical server. Only charges successful submissions.
 * All decisions concern speculation, never the number or order of live updates.
 * No world references, clocks, atomics or per-wave allocation.
 */
public final class WorkBudget {
    public enum Survey { BOXES, ROUTES }
    public static final int DIRECT = -1;

    private final int workers;
    private final int[] misses = new int[Survey.values().length];
    private int tick, spent;
    private int valuableAt, cadence;
    private long orders, boxes, routes, lanes, light, pressure, yields, limited;
    private long reserved, discarded, backoff, probes, scaled, cautiousWaves;

    public WorkBudget(int workers) {
        if (workers < 0 || workers > 16) throw new IllegalArgumentException("Worker count");
        this.workers = workers;
    }

    // Checked before capturing a diagnostic snapshot or enumerating order peers.
    public boolean ready(int idle, boolean renderPressure) {
        if (renderPressure) {
            yields++;
            return false;
        }
        if (idle <= 0 || workers == 0) {
            pressure++;
            return false;
        }
        return true;
    }

    // Each worker gets one launch per tick, plus ONE extra launch for the
    // whole pool so an explicit diagnostic and a live wave can both progress
    // on a single-worker server. Physical capacity is still bounded by idle.
    private int allowance(int now, int idle, int wanted, boolean diagnostic) {
        int used = tick == now ? spent : 0;
        int limit = Math.min(Math.min(idle, workers), workers + 1 - used);
        if (limit < 1) {
            pressure++;
            return 0;
        }
        if (diagnostic && used == 0 && limit > 1 && wanted >= limit && cadence != 0
                && now != valuableAt && Integer.compareUnsigned(now - valuableAt, 2 * cadence) <= 0
                && (now - valuableAt) % cadence == 0) {
            // Leave a lane for live work at its observed cadence, for at most two periods.
            limit--;
            reserved++;
        }
        if (limit < wanted) limited++;
        return Math.min(wanted, limit);
    }

    public int orderLanes(int now, int idle, int width, int peers, boolean cautious) {
        if (width < 128 || width > 512 || peers < 8 || peers > 64) return 0;
        // Amortize launch cost over at least 2/3/4 peers as list width decreases.
        int perLane = width >= 384 ? 2 : width >= 256 ? 3 : 4;
        int wanted = Math.min(workers, Math.max(2, peers / perLane));
        if (wanted < workers) scaled++;
        if (cautious && wanted > 2) {
            cautiousWaves++;
            wanted = 2;
        }
        return allowance(now, idle, wanted, false);
    }

    public int boxLanes(int now, int idle, int bodies, int queries) {
        if (bodies <= 0 || bodies > 4096 || queries <= 0 || queries > 512) return 0;
        // Alpha 12/13: a direct 192 by 64 scan beat both background variants.
        if (bodies * queries <= 12_288 && workers != 0) {
            light++;
            return DIRECT;
        }
        // One lane owns a whole 64-bit mask word.
        return surveyLanes(Survey.BOXES, now, idle, bodies > 64 && bodies * queries >= 8192);
    }

    public int routeLanes(int now, int idle, int targets) {
        if (targets < 2 || targets > 8) return 0;
        return surveyLanes(Survey.ROUTES, now, idle, targets >= 4);
    }

    private int surveyLanes(Survey type, int now, int idle, boolean large) {
        int wanted = Math.min(workers, large ? 2 : 1);
        if (misses[type.ordinal()] >= 2) wanted = 1;
        return allowance(now, idle, wanted, true);
    }

    private void charge(int now, int count) {
        if (tick != now) {
            tick = now;
            spent = 0;
        }
        if (count <= 0 || count > workers || spent + count > workers + 1)
            throw new IllegalArgumentException("Unbudgeted submission");
        spent += count;
        lanes += count;
    }

    public void ordered(int now, int count) {
        charge(now, count);
        orders++;
    }

    /** Called at settlement, with the tick of submission and the bucket's cost verdict. */
    public void valuedOrder(int submittedAt, int interval) {
        if (interval != 1 && interval != 20) throw new IllegalArgumentException("Cadence");
        valuableAt = submittedAt;
        cadence = interval;
    }

    public void surveyed(Survey type, int now, int count) {
        charge(now, count);
        if (misses[type.ordinal()] >= 2) probes++;
        if (type == Survey.BOXES) boxes++;
        else routes++;
    }

    // Feedback is the actual acceptance of a verified diagnostic. A verified
    // unreachable route is useful too. Never infer saved CPU from this signal.
    public void resolved(Survey type, boolean accepted) {
        int index = type.ordinal();
        if (accepted) misses[index] = 0;
        else {
            discarded++;
            if (misses[index] < 2 && ++misses[index] == 2) backoff++;
        }
    }

    public String stats() {
        return "budgetOrder=" + orders + " budgetBoxes=" + boxes + " budgetRoutes=" + routes
                + " budgetLanes=" + lanes + " budgetLight=" + light + " budgetPressure=" + pressure
                + " budgetYield=" + yields + " budgetLimit=" + limited + " budgetReserve=" + reserved
                + " budgetScale=" + scaled + " budgetCaution=" + cautiousWaves
                + " budgetDiscard=" + discarded + " budgetBackoff=" + backoff + " budgetProbe=" + probes;
    }
}
