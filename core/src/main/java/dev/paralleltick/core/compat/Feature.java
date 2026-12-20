package dev.paralleltick.core.compat;

/** Diagnostic permission never implies permission to consume a result in the simulation. */
public enum Feature {
    DISTANCE_PROBE,
    SERVER_TIMING,
    SENSOR_OBSERVATION,
    DISTANCE_REUSE,
    COLLISION_REUSE,
    PATH_REUSE,
    LIVE_ENTITY_UPDATE
}
