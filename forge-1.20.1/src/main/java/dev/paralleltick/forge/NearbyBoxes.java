package dev.paralleltick.forge;

import dev.paralleltick.core.live.SharedWorkers;
import dev.paralleltick.core.collision.OverlapBatch;
import dev.paralleltick.core.collision.OverlapBatch.Box;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import java.util.ArrayList;
import java.util.List;

/**
 * A read-only operation on the ordered result of ONE fresh region query.
 * Does not implement movement, pushing, multipart or arbitrary predicates.
 * Call submit and resolve on the server thread. A missing ticket is allowed.
 * Rows are evaluated against the caller's current region and current queries.
 */
public final class NearbyBoxes implements AutoCloseable {
    public enum Outcome { ACCEPTED, UNAVAILABLE, LATE, STALE }
    public record Result(Outcome outcome, int workers, int bodies, List<List<LivingEntity>> rows) {}

    /** This owner-side object is never captured by a worker. */
    public static final class Prediction {
        private final ServerLevel level;
        private final Box region;
        private final List<LivingEntity> identities;
        private final OverlapBatch.Ticket ticket;

        private Prediction(ServerLevel level, Box region, List<LivingEntity> identities,
                           OverlapBatch.Ticket ticket) {
            this.level = level;
            this.region = region;
            this.identities = List.copyOf(identities);
            this.ticket = ticket;
        }

        public boolean ready() { return ticket.ready(); }
        public int reusedBodies() { return ticket.reusedBodies(); }
    }

    private final OverlapBatch batch;

    public NearbyBoxes(int workers) { batch = new OverlapBatch(workers); }

    public NearbyBoxes(SharedWorkers workers) { batch = new OverlapBatch(workers, 2); }

    private static int tick(ServerLevel level) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Not the server thread");
        return level.getServer().getTickCount();
    }

    private static Box copy(AABB a) {
        return new Box(a.minX, a.minY, a.minZ, a.maxX, a.maxY, a.maxZ);
    }

    private static Box[] bounds(List<? extends LivingEntity> entities) {
        Box[] out = new Box[entities.size()];
        int i = 0;
        for (LivingEntity e : entities) out[i++] = copy(e.getBoundingBox());
        return out;
    }

    private static Box[] queries(List<AABB> queries) {
        Box[] out = new Box[queries.size()];
        int i = 0;
        for (AABB q : queries) out[i++] = copy(q);
        return out;
    }

    private static boolean supported(int bodies, int queries) {
        return bodies > 0 && bodies <= OverlapBatch.MAX_BODIES
                && queries > 0 && queries <= OverlapBatch.MAX_QUERIES;
    }

    public Prediction submit(ServerLevel level, AABB region, List<AABB> queries) {
        tick(level);
        return submit(level, region, queries, level.getEntitiesOfClass(LivingEntity.class, region), Integer.MAX_VALUE);
    }

    Prediction submit(ServerLevel level, AABB region, List<AABB> queries, List<LivingEntity> bodies, int lanes) {
        int now = tick(level);
        if (!supported(bodies.size(), queries.size())) return null;
        try {
            Box area = copy(region);
            var t = batch.submitIndexed(bounds(bodies), queries(queries), now, lanes);
            return t == null ? null : new Prediction(level, area, bodies, t);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean identical(List<LivingEntity> before, List<LivingEntity> current) {
        if (before.size() != current.size()) return false;
        for (int i = 0; i < before.size(); i++) if (before.get(i) != current.get(i)) return false;
        return true;
    }

    public void discard(Prediction prediction) {
        if (prediction != null) batch.discard(prediction.ticket);
    }

    public Result resolve(Prediction prediction, ServerLevel level, AABB region, List<AABB> queries) {
        int now = tick(level);
        List<LivingEntity> bodies = level.getEntitiesOfClass(LivingEntity.class, region);
        OverlapBatch.Hits hits = null;
        Outcome outcome = Outcome.UNAVAILABLE;
        if (prediction != null) {
            outcome = prediction.ready() ? Outcome.STALE : Outcome.LATE;
            try {
                if (outcome != Outcome.LATE && prediction.level == level
                        && supported(bodies.size(), queries.size())
                        && prediction.region.equals(copy(region)) && identical(prediction.identities, bodies)) {
                    hits = batch.take(prediction.ticket, bounds(bodies), queries(queries), now);
                    if (hits != null) outcome = Outcome.ACCEPTED;
                }
            } catch (IllegalArgumentException invalid) {
                // Non-finite geometry cannot be used for speculation.
            } finally {
                discard(prediction);
            }
        }
        return rows(outcome, hits, bodies, queries);
    }

    static Result direct(ServerLevel level, List<LivingEntity> bodies, List<AABB> queries) {
        tick(level);
        return rows(Outcome.UNAVAILABLE, null, bodies, queries);
    }

    private static Result rows(Outcome outcome, OverlapBatch.Hits hits, List<LivingEntity> bodies, List<AABB> queries) {
        ArrayList<List<LivingEntity>> rows = new ArrayList<>(queries.size());
        int i = 0;
        for (AABB q : queries) {
            List<LivingEntity> row = new ArrayList<>();
            if (hits == null) {
                for (LivingEntity entity : bodies) if (q.intersects(entity.getBoundingBox())) row.add(entity);
            } else {
                for (int j = hits.next(i, 0); j >= 0; j = hits.next(i, j + 1)) row.add(bodies.get(j));
            }
            rows.add(List.copyOf(row));
            i++;
        }
        return new Result(outcome, hits == null ? 0 : hits.contributors(), bodies.size(), List.copyOf(rows));
    }

    @Override public void close() { batch.close(); }
}
