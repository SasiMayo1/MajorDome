package io.jenkins.plugins.majordome.tools.builtin;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.tasks.junit.CaseResult;

/**
 * Whether a failing test fails on and off: a newcomer reads every red test as "my change broke it", and
 * a flaky one is the most common case where it did not. Computed from the test's own history, with no
 * model involved.
 */
public final class Flakiness {

    /** How many builds back a test's history is read. */
    static final int WINDOW = 20;
    /** How many failing tests of one build get their history read, since each step loads an older report. */
    static final int MAX_CASES = 10;

    private Flakiness() {}

    /**
     * A sentence such as "failed in 3 of its last 12 builds, passing in between: …" when the failing test
     * {@code c} also passed between its failures in the last {@link #WINDOW} builds; null otherwise.
     */
    @CheckForNull
    static String of(CaseResult c) {
        History h = history(c);
        return h == null ? null : "failed in " + h.failures() + " of its last " + h.builds() + " builds, passing in"
                + " between: probably flaky (fails on and off), so not necessarily caused by the changes of this build";
    }

    /** How often a test failed in the builds read. */
    public record History(int failures, int builds) {}

    /** The history of the failing test {@code c} when it also passed between its failures; null otherwise. */
    @CheckForNull
    public static History history(CaseResult c) {
        if (!c.isFailed()) {
            return null;
        }
        int runs = 0;
        int failures = 0;
        int flips = 0;
        Boolean previous = null;
        for (CaseResult r = c; r != null && runs < WINDOW; r = r.getPreviousResult()) {
            boolean failed = r.isFailed();
            if (previous != null && previous != failed) {
                flips++;
            }
            previous = failed;
            runs++;
            if (failed) {
                failures++;
            }
        }
        // Failed now, passed before, failed again earlier: two changes of state at least.
        if (failures < 2 || flips < 2) {
            return null;
        }
        return new History(failures, runs);
    }
}
