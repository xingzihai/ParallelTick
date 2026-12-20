package dev.paralleltick.core.compat;

/** A synchronous veto on a supported feature, evaluated once at session creation. */
@FunctionalInterface
public interface CompatibilityRule {
    /**
     * Return PASS for unrelated mods. Return UNKNOWN if a relevant hook cannot be checked.
     * A rule can only restrict the base policy.
     */
    Verdict evaluate(GameEnvironment environment, Feature feature);

    /** A pack can veto intensive observation without losing aggregate tick timings. */
    static CompatibilityRule restrictObservation(java.util.Collection<String> modIds) {
        var blocked = java.util.List.copyOf(modIds);
        return (env, feature) -> {
            if (feature == Feature.SENSOR_OBSERVATION) {
                for (String id : blocked) {
                    String version = env.mods().get(id);
                    if (version != null) return Verdict.deny("deepDisabledForMods=" + id + "@" + version);
                }
            }
            return Verdict.PASS;
        };
    }

    record Verdict(boolean allowed, String reason) {
        public static final Verdict PASS = new Verdict(true, "No objection");
        public static final Verdict UNKNOWN = new Verdict(false, "Compatibility unknown");

        public Verdict {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("Missing compatibility reason");
            }
        }

        public static Verdict deny(String reason) {
            return new Verdict(false, reason);
        }
    }
}
