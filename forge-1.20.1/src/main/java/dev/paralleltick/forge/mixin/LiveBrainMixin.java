package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.LiveSort;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Cache only the traversal order owned by this Brain, never its running state. */
@Mixin(Brain.class)
abstract class LiveBrainMixin<E extends LivingEntity> {
    @Accessor("availableBehaviorsByPriority")
    public abstract Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> paralleltick$activities();
    @Unique private List<BehaviorControl<? super E>> paralleltick$order;
    @Unique private boolean paralleltick$oversize;

    @Unique private void paralleltick$invalidate() {
        paralleltick$order = null;
        paralleltick$oversize = false;
    }

    @Inject(method = "addActivityAndRemoveMemoriesWhenStopped(Lnet/minecraft/world/entity/schedule/Activity;Lcom/google/common/collect/ImmutableList;Ljava/util/Set;Ljava/util/Set;)V",
            at = {@At("HEAD"), @At("RETURN")}, require = 2)
    private void paralleltick$added(CallbackInfo ci) { paralleltick$invalidate(); }

    @Inject(method = "removeAllBehaviors()V", at = {@At("HEAD"), @At("RETURN")}, require = 2)
    private void paralleltick$removed(CallbackInfo ci) { paralleltick$invalidate(); }

    // Forge-added method has the same name in development and production.
    @Inject(method = "copyFromBuilder(Lnet/minecraftforge/common/util/BrainBuilder;)V",
            at = {@At("HEAD"), @At("RETURN")}, require = 2, remap = false)
    private void paralleltick$copied(CallbackInfo ci) { paralleltick$invalidate(); }

    @SuppressWarnings("deprecation") // This redirect must invoke the exact 1.20.1 fallback.
    @Redirect(method = "tickEachRunningBehavior(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/Brain;getRunningBehaviors()Ljava/util/List;"),
            require = 1, allow = 1)
    private List<BehaviorControl<? super E>> paralleltick$running(Brain<E> brain, ServerLevel level, E mob) {
        if (paralleltick$oversize || mob.getBrain() != brain
                || !LiveSort.trackBrain(level, mob, paralleltick$order == null))
            return brain.getRunningBehaviors();
        if (paralleltick$order == null) {
            var plan = new ObjectArrayList<BehaviorControl<? super E>>();
            for (var activities : paralleltick$activities().values()) {
                for (var controls : activities.values()) {
                    for (var task : controls) {
                        if (plan.size() == 256) {
                            paralleltick$oversize = true;
                            return brain.getRunningBehaviors();
                        }
                        // The same behavior may belong to more than one activity.
                        plan.add(task);
                    }
                }
            }
            paralleltick$order = plan;
        }
        var order = paralleltick$order;
        var running = new ObjectArrayList<BehaviorControl<? super E>>();
        for (int i = 0; i < order.size(); i++) {
            var task = order.get(i);
            if (task.getStatus() == Behavior.Status.RUNNING) running.add(task);
        }
        return running;
    }
}
