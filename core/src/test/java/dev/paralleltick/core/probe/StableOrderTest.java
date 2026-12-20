package dev.paralleltick.core.probe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

public final class StableOrderTest {
    public static void main(String[] args) {
        int checks = 0;
        // Five candidates at three possible distances, including a duplicate of the origin.
        for (int code = 0; code < 243; code++) {
            List<Point> points = new ArrayList<>();
            points.add(new Point(0, 0, 0));
            int number = code;
            for (int i = 0; i < 5; i++, number /= 3) points.add(new Point(number % 3, 0, 0));
            int[] expected = IntStream.range(1, 6).boxed()
                    .sorted(Comparator.comparingDouble(i -> points.get(i).x()))
                    .mapToInt(Integer::intValue).toArray();
            checks += verify(points, expected, new int[]{1, 2, 3, 4, 5}, 0);
        }
        if (checks != 29160) throw new AssertionError("Incomplete permutation test");
        var moved = List.of(new Point(0, 0, 0), new Point(3, 0, 0), new Point(-2, 0, 0));
        for (int[] invalid : new int[][]{null, {0, 2}, {2, 2}, {1}, {-1, 2}, {2, 3}, {1, 2}}) {
            if (StableOrder.valid(moved, 0, invalid)) throw new AssertionError("Invalid or stale ordering accepted");
        }
        System.out.println("StableOrderTest passed (" + checks + " permutations)");
    }

    private static int verify(List<Point> points, int[] expected, int[] order, int start) {
        if (start == order.length) {
            if (StableOrder.valid(points, 0, order) != Arrays.equals(expected, order)) {
                throw new AssertionError("Incorrect decision on " + Arrays.toString(order));
            }
            return 1;
        }
        int count = 0;
        for (int i = start; i < order.length; i++) {
            int tmp = order[start];
            order[start] = order[i];
            order[i] = tmp;
            count += verify(points, expected, order, start + 1);
            order[i] = order[start];
            order[start] = tmp;
        }
        return count;
    }
}
