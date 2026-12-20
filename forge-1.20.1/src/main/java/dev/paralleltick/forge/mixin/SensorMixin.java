package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.ObserverHooks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import java.util.List;

/** Observe the same list on both sides of the unmodified vanilla call. */
@Mixin(NearestLivingEntitySensor.class)
abstract class SensorMixin {
    @Inject(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V", remap = false),
            locals = LocalCapture.CAPTURE_FAILSOFT)
    private void paralleltick$before(ServerLevel level, LivingEntity observer, CallbackInfo ci,
                                     AABB box, List<LivingEntity> list) {
        ObserverHooks.before(level, observer, list);
    }

    @Inject(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V",
                     shift = At.Shift.AFTER, remap = false),
            locals = LocalCapture.CAPTURE_FAILSOFT)
    private void paralleltick$after(ServerLevel level, LivingEntity observer, CallbackInfo ci,
                                    AABB box, List<LivingEntity> list) {
        ObserverHooks.after(level, observer, list);
    }
}
