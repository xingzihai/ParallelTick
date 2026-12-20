package dev.paralleltick.core.runtime;

import dev.paralleltick.core.compat.CompatibilityRule;
import dev.paralleltick.core.compat.GameEnvironment;
import dev.paralleltick.core.compat.GameTarget;
import dev.paralleltick.core.probe.Point;
import java.util.List;

/** Implemented by one Minecraft release and loader. Called only on the owning server thread. */
public interface GameAdapter<L> {
    GameTarget target();
    GameEnvironment environment();
    List<Point> capture(L level, int limit);

    default List<CompatibilityRule> rules() {
        return List.of();
    }
}
