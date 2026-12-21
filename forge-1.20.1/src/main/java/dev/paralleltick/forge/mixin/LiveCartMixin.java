package dev.paralleltick.forge.mixin;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * This specific 1.20.1 predicate tests instanceof AbstractMinecart first.
 * Section order and the order inside each section are unchanged. Never
 * substitute the RIDABLE type enum for Forge's actual canBeRidden predicate.
 */
@Mixin(ArmorStand.class)
abstract class LiveCartMixin {
    @Redirect(method = "pushEntities()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"),
            require = 1, allow = 1)
    private List<Entity> paralleltick$carts(Level level, Entity excluded, AABB bounds,
                                           Predicate<? super Entity> original) {
        if (excluded == null || excluded.getClass() != ArmorStand.class || !LiveSort.cartIndex(level))
            return level.getEntities(excluded, bounds, original);
        // A stand cannot belong to the cart list. The level's typed query has
        // the same AABB, visibility, section traversal and profiler counter.
        ArrayList<Entity> result = new ArrayList<>();
        level.getEntities(EntityTypeTest.forClass(AbstractMinecart.class), bounds, original, result);
        return result;
    }
}
