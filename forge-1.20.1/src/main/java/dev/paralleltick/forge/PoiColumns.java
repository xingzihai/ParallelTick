package dev.paralleltick.forge;

import dev.paralleltick.forge.mixin.LoadedSections;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.level.ChunkPos;

import java.util.function.Function;
import java.util.stream.Stream;

/** Preserve lazy chunk visitation, all load side effects and the order of matching POIs. */
public final class PoiColumns {
    private PoiColumns() {}

    public static Stream<PoiRecord> scan(PoiManager manager, Stream<ChunkPos> chunks,
            Function<ChunkPos, Stream<PoiRecord>> original) {
        if (manager.getClass() != PoiManager.class || !(manager instanceof LoadedSections sections)
                || !(sections.paralleltick$height() instanceof ServerLevel world)
                || world.getClass() != ServerLevel.class || LiveSort.spatial(world) == null
                || world.getPoiManager() != manager)
            return chunks.flatMap(original);
        // Check at consumption, not at stream creation. No result survives a chunk,
        // including a negative result. Never read game data on another thread.
        return chunks.flatMap(chunk -> {
            PushSections session = LiveSort.spatial(world);
            if (session != null && empty(sections, world, chunk)) {
                session.emptyColumns++;
                return Stream.empty();
            }
            if (session != null) session.originalColumns++;
            return original.apply(chunk);
        });
    }

    private static boolean empty(LoadedSections sections, ServerLevel world, ChunkPos chunk) {
        int end = world.getMaxSection();
        for (int y = world.getMinSection(); y < end; y++) {
            var data = sections.paralleltick$loaded(SectionPos.asLong(chunk.x, y, chunk.z));
            // A loaded but currently record-free PoiSection is still a live section.
            // A null lookup requires getOrLoad. Both keep the original stream.
            if (data == null || data.isPresent()) return false;
        }
        return true;
    }
}
