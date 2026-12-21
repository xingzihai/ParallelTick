package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.PoiColumns;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.function.Function;
import java.util.stream.Stream;

@Mixin(PoiManager.class)
abstract class LivePoiMixin {
    @Redirect(method = "getInSquare(Ljava/util/function/Predicate;Lnet/minecraft/core/BlockPos;ILnet/minecraft/world/entity/ai/village/poi/PoiManager$Occupancy;)Ljava/util/stream/Stream;",
            at = @At(value = "INVOKE",
                    target = "Ljava/util/stream/Stream;flatMap(Ljava/util/function/Function;)Ljava/util/stream/Stream;",
                    remap = false), require = 1, allow = 1)
    private Stream<PoiRecord> paralleltick$columns(Stream<ChunkPos> chunks,
            Function<ChunkPos, Stream<PoiRecord>> original) {
        return PoiColumns.scan((PoiManager) (Object) this, chunks, original);
    }
}
