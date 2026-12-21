package dev.paralleltick.forge.mixin;

import dev.paralleltick.core.profile.Timings.Scope;
import dev.paralleltick.forge.ObserverHooks;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Installed only with deep profiling. No redirects, cancellation or world access. */
@Mixin(Entity.class)
abstract class MotionMixin {
    @Inject(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"))
    private void paralleltick$enterMove(CallbackInfo ci) {
        ObserverHooks.enter(Scope.MOVE);
    }

    @Inject(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", at = @At("RETURN"))
    private void paralleltick$exitMove(CallbackInfo ci) {
        ObserverHooks.exit(Scope.MOVE);
    }

    @Inject(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;", at = @At("HEAD"))
    private void paralleltick$enterCollide(CallbackInfoReturnable<net.minecraft.world.phys.Vec3> ci) {
        ObserverHooks.enter(Scope.COLLIDE);
    }

    @Inject(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;", at = @At("RETURN"))
    private void paralleltick$exitCollide(CallbackInfoReturnable<net.minecraft.world.phys.Vec3> ci) {
        ObserverHooks.exit(Scope.COLLIDE);
    }
}
