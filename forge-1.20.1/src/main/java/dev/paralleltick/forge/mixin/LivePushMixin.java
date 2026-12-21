package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.PushSections;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;
import java.util.function.Predicate;

@Mixin(LivingEntity.class)
abstract class LivePushMixin {
    @Redirect(method = "pushEntities()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"),
            require = 1, allow = 1)
    private List<Entity> paralleltick$pushQuery(Level level, Entity self, AABB box, Predicate<? super Entity> filter) {
        return PushSections.query(level, self, box, filter);
    }
}
