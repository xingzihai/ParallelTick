package dev.paralleltick.forge.mixin;

import dev.paralleltick.core.profile.Timings.Scope;
import dev.paralleltick.forge.ObserverHooks;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PathFinder.class)
abstract class PathMixin {
    @Inject(method = "findPath(Lnet/minecraft/world/level/PathNavigationRegion;Lnet/minecraft/world/entity/Mob;Ljava/util/Set;FIF)Lnet/minecraft/world/level/pathfinder/Path;", at = @At("HEAD"))
    private void paralleltick$begin(CallbackInfoReturnable<Path> ci) {
        ObserverHooks.enter(Scope.PATH);
    }

    @Inject(method = "findPath(Lnet/minecraft/world/level/PathNavigationRegion;Lnet/minecraft/world/entity/Mob;Ljava/util/Set;FIF)Lnet/minecraft/world/level/pathfinder/Path;", at = @At("RETURN"))
    private void paralleltick$end(CallbackInfoReturnable<Path> ci) {
        ObserverHooks.exit(Scope.PATH);
    }
}
