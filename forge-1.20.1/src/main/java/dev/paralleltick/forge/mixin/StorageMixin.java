package dev.paralleltick.forge.mixin;

import dev.paralleltick.core.profile.Timings.Scope;
import dev.paralleltick.forge.ObserverHooks;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Installed only with deep profiling. No redirects, cancellation or world access. */
@Mixin(SectionStorage.class)
abstract class StorageMixin {
    @Inject(method = "getOrLoad(J)Ljava/util/Optional;", at = @At("HEAD"))
    private void paralleltick$enterPoiRead(CallbackInfoReturnable<java.util.Optional<?>> ci) {
        ObserverHooks.enter(Scope.POI_READ);
    }

    @Inject(method = "getOrLoad(J)Ljava/util/Optional;", at = @At("RETURN"))
    private void paralleltick$exitPoiRead(CallbackInfoReturnable<java.util.Optional<?>> ci) {
        ObserverHooks.exit(Scope.POI_READ);
    }
}
