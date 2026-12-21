package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.LiveSense;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Invalidate even on unrelated data updates. No setter or lock is replaced. */
@Mixin(LivingEntity.class)
abstract class LiveVitalsMixin implements LiveSense.Mark {
    @Unique private Object paralleltick$token;

    @Inject(method = "onSyncedDataUpdated(Lnet/minecraft/network/syncher/EntityDataAccessor;)V",
            at = @At("HEAD"), require = 1, allow = 1)
    private void paralleltick$changed(EntityDataAccessor<?> key, CallbackInfo ci) {
        paralleltick$token = LiveSense.EMPTY;
    }

    @Override public Object paralleltick$positive() { return paralleltick$token; }
    @Override public void paralleltick$accept(Object token) { paralleltick$token = token; }
}
