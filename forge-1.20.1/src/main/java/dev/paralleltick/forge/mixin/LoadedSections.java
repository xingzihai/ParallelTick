package dev.paralleltick.forge.mixin;

import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import java.util.Optional;

/** Read only. Null means that vanilla may still need to load this column. */
@Mixin(SectionStorage.class)
public interface LoadedSections {
    @Invoker("get") Optional<?> paralleltick$loaded(long key);
    @Accessor("levelHeightAccessor") LevelHeightAccessor paralleltick$height();
}
