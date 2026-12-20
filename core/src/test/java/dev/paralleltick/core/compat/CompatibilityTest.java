package dev.paralleltick.core.compat;

import dev.paralleltick.core.compat.CompatibilityRule.Verdict;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.paralleltick.core.compat.Feature.DISTANCE_PROBE;

public final class CompatibilityTest {
    private static final GameTarget TARGET = new GameTarget("1.20.1", "forge", 47);
    private static final CompatibilityRule PASS = (env, feature) -> Verdict.PASS;

    public static void main(String[] args) {
        var mods = new HashMap<>(Map.of("unrecognized", "1.0"));
        var environment = new GameEnvironment("1.20.1", "forge", "47.4.10", mods);
        mods.clear();
        check("1.0".equals(environment.mods().get("unrecognized")), "Mod snapshot changed");
        try {
            environment.mods().clear();
            throw new AssertionError("Mod inventory is writable");
        } catch (UnsupportedOperationException expected) {
            // Adapters must see the same inventory.
        }

        var policy = CompatibilityPolicy.l4(TARGET, environment, List.of(PASS));
        check(policy.permits(DISTANCE_PROBE), "Unknown mods must not block isolated diagnostics");
        check(!policy.permits(null), "Unknown feature admitted");
        for (Feature feature : Feature.values()) {
            check(!policy.reason(feature).isBlank(), "Missing decision reason");
            if (feature != DISTANCE_PROBE && feature != Feature.SENSOR_OBSERVATION && feature != Feature.SERVER_TIMING) {
                check(!policy.permits(feature), "Adapter granted " + feature);
            }
        }

        check(policy.permits(Feature.SENSOR_OBSERVATION), "No read-only observation");
        check(policy.permits(Feature.SERVER_TIMING), "Missing low-impact timings");
        var isolated = CompatibilityPolicy.l4(TARGET, environment, List.of((env, feature) ->
                feature == Feature.SENSOR_OBSERVATION ? Verdict.UNKNOWN : Verdict.PASS));
        check(!isolated.permits(Feature.SENSOR_OBSERVATION) && isolated.permits(DISTANCE_PROBE),
                "Veto must be local to the affected feature");
        var pack = new GameEnvironment("1.20.1", "forge", "47.4.10",
                Map.of("create", "fixture", "twilightforest", "fixture", "modernfix", "fixture"));
        var ids = new java.util.ArrayList<>(List.of("absent", "create"));
        var restriction = CompatibilityRule.restrictObservation(ids);
        ids.clear();
        var rules = List.of(restriction);
        var packPolicy = CompatibilityPolicy.l4(TARGET, pack, rules);
        check(packPolicy.permits(DISTANCE_PROBE) && packPolicy.permits(Feature.SERVER_TIMING),
                "Pack veto leaked outside the observer");
        check(!packPolicy.permits(Feature.SENSOR_OBSERVATION)
                && packPolicy.reason(Feature.SENSOR_OBSERVATION).contains("create@fixture"), "Pack veto lost");
        check(CompatibilityPolicy.l4(TARGET, environment, rules).permits(Feature.SENSOR_OBSERVATION),
                "Absent mod caused a veto");
        checkUnsupported("1.20.2", "forge", "47.4.10");
        checkUnsupported("1.20.1", "neoforge", "47.4.10");
        checkUnsupported("1.20.1", "forge", "470.0");
        checkUnsupported("1.20.1", "forge", "47.invalid");
        checkUnsupported("1.20.1", "forge", "");

        CompatibilityRule veto = (env, feature) -> env.mods().containsKey("unrecognized")
                ? Verdict.deny("Unsupported entity hook") : Verdict.PASS;
        var restricted = CompatibilityPolicy.l4(TARGET, environment, List.of(PASS, veto, PASS));
        check(!restricted.permits(DISTANCE_PROBE), "Later rule overrode veto");
        check("Unsupported entity hook".equals(restricted.reason(DISTANCE_PROBE)), "Veto reason lost");
        checkRejected(environment, (env, feature) -> Verdict.UNKNOWN);
        checkRejected(environment, (env, feature) -> null);
        checkRejected(environment, (env, feature) -> { throw new IllegalStateException(); });
        checkRejected(environment, (env, feature) -> { throw new NoClassDefFoundError(); });
        check(CompatibilityPolicy.l4(TARGET, environment, List.of()).permits(DISTANCE_PROBE),
                "Failure leaked across sessions");
        System.out.println("CompatibilityTest passed");
    }

    private static void checkUnsupported(String game, String loader, String version) {
        var environment = new GameEnvironment(game, loader, version, Map.of());
        check(!CompatibilityPolicy.l4(TARGET, environment, List.of(PASS)).permits(DISTANCE_PROBE),
                "Admitted unsupported environment " + environment);
    }

    private static void checkRejected(GameEnvironment environment, CompatibilityRule rule) {
        var policy = CompatibilityPolicy.l4(TARGET, environment, List.of(rule));
        check(!policy.permits(DISTANCE_PROBE), "Unsuccessful check granted permission");
        check(!policy.reason(DISTANCE_PROBE).isBlank(), "Missing failure reason");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
