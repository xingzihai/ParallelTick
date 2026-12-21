package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.phys.AABB;

/** Preserve each spatial query, section order and both vanilla Brain writes. */
@Mixin(NearestLivingEntitySensor.class)
abstract class LiveSensorMixin implements LiveSort.Installed {
    // Each Brain owns its sensor. The hint is a number only, never an entity reference.
    @Unique private int paralleltick$lastSize;

    @Redirect(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getEntitiesOfClass(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"),
            require = 1, allow = 1)
    private List<LivingEntity> paralleltick$nearby(ServerLevel level, Class<LivingEntity> type,
            AABB bounds, Predicate<? super LivingEntity> original, ServerLevel caller, LivingEntity observer) {
        if (type != LivingEntity.class || level != caller)
            return level.getEntitiesOfClass(type, bounds, original);
        List<LivingEntity> found = LiveSort.nearby(level, observer, bounds, original, paralleltick$lastSize);
        paralleltick$lastSize = found.size();
        return found;
    }

    @Redirect(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V", remap = false),
            require = 1, allow = 1)
    private void paralleltick$rank(List<LivingEntity> candidates, Comparator<? super LivingEntity> original,
                                   ServerLevel level, LivingEntity observer) {
        if (!LiveSort.apply(level, observer, candidates)) candidates.sort(original);
    }
}
