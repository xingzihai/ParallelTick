package dev.paralleltick.core.live;

import static dev.paralleltick.core.live.DispatchPolicy.Event.*;

/** Feedback must never penalize a different level, cadence or size bin. */
public final class StaleWaveTest {
    private StaleWaveTest() {}

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected stale wave policy");
    }

    public static void main(String[] args) {
        int cases = 0;
        for (int cadence : new int[]{1,20}) {
            for (int n = 8; n <= 64; n++) {
                int start = Integer.MAX_VALUE - 4;
                for (int invalid = 0; invalid <= n; invalid++) {
                    var policy = new DispatchPolicy();
                    var bucket = policy.group(159, cadence);
                    var event = bucket.finish(start, n, 0, invalid);
                    if (invalid * 2 < n) {
                        check(event == CONTINUE && bucket.allowance(start + cadence) == 64);
                        check(bucket.finish(start+cadence, n, 0, 0) == CONTINUE);
                        check(bucket.finish(start+2*cadence, n, 0, 0) == BACKOFF);
                        check(bucket.allowance(start + 6*cadence) == 12);
                    } else {
                        check(event == STALE && bucket.cautious() && bucket.probing());
                        check(policy.group(159, 21-cadence).allowance(start) == 64);
                        check(policy.group(256, cadence).allowance(start) == 64);
                        check(new DispatchPolicy().group(159,cadence).allowance(start)==64);
                        check(bucket.firstSkip(start) && !bucket.firstSkip(start));
                        for (int gap : new int[]{8,16,32,64,64}) {
                            check(bucket.allowance(start + gap*cadence - 1) == 0);
                            start += gap*cadence;
                            check(bucket.allowance(start) == 8);
                            check(bucket.finish(start, 8, 0, 8) == STALE);
                        }
                        start += 64*cadence;
                        check(bucket.allowance(start) == 8 && bucket.finish(start,8,4,0) == RESUME);
                        check(!bucket.cautious() && bucket.allowance(start+cadence)==64);
                    }
                    if (invalid < n) check(new DispatchPolicy().group(159,cadence)
                            .finish(start,n,1,invalid)==CONTINUE);
                    cases++;
                }
            }
        }
        for (int invalid : new int[]{-1,8,Integer.MAX_VALUE}) {
            try {
                new DispatchPolicy().group(128,1).finish(1,8,1,invalid);
                throw new AssertionError("Accepted impossible feedback");
            } catch (IllegalArgumentException expected) {
                // Full and invalid must be disjoint.
            }
        }
        System.out.println("StaleWaveTest passed cases="+cases+" cadence=1,20 wrap=true resume=true");
    }
}
