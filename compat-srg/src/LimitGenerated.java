package dev.ptlab.selection;
import java.util.Set;
import java.lang.reflect.Method;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.gametest.framework.GameTestRegistry;

@Mixin(value=GameTestRegistry.class,remap=false)
public abstract class LimitGenerated {
   // Forge calls generators before checking forge.enabledGameTestNamespaces.
   // Limit only the fixture to the requested namespace, no Create class modified.
   @Inject(method="register(Ljava/lang/reflect/Method;Ljava/util/Set;)V",at=@At("HEAD"),cancellable=true,remap=false)
   private static void ptlab$excludeGenerator(Method m,Set<String> enabled,CallbackInfo ci) {
       if(enabled.equals(Set.of("paralleltick"))
             && m.getDeclaringClass().getName().equals("com.simibubi.create.infrastructure.gametest.CreateGameTests")
             && m.getName().equals("generateTests")) {
           System.out.println("PT_SELECTION excluded=create:generateTests namespace=paralleltick");
           ci.cancel();
       }
   }
}
