package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Comparator;
import java.util.List;

/** The query, predicates and both Brain writes execute in the untouched vanilla method. */
@Mixin(NearestLivingEntitySensor.class)
abstract class LiveSensorMixin implements LiveSort.Installed {
    @Redirect(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V", remap = false),
            require = 1, allow = 1)
    private void paralleltick$rank(List<LivingEntity> candidates, Comparator<? super LivingEntity> original,
                                   ServerLevel level, LivingEntity observer) {
        if (!LiveSort.apply(level, observer, candidates)) candidates.sort(original);
    }
}
