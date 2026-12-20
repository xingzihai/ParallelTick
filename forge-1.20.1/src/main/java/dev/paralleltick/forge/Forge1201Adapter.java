package dev.paralleltick.forge;

import dev.paralleltick.core.compat.CompatibilityRule;
import dev.paralleltick.core.compat.GameEnvironment;
import dev.paralleltick.core.compat.GameTarget;
import dev.paralleltick.core.probe.Point;
import dev.paralleltick.core.runtime.GameAdapter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** All access to Forge and to live entity coordinates ends at this boundary. */
final class Forge1201Adapter implements GameAdapter<ServerLevel> {
    private static final GameTarget TARGET = new GameTarget("1.20.1", "forge", 47);
    private final boolean allowSamples;

    private final List<String> disabledFor;

    Forge1201Adapter(boolean allowSamples, List<? extends String> disabledFor) {
        this.disabledFor = List.copyOf(disabledFor);
        this.allowSamples = allowSamples;
    }

    @Override
    public GameTarget target() {
        return TARGET;
    }

    @Override
    public GameEnvironment environment() {
        var mods = new HashMap<String, String>();
        ModList.get().getMods().forEach(info -> mods.put(info.getModId(), info.getVersion().toString()));
        return new GameEnvironment(mods.getOrDefault("minecraft", ""), "forge",
                mods.getOrDefault("forge", ""), mods);
    }

    @Override
    public List<CompatibilityRule> rules() {
        // Additional per-mod vetoes belong here, never in the worker code.
        return List.of((environment, feature) -> allowSamples || feature == dev.paralleltick.core.compat.Feature.DISTANCE_REUSE
                ? CompatibilityRule.Verdict.PASS
                : CompatibilityRule.Verdict.deny("allowSamples=false"),
                CompatibilityRule.restrictObservation(disabledFor));
    }

    @Override
    public List<Point> capture(ServerLevel level, int limit) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Wrong server thread");
        var points = new ArrayList<Point>(limit);
        for (Entity entity : level.getAllEntities()) {
            var p = entity.position();
            points.add(new Point(p.x, p.y, p.z));
            if (points.size() == limit) break;
        }
        return points;
    }
}
