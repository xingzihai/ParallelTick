package dev.paralleltick.forge.mixin;

import dev.paralleltick.core.profile.Timings.Scope;
import dev.paralleltick.forge.ObserverHooks;
import net.minecraft.world.entity.ai.Brain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Installed only with deep profiling. No redirects, cancellation or world access. */
@Mixin(Brain.class)
abstract class BrainMixin {
    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("HEAD"))
    private void paralleltick$enterBrain(CallbackInfo ci) {
        ObserverHooks.enter(Scope.BRAIN);
    }

    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("RETURN"))
    private void paralleltick$exitBrain(CallbackInfo ci) {
        ObserverHooks.exit(Scope.BRAIN);
    }

    @Inject(method = "forgetOutdatedMemories()V", at = @At("HEAD"))
    private void paralleltick$enterMemory(CallbackInfo ci) {
        ObserverHooks.enter(Scope.MEMORY);
    }

    @Inject(method = "forgetOutdatedMemories()V", at = @At("RETURN"))
    private void paralleltick$exitMemory(CallbackInfo ci) {
        ObserverHooks.exit(Scope.MEMORY);
    }

    @Inject(method = "tickSensors(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("HEAD"))
    private void paralleltick$enterSensors(CallbackInfo ci) {
        ObserverHooks.enter(Scope.SENSORS);
    }

    @Inject(method = "tickSensors(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("RETURN"))
    private void paralleltick$exitSensors(CallbackInfo ci) {
        ObserverHooks.exit(Scope.SENSORS);
    }

    @Inject(method = "startEachNonRunningBehavior(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("HEAD"))
    private void paralleltick$enterStartTasks(CallbackInfo ci) {
        ObserverHooks.enter(Scope.START_TASKS);
    }

    @Inject(method = "startEachNonRunningBehavior(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("RETURN"))
    private void paralleltick$exitStartTasks(CallbackInfo ci) {
        ObserverHooks.exit(Scope.START_TASKS);
    }

    @Inject(method = "tickEachRunningBehavior(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("HEAD"))
    private void paralleltick$enterRunTasks(CallbackInfo ci) {
        ObserverHooks.enter(Scope.RUN_TASKS);
    }

    @Inject(method = "tickEachRunningBehavior(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("RETURN"))
    private void paralleltick$exitRunTasks(CallbackInfo ci) {
        ObserverHooks.exit(Scope.RUN_TASKS);
    }
}
