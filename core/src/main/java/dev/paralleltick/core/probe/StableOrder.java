package dev.paralleltick.core.probe;

import java.util.List;

/**
 * Validates a proposed ordering against the supplied, complete candidate list.
 * Every index must already refer to this list, which includes the observer.
 * This verifies geometric ordering only, never AI predicates or query completeness.
 */
public final class StableOrder {
    private StableOrder() {}

    public static boolean valid(List<Point> current, int observer, int[] order) {
        if (current == null || order == null || observer < 0 || observer >= current.size()
                || order.length != current.size() - 1) return false;
        Point origin = current.get(observer);
        if (origin == null || !origin.finite()) return false;
        boolean[] seen = new boolean[current.size()];
        seen[observer] = true;
        int previous = -1;
        double previousDistance = 0;
        for (int index : order) {
            if (index < 0 || index >= seen.length || seen[index]) return false;
            seen[index] = true;
            Point p = current.get(index);
            if (p == null || !p.finite()) return false;
            double distance = origin.squaredDistance(p);
            if (!Double.isFinite(distance)) return false;
            int cmp = Double.compare(previousDistance, distance);
            if (previous >= 0 && (cmp > 0 || (cmp == 0 && previous > index))) return false;
            previous = index;
            previousDistance = distance;
        }
        return true;
    }
}
