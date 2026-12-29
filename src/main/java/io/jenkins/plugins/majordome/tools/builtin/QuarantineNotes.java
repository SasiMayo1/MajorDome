package io.jenkins.plugins.majordome.tools.builtin;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.junit.SuiteResult;
import hudson.tasks.junit.TestResultAction;
import hudson.tasks.test.TestResult;
import io.jenkins.plugins.majordome.memory.Quarantine;
import java.util.List;

/** What the read tools say about tests in quarantine: known failures, ended quarantines, tests stable again. */
public final class QuarantineNotes {

    /** Passing this many builds in a row, a test in quarantine is stable again. */
    public static final int STABLE_AFTER = 10;
    /** At most this many quarantines of a job are described, since each one reads older reports. */
    static final int MAX_DESCRIBED = 10;

    private QuarantineNotes() {}

    /** For a failing test: what its quarantine means for this failure, or null when it is in none. */
    @CheckForNull
    static String forFailure(String job, TestResult failed) {
        Quarantine.Entry e = Quarantine.get().find(job, failed.getFullName());
        if (e == null) {
            return null;
        }
        if (e.isExpired(System.currentTimeMillis())) {
            return "its quarantine ended on " + SetTestQuarantineTool.day(e.until()) + " (owner " + e.owner()
                    + "): it is still flaky; the owner should fix it, or the quarantine be extended";
        }
        return "in quarantine until " + SetTestQuarantineTool.day(e.until()) + ", owner " + e.owner()
                + (e.reason().isBlank() ? "" : " (" + e.reason() + ")")
                + ": a known flaky test, not the cause to fix in this build";
    }

    /** The state of a quarantine, seen from the report {@code junit}: active, ended, or stable again. */
    record State(Quarantine.Entry entry, boolean expired, int passingForBuilds) {

        boolean isStableAgain() {
            return passingForBuilds >= STABLE_AFTER;
        }

        String describe() {
            String test = entry.test();
            if (isStableAgain()) {
                return test + ": passed in the last " + passingForBuilds + " builds, stable again; propose taking it"
                        + " out of quarantine";
            }
            return test + ": " + (expired ? "quarantine ended on " : "in quarantine until ")
                    + SetTestQuarantineTool.day(entry.until()) + ", owner " + entry.owner();
        }
    }

    static List<State> states(String job, @CheckForNull TestResultAction junit) {
        long now = System.currentTimeMillis();
        return Quarantine.get().forJob(job).stream().limit(MAX_DESCRIBED)
                .map(e -> new State(e, e.isExpired(now), passingInARow(junit, e.test())))
                .toList();
    }

    /** How many builds in a row, up to {@link #STABLE_AFTER}, ending with this report, the test passed. */
    public static int passingInARow(@CheckForNull TestResultAction junit, String test) {
        if (junit == null) {
            return 0;
        }
        CaseResult c = find(junit, test);
        int passed = 0;
        for (CaseResult r = c; r != null && r.isPassed() && passed < STABLE_AFTER; r = r.getPreviousResult()) {
            passed++;
        }
        return passed;
    }

    @CheckForNull
    private static CaseResult find(TestResultAction junit, String test) {
        for (SuiteResult suite : junit.getResult().getSuites()) {
            for (CaseResult c : suite.getCases()) {
                if (c.getFullName().equals(test)) {
                    return c;
                }
            }
        }
        return null;
    }
}
