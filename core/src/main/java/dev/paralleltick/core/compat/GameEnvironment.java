package dev.paralleltick.core.compat;

import java.util.Map;
import java.util.Objects;

/** Loader-neutral, immutable metadata for one game session. Values contain no game objects. */
public record GameEnvironment(String gameVersion, String loader, String loaderVersion,
                              Map<String, String> mods) {
    public GameEnvironment {
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(loader, "loader");
        Objects.requireNonNull(loaderVersion, "loaderVersion");
        mods = Map.copyOf(mods);
    }
}
