package dev.paralleltick.core.probe;

/** Coordinates only. Never retain a world, entity or deferred game callback. */
public record Point(double x, double y, double z) {
    boolean finite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    double squaredDistance(Point other) {
        double dx = x - other.x;
        double dy = y - other.y;
        double dz = z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }
}
