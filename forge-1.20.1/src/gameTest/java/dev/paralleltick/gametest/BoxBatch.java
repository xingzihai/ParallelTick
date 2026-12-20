package dev.paralleltick.gametest;

import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Numeric data only. Immutable inputs are the only data crossing to the workers. */
final class BoxBatch {
    record Box(double x0, double y0, double z0, double x1, double y1, double z1) {
        boolean contains(Box q) {
            return x0 <= q.x0 && x1 >= q.x1 && y0 <= q.y0 && y1 >= q.y1 && z0 <= q.z0 && z1 >= q.z1;
        }
        boolean intersects(Box b) {
            return x0 < b.x1 && x1 > b.x0 && z0 < b.z1 && z1 > b.z0 && y0 < b.y1 && y1 > b.y0;
        }
    }
    record Input(List<Box> bodies, List<Box> queries) {
        Input {
            bodies = List.copyOf(bodies);
            queries = List.copyOf(queries);
        }
    }

    private static void filter(Input frame, BitSet[] out, int start, int end) {
        for (int q = start; q < end; ++q) {
            Box query = frame.queries.get(q);
            BitSet hits = new BitSet(frame.bodies.size());
            for (int i = 0; i < frame.bodies.size(); ++i) {
                if (query.intersects(frame.bodies.get(i))) hits.set(i);
            }
            out[q] = hits;
        }
    }

    static BitSet[] serial(Input frame) {
        BitSet[] out = new BitSet[frame.queries.size()];
        filter(frame, out, 0, out.length);
        return out;
    }

    static CompletableFuture<BitSet[]> submit(Input frame, Executor first, Executor second) {
        BitSet[] out = new BitSet[frame.queries.size()];
        int mid = out.length / 2;
        var left = CompletableFuture.runAsync(() -> filter(frame, out, 0, mid), first);
        var right = CompletableFuture.runAsync(() -> filter(frame, out, mid, out.length), second);
        return left.thenCombine(right, (a, b) -> out);
    }
}
