package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.PushSections;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(EntitySectionStorage.class)
abstract class LiveSectionMixin<T extends EntityAccess> {
    @Redirect(method = "getEntities(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/entity/EntitySectionStorage;forEachAccessibleNonEmptySection(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/util/AbortableIterationConsumer;)V"),
            require = 1, allow = 1)
    private void paralleltick$visit(EntitySectionStorage<T> storage, AABB box,
            AbortableIterationConsumer<EntitySection<T>> consumer) {
        PushSections.visit(storage, box, consumer);
    }
}
