package dev.paralleltick.gametest;

import dev.paralleltick.forge.LiveSort;
import net.minecraft.gametest.framework.GameTestHelper;

import java.util.regex.Pattern;

final class BudgetChecks {
    private BudgetChecks() {}

    static long count(String text, String key) {
        var matcher = Pattern.compile("\\b" + key + "=(\\d+)\\b").matcher(text);
        if (!matcher.find()) throw new AssertionError("Missing " + key + " in " + text);
        return Long.parseLong(matcher.group(1));
    }

    static void issued(GameTestHelper test, String before, String kind, long issued, boolean live) {
        String after = LiveSort.stats();
        long measured = count(after, "budgetLanes") - count(before, "budgetLanes");
        long batches = count(after, "budget" + kind) - count(before, "budget" + kind);
        test.assertTrue(measured == issued && batches == (live ? 1 : 0), "Budget differs from shared pool " + after);
        System.out.println("PT_BUDGET_" + kind.toUpperCase(java.util.Locale.ROOT) + " live=" + live
                + " batches=" + batches + " lanes=" + measured + " mismatches=0");
    }
}
