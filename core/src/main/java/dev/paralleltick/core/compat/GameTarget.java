package dev.paralleltick.core.compat;

import java.util.Objects;

/** The platform artifact defines the release it was compiled and tested against. */
public record GameTarget(String gameVersion, String loader, int loaderMajor) {
    public GameTarget {
        Objects.requireNonNull(gameVersion);
        Objects.requireNonNull(loader);
        if (gameVersion.isBlank() || loader.isBlank() || loaderMajor < 0) {
            throw new IllegalArgumentException("Invalid release target");
        }
    }

    public boolean matches(GameEnvironment environment) {
        return environment != null && gameVersion.equals(environment.gameVersion())
                && loader.equalsIgnoreCase(environment.loader())
                && environment.loaderVersion().matches(loaderMajor + "(?:[.][0-9]+){0,2}");
    }
}
