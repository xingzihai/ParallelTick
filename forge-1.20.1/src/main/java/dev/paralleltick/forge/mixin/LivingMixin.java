package dev.paralleltick.forge.mixin;

import dev.paralleltick.core.profile.Timings.Scope;
import dev.paralleltick.forge.ObserverHooks;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
abstract class LivingMixin {
    @Inject(method = "pushEntities()V", at = @At("HEAD"))
    private void paralleltick$begin(CallbackInfo ci) {
        ObserverHooks.enter(Scope.PUSH);
    }

    @Inject(method = "pushEntities()V", at = @At("RETURN"))
    private void paralleltick$end(CallbackInfo ci) {
        ObserverHooks.exit(Scope.PUSH);
    }
}
