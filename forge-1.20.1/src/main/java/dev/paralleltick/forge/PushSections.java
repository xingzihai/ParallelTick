package dev.paralleltick.forge;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.function.Predicate;

/** Narrow only the section lookup of a verified server-side vanilla push query. */
public final class PushSections {
    private AABB request;
    long emptyColumns, originalColumns;
    private long direct, vanilla;

    public static List<Entity> query(Level world, Entity self, AABB bounds, Predicate<? super Entity> filter) {
        if (!(world instanceof ServerLevel level) || self == null || self.level() != level
                || self.isRemoved() || self.getBoundingBox() != bounds || !supported(self.getClass()))
            return world.getEntities(self, bounds, filter);
        PushSections session = LiveSort.spatial(level);
        if (session == null || session.request != null) return world.getEntities(self, bounds, filter);
        session.request = bounds;
        try {
            return world.getEntities(self, bounds, filter);
        } finally {
            session.request = null;
        }
    }

    private static boolean supported(Class<?> type) {
        return type == Villager.class || type == Piglin.class || type == PiglinBrute.class
                || type == Cow.class || type == Pig.class || type == Sheep.class;
    }

    /** Consume the request before callbacks. Nested queries cannot inherit the fast path. */
    public static <T extends EntityAccess> void visit(EntitySectionStorage<T> storage, AABB box,
            AbortableIterationConsumer<EntitySection<T>> consumer) {
        PushSections session = LiveSort.pendingSpatial();
        if (session == null || session.request != box || box == null) {
            storage.forEachAccessibleNonEmptySection(box, consumer);
            return;
        }
        session.request = null;
        if (!tryVisit(storage, box, consumer)) {
            session.vanilla++;
            storage.forEachAccessibleNonEmptySection(box, consumer);
        } else session.direct++;
    }

    // Match the asymmetric 1.20.1 margins exactly. The vanilla X loop is signed,
    // then the packed long orders the Z and Y fields as unsigned integers.
    public static <T extends EntityAccess> boolean tryVisit(EntitySectionStorage<T> storage, AABB box,
            AbortableIterationConsumer<EntitySection<T>> consumer) {
        int x0 = SectionPos.posToSectionCoord(box.minX - 2);
        int x1 = SectionPos.posToSectionCoord(box.maxX + 2);
        int y0 = SectionPos.posToSectionCoord(box.minY - 4);
        int y1 = SectionPos.posToSectionCoord(box.maxY);
        int z0 = SectionPos.posToSectionCoord(box.minZ - 2);
        int z1 = SectionPos.posToSectionCoord(box.maxZ + 2);
        if (!shortRange(x0,x1,1_875_000) || !shortRange(y0,y1,524_287)
                || !shortRange(z0,z1,1_875_000)) return false;
        for (int x = x0; x <= x1; x++) {
            for (int iz = z0; iz <= z1; iz++) {
                int z = z0 == -1 && z1 == 0 ? -1 - iz : iz;
                for (int iy = y0; iy <= y1; iy++) {
                    int y = y0 == -1 && y1 == 0 ? -1 - iy : iy;
                    EntitySection<T> section = storage.getSection(SectionPos.asLong(x,y,z));
                    if (section != null && !section.isEmpty() && section.getStatus().isAccessible()
                            && consumer.accept(section).shouldAbort()) return true;
                }
            }
        }
        return true;
    }

    private static boolean shortRange(int lo, int hi, int limit) {
        return lo >= -limit && hi <= limit && lo <= hi && hi - lo <= 1;
    }

    String stats() {
        return " pushDirect=" + direct + " pushWide=" + vanilla + " poiEmpty=" + emptyColumns
                + " poiOriginal=" + originalColumns;
    }
}
