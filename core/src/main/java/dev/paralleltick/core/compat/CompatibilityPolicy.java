package dev.paralleltick.core.compat;

import dev.paralleltick.core.compat.CompatibilityRule.Verdict;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Immutable L4 decisions. New features start disabled, even if every adapter passes. */
public final class CompatibilityPolicy {
    private final Map<Feature, Verdict> decisions;

    private CompatibilityPolicy(Map<Feature, Verdict> decisions) {
        this.decisions = Map.copyOf(decisions);
    }

    public static CompatibilityPolicy l4(GameTarget target, GameEnvironment environment,
                                         List<CompatibilityRule> rules) {
        var decisions = new EnumMap<Feature, Verdict>(Feature.class);
        for (Feature feature : Feature.values()) {
            decisions.put(feature, decide(target, environment, feature, rules));
        }
        return new CompatibilityPolicy(decisions);
    }

    private static Verdict decide(GameTarget target, GameEnvironment environment,
                                  Feature feature, List<CompatibilityRule> rules) {
        if (feature == Feature.DISTANCE_REUSE) {
            if (environment == null || !"1.20.1".equals(environment.gameVersion())
                    || !"forge".equals(environment.loader()) || !"47.4.10".equals(environment.loaderVersion()))
                return Verdict.deny("unverified-version");
            var mods = environment.mods();
            if (!mods.keySet().equals(java.util.Set.of("forge", "minecraft", "paralleltick"))
                    || !"47.4.10".equals(mods.get("forge")) || !"1.20.1".equals(mods.get("minecraft")))
                return Verdict.deny("unverified-mods");
        } else if (feature != Feature.DISTANCE_PROBE && feature != Feature.SENSOR_OBSERVATION && feature != Feature.SERVER_TIMING) {
            return Verdict.deny("L4: live simulation unchanged");
        }
        if (target == null || !target.matches(environment)) {
            return Verdict.deny("Unsupported game or loader version");
        }
        if (rules == null) {
            return Verdict.UNKNOWN;
        }
        for (CompatibilityRule rule : rules) {
            try {
                Verdict result = rule.evaluate(environment, feature);
                if (result == null) {
                    return Verdict.UNKNOWN;
                }
                if (!result.allowed()) {
                    return result;
                }
            } catch (RuntimeException | LinkageError failure) {
                // Optional mod APIs can be absent or binary incompatible on another pack.
                return Verdict.deny("Compatibility check failed (" + failure.getClass().getSimpleName() + ")");
            }
        }
        return new Verdict(true, feature == Feature.DISTANCE_REUSE ? "verified-distance-order" : "L4 diagnostics");
    }

    public boolean permits(Feature feature) {
        return feature != null && decisions.get(feature).allowed();
    }

    public String reason(Feature feature) {
        return feature == null ? "Unknown feature" : decisions.get(feature).reason();
    }
}
