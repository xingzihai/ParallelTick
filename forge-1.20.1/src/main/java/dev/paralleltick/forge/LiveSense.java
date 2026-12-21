package dev.paralleltick.forge;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.npc.Villager;

import java.util.function.Predicate;

/**
 * Share only the successful health check across nearest-living sensors in one tick.
 * Exact vanilla classes below use !isRemoved() && getHealth() > 0. Every vanilla
 * health write notifies LivingEntity.onSyncedDataUpdated, including assignValues.
 * No entity lists, distances or negative answers survive an individual query.
 */
public final class LiveSense {
    public interface Mark {
        Object paralleltick$positive();
        void paralleltick$accept(Object token);
    }

    // Never points to the server, world, observer or another entity.
    public static final Object EMPTY = new Object();
    private Object token;
    private int tick;
    private long queries, hits, reads, other;

    Predicate<? super LivingEntity> filter(ServerLevel level, LivingEntity observer,
                                          Predicate<? super LivingEntity> original) {
        Class<?> owner = observer.getClass();
        if ((owner != Villager.class && owner != Piglin.class && owner != PiglinBrute.class)
                || observer.level() != level || observer.isRemoved()) return original;
        int now = level.getServer().getTickCount();
        if (now != tick || token == null) {
            token = new Object();
            tick = now;
        }
        Object current = token;
        queries++;
        return candidate -> {
            if (candidate == observer) return false;
            Class<?> type = candidate.getClass();
            if ((type != ArmorStand.class && type != Villager.class && type != Piglin.class
                    && type != PiglinBrute.class) || candidate.level() != level
                    || !(candidate instanceof Mark mark)) {
                other++;
                return original.test(candidate);
            }
            Object previous = mark.paralleltick$positive();
            if (previous == current && !candidate.isRemoved()) {
                hits++;
                return true;
            }
            reads++;
            boolean alive = original.test(candidate);
            // Null means we have never seen a sync notification for this instance.
            // In particular an absent invalidation hook must never allow reuse.
            if (alive && previous != null) mark.paralleltick$accept(current);
            return alive;
        };
    }

    String stats() {
        return " senseQueries=" + queries + " senseHits=" + hits
                + " senseReads=" + reads + " senseOther=" + other;
    }
}
