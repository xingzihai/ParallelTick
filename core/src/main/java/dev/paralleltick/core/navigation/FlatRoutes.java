package dev.paralleltick.core.navigation;

import java.util.Arrays;

/**
 * Bounded, single-layer A* for comparing predictions with authoritative navigation.
 * This models eight directions, no corner cutting, one goal and no partial route.
 * It does not model steps, fluids, dynamic obstacles or Forge navigation hooks.
 */
public final class FlatRoutes {
    private FlatRoutes() {}

    public static final int MAX_SIDE = 128;
    public static final int MAX_NODES = MAX_SIDE * MAX_SIDE;

    /** Explicit movement inputs form part of the identity even when unsupported on this plane. */
    public record Profile(float width, float height, float step, float range, float walkCost,
                          boolean canFloat, boolean openDoors, boolean passDoors, boolean walkFences, int visits) {
        public Profile {
            if (!(width > 0 && width <= 1 && height > 0 && height <= 2 && step >= 0 && step <= 1
                    && range > 0 && Float.isFinite(range) && walkCost >= 0 && walkCost < 1024
                    && visits > 0 && visits <= MAX_NODES)) {
                throw new IllegalArgumentException("Unsupported flat route profile");
            }
        }
    }

    /** Cell indices are row major at the surface's Y. Use the actual mover's lifetime identity. */
    public record Query(long idHigh, long idLow, int start, int target, Profile profile) {
        public Query {
            if (profile == null || start < 0 || start >= MAX_NODES || target < 0 || target >= MAX_NODES)
                throw new IllegalArgumentException("Bad flat route inputs");
        }
    }

    public static final class Surface {
        private final long world;
        private final int x, y, z, width, depth;
        private final byte[] cells;

        /** Use distinct world lifetime keys. One means clear, zero means excluded. */
        public Surface(long world, int x, int y, int z, int width, int depth, byte[] cells) {
            if (width < 1 || depth < 1 || width > MAX_SIDE || depth > MAX_SIDE
                    || cells == null || cells.length != width * depth) {
                throw new IllegalArgumentException("Bad surface dimensions");
            }
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.width = width;
            this.depth = depth;
            this.cells = cells.clone();
            for (byte b : this.cells) if (b != 0 && b != 1) throw new IllegalArgumentException("Bad cell");
        }

        public boolean same(Surface other) {
            return other != null && other.world == world && other.x == x && other.y == y && other.z == z
                    && other.width == width && other.depth == depth && Arrays.equals(cells, other.cells);
        }

        public boolean open(int cell) {
            return cell >= 0 && cell < cells.length && cells[cell] == 1;
        }

        public int cell(int worldX, int worldY, int worldZ) {
            long dx = (long) worldX - x, dz = (long) worldZ - z;
            return worldY == y && dx >= 0 && dx < width && dz >= 0 && dz < depth
                    ? (int) (dz * width + dx) : -1;
        }
    }

    /** Keep one instance per thread. All published routes are separate arrays. */
    public static final class Workspace {
        private static final int[] DX = {0,-1,1,0,-1,1,-1,1};
        private static final int[] DZ = {1,0,0,-1,-1,-1,1,1};
        private static final float DIAGONAL = (float) Math.sqrt(2);
        private static final int[] MISSING = {};
        private int[] queue = new int[0], slot, parent;
        private float[] cost, score;
        private int count;

        private void reset(int size) {
            if (queue.length < size) {
                queue = new int[size];
                slot = new int[size];
                parent = new int[size];
                cost = new float[size];
                score = new float[size];
            }
            count = 0;
            Arrays.fill(slot, 0, size, -1); // -1 unseen, -2 expanded, otherwise heap index
        }

        /** Search the flat model. Empty means no complete prediction, including a budget cutoff. */
        public int[] plan(Surface map, Query q) {
            if (!map.open(q.start) || !map.open(q.target)) return MISSING;
            int w = map.width, gx = q.target % w, gz = q.target / w;
            reset(map.cells.length);
            cost[q.start] = score[q.start] = 0;
            insert(q.start);
            for (int visit = 0; count != 0 && visit < q.profile.visits; visit++) {
                int at = pop();
                if (at == q.target) {
                    int n = 1;
                    for (int p = at; p != q.start; p = parent[p]) n++;
                    int[] path = new int[n];
                    for (int i = n - 1; i >= 0; i--) {
                        path[i] = at;
                        if (i != 0) at = parent[at];
                    }
                    return path;
                }
                int x = at % w, z = at / w;
                for (int d = 0; d < 8; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    if (nx < 0 || nx >= w || nz < 0 || nz >= map.depth) continue;
                    int next = nz * w + nx;
                    if (slot[next] == -2 || !map.open(next)) continue;
                    if (d >= 4 && (!map.open(z * w + nx) || !map.open(nz * w + x))) continue;
                    float g = cost[at] + (d < 4 ? 1 : DIAGONAL) + q.profile.walkCost;
                    if (g >= q.profile.range || (slot[next] >= 0 && cost[next] <= g)) continue;
                    int ax = gx - nx, az = gz - nz;
                    parent[next] = at;
                    cost[next] = g;
                    score[next] = g + 1.5f * (float) Math.sqrt(ax * ax + az * az);
                    insert(next);
                }
            }
            return MISSING;
        }

        private void put(int index, int cell) {
            slot[cell] = index;
            queue[index] = cell;
        }

        // An existing entry only moves toward the root after a lower-cost discovery.
        private void insert(int cell) {
            int index = slot[cell] < 0 ? count++ : slot[cell];
            while (index != 0) {
                int p = (index - 1) >>> 1;
                if (score[queue[p]] <= score[cell]) break;
                put(index, queue[p]);
                index = p;
            }
            put(index, cell);
        }

        private int pop() {
            int cell = queue[0], last = queue[--count], i = 0;
            slot[cell] = -2;
            if (count == 0) return cell;
            while (i * 2 + 1 < count) {
                int k = i * 2 + 1;
                if (k + 1 < count && score[queue[k+1]] < score[queue[k]]) k++;
                if (score[last] <= score[queue[k]]) break;
                put(i, queue[k]);
                i = k;
            }
            put(i, last);
            return cell;
        }
    }
}
