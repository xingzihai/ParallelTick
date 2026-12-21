package dev.paralleltick.forge.boot;

import net.minecraftforge.fml.loading.FMLLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Decide before transforming the target. Unknown packs keep their original call site. */
public final class ProfileGate implements IMixinConfigPlugin {
    public static final boolean DEEP = Boolean.getBoolean("paralleltick.deepProfile");
    public static final boolean OFF = Boolean.getBoolean("paralleltick.disableLive");

    private static boolean verifiedLoader() {
        try {
            var mods = FMLLoader.getLoadingModList().getMods();
            if (mods.size() != 3) return false;
            for (var mod : mods) {
                switch (mod.getModId()) {
                    case "paralleltick" -> { }
                    case "forge" -> { if (!"47.4.10".equals(mod.getVersion().toString())) return false; }
                    case "minecraft" -> { if (!"1.20.1".equals(mod.getVersion().toString())) return false; }
                    default -> { return false; }
                }
            }
            return true;
        } catch (RuntimeException | LinkageError unknown) {
            return false;
        }
    }

    @Override public boolean shouldApplyMixin(String target, String mixin) {
        if (mixin.endsWith(".LiveBrainMixin"))
            return !DEEP && !OFF && !Boolean.getBoolean("paralleltick.disableBrain") && verifiedLoader();
        if (mixin.endsWith(".LivePushMixin") || mixin.endsWith(".LiveSectionMixin")
                || mixin.endsWith(".LivePoiMixin") || mixin.endsWith(".LoadedSections"))
            return !DEEP && !OFF && !Boolean.getBoolean("paralleltick.disableSpatial") && verifiedLoader();
        if (mixin.endsWith(".LiveVitalsMixin"))
            return !DEEP && !OFF && !Boolean.getBoolean("paralleltick.disableSense") && verifiedLoader();
        if (mixin.endsWith(".LiveSensorMixin") || mixin.endsWith(".LiveCartMixin")) return !DEEP && !OFF && verifiedLoader();
        return DEEP;
    }
    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> ours, Set<String> others) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
