import dev.paralleltick.core.live.WorkBudget;
import dev.paralleltick.core.live.WorkBudget.Survey;

/**
 * Reproducible launch counts only. A13 is a model of its deterministic lane
 * choice at fixed pending counts. No Minecraft timing or CPU inference.
 */
public final class BudgetMatrix {
    private enum Op { ORDER, SMALL_ORDER, BOXES, SMALL_BOXES, SURVEY, ROUTES }

    private static void run(String name, int workers, int idle, boolean reserve, Op... sequence) {
        WorkBudget budget = new WorkBudget(workers);
        if (reserve) budget.valuedOrder(0, 20);
        int old = 0, current = 0, direct = 0, local = 0;
        for (Op op : sequence) {
            boolean order = op == Op.ORDER || op == Op.SMALL_ORDER;
            // Model every non-idle lane as running exactly one job. Before
            // A14 another order could be queued on it. No diagnostic queue.
            old += order ? workers : Math.min(idle, op == Op.SMALL_BOXES ? 1 : 2);
            int lanes = !budget.ready(idle, false) ? 0 : switch (op) {
                case ORDER -> budget.orderLanes(20, idle, 512, 31, false);
                case SMALL_ORDER -> budget.orderLanes(20, idle, 128, 8, false);
                case BOXES -> budget.boxLanes(20, idle, 193, 64);
                case SURVEY -> budget.boxLanes(20, idle, 192, 64);
                case SMALL_BOXES -> budget.boxLanes(20, idle, 16, 64);
                case ROUTES -> budget.routeLanes(20, idle, 8);
            };
            if (lanes == WorkBudget.DIRECT) direct++;
            else if (lanes == 0) {
                if (!order) throw new AssertionError("Unexpected diagnostic rejection");
                local++;
            } else {
                if (order) budget.ordered(20, lanes);
                else budget.surveyed(op == Op.ROUTES ? Survey.ROUTES : Survey.BOXES, 20, lanes);
                current += lanes;
            }
        }
        if (current > old || current > workers + 1) throw new AssertionError("Exceeded reference budget");
        System.out.printf(java.util.Locale.ROOT, "%s,%d,%d,0,%d,%d,%d,%d%n",
                name, workers, idle, old, current, direct, local);
    }

    public static void main(String[] args) {
        System.out.println("case,workers,idle,serial_lanes,a13_model_lanes,a14_lanes,a14_direct_boxes,a14_local_order");
        run("dense", 2, 2, false, Op.ORDER);
        run("small_cohort", 8, 8, false, Op.SMALL_ORDER);
        run("tiny_occupancy", 2, 2, false, Op.SMALL_BOXES);
        run("survey_192", 2, 2, false, Op.SURVEY);
        run("survey_193", 2, 2, false, Op.BOXES);
        run("boxes_before_valuable_order", 2, 2, true, Op.BOXES, Op.ORDER);
        run("order_before_routes", 2, 2, false, Op.ORDER, Op.ROUTES);
        run("three_busy", 4, 1, false, Op.ORDER);
        run("all_busy", 4, 0, false, Op.ORDER);
        run("single_worker", 1, 1, false, Op.ROUTES, Op.ORDER);
    }
}
