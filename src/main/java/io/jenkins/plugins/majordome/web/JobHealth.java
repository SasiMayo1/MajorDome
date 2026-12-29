package io.jenkins.plugins.majordome.web;

import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.test.AbstractTestResultAction;
import hudson.tasks.test.TestResult;
import io.jenkins.plugins.majordome.tools.builtin.Flakiness;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import jenkins.model.Jenkins;

/**
 * How the jobs the user can see are doing, computed from their builds with no model involved: what fails
 * now, what fails most, which tests fail on and off, which builds got slower. It answers "what should I
 * look at" for someone who does not know where to start, and it opens at once.
 */
public final class JobHealth {

    /** How far back "most failing" looks. */
    static final long WINDOW_MS = TimeUnit.DAYS.toMillis(7);
    /** Bounds, so a large instance still answers quickly. */
    static final int MAX_JOBS = 500;
    static final int MAX_BUILDS_PER_JOB = 50;
    static final int MAX_ROWS = 10;
    /** Failing tests whose history is read, over all jobs. */
    static final int MAX_TESTS_CHECKED = 50;

    /** A job that fails now: since which build, and how many builds in a row. */
    public record Failing(String job, String url, String result, int since, int inARow) {}

    /** A job by how often it failed in the window. */
    public record Unreliable(String job, String url, int failed, int builds) {
        public int getPercent() {
            return Math.round(100f * failed / builds);
        }
    }

    /** A test that fails on and off, in the last build of its job. */
    public record Flaky(String job, String url, String test, int failures, int builds) {}

    /** Jobs failing now whose last build shows the same error line, once numbers and paths are set aside. */
    public record SameCause(String example, List<String> jobs) {}

    /** A job whose last successful build took much longer than the ones before it. */
    public record Slower(String job, String url, long lastMinutes, long usualMinutes) {}

    /** A test in quarantine. {@code state}: "active", "expired", or "stable" (passing again: to take out). */
    public record Quarantined(String job, String url, String test, String owner, String reason, String until,
            String state) {}

    /**
     * The tests in quarantine of the jobs the user may read, ended ones and tests stable again first: the two
     * that ask for a decision.
     */
    public List<Quarantined> getQuarantine() {
        List<Quarantined> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (var e : io.jenkins.plugins.majordome.memory.Quarantine.get().all(
                io.jenkins.plugins.majordome.memory.FailureMemory::canRead)) {
            if (out.size() >= MAX_QUARANTINED) {
                break;
            }
            Job<?, ?> job = Jenkins.get().getItemByFullName(e.job(), Job.class);
            if (job == null) {
                continue;
            }
            Run<?, ?> last = job.getLastCompletedBuild();
            int passing = io.jenkins.plugins.majordome.tools.builtin.QuarantineNotes.passingInARow(
                    last == null ? null : last.getAction(hudson.tasks.junit.TestResultAction.class), e.test());
            String state = passing >= io.jenkins.plugins.majordome.tools.builtin.QuarantineNotes.STABLE_AFTER
                    ? "stable" : e.isExpired(now) ? "expired" : "active";
            out.add(new Quarantined(e.job(), job.getUrl(), e.test(), e.owner(), e.reason(),
                    java.time.Instant.ofEpochMilli(e.until()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                            .toString(), state));
        }
        out.sort(Comparator.comparing(q -> "active".equals(q.state())));
        return out;
    }

    static final int MAX_QUARANTINED = 50;

    private final List<Failing> failing = new ArrayList<>();
    private final List<Unreliable> unreliable = new ArrayList<>();
    private final List<Flaky> flaky = new ArrayList<>();
    private final List<Slower> slower = new ArrayList<>();
    private final List<SameCause> sameCause = new ArrayList<>();
    /** The first error line of each failing job's last build, by signature. */
    private final java.util.Map<String, SameCause> bySignature = new java.util.LinkedHashMap<>();
    private int logsRead;
    private boolean truncated;

    /** Reads the jobs as the current user: hidden jobs are simply not there. */
    public static JobHealth compute() {
        JobHealth h = new JobHealth();
        long since = System.currentTimeMillis() - WINDOW_MS;
        int jobs = 0;
        int[] testsChecked = {0};
        for (Job<?, ?> job : Jenkins.get().allItems(Job.class)) {
            if (++jobs > MAX_JOBS) {
                h.truncated = true;
                break;
            }
            h.read(job, since, testsChecked);
        }
        h.failing.sort(Comparator.comparingInt(Failing::inARow).reversed());
        h.unreliable.sort(Comparator.comparingInt(Unreliable::getPercent).reversed()
                .thenComparing(Comparator.comparingInt(Unreliable::failed).reversed()));
        h.slower.sort(Comparator.comparingLong((Slower s) -> s.lastMinutes() - s.usualMinutes()).reversed());
        h.bySignature.values().stream().filter(c -> c.jobs().size() >= 2)
                .sorted(Comparator.comparingInt((SameCause c) -> c.jobs().size()).reversed())
                .forEach(h.sameCause::add);
        return h;
    }

    private void read(Job<?, ?> job, long since, int[] testsChecked) {
        String name = job.getFullName();
        String url = job.getUrl();
        Run<?, ?> last = job.getLastCompletedBuild();
        if (last == null) {
            return;
        }
        // Fails now: the last completed build, and the streak behind it.
        Result result = last.getResult();
        if (result == Result.FAILURE || result == Result.UNSTABLE) {
            int inARow = 0;
            int first = last.getNumber();
            for (Run<?, ?> r = last; r != null && inARow < MAX_BUILDS_PER_JOB; r = r.getPreviousCompletedBuild()) {
                Result rr = r.getResult();
                if (rr != Result.FAILURE && rr != Result.UNSTABLE) {
                    break;
                }
                inARow++;
                first = r.getNumber();
            }
            failing.add(new Failing(name, url, result.toString(), first, inARow));
            flakyTests(name, url, last, testsChecked);
            cause(name, last);
        }
        // Most failing in the window, among jobs that ran at least three times.
        int builds = 0;
        int failed = 0;
        List<Long> successes = new ArrayList<>();
        for (Run<?, ?> r = last; r != null && builds < MAX_BUILDS_PER_JOB; r = r.getPreviousCompletedBuild()) {
            if (r.getStartTimeInMillis() < since) {
                break;
            }
            builds++;
            Result rr = r.getResult();
            if (rr == Result.FAILURE || rr == Result.UNSTABLE) {
                failed++;
            } else if (rr == Result.SUCCESS && successes.size() < 6) {
                successes.add(r.getDuration());
            }
        }
        if (builds >= 3 && failed > 0) {
            unreliable.add(new Unreliable(name, url, failed, builds));
        }
        // Slower: the last success against the median of the five before it.
        if (successes.size() >= 3) {
            long latest = successes.get(0);
            List<Long> before = new ArrayList<>(successes.subList(1, successes.size()));
            before.sort(null);
            long usual = before.get(before.size() / 2);
            if (latest >= usual * 3 / 2 && latest - usual >= TimeUnit.MINUTES.toMillis(2)) {
                slower.add(new Slower(name, url, TimeUnit.MILLISECONDS.toMinutes(latest),
                        TimeUnit.MILLISECONDS.toMinutes(usual)));
            }
        }
    }

    private void flakyTests(String name, String url, Run<?, ?> run, int[] testsChecked) {
        AbstractTestResultAction<?> action = run.getAction(AbstractTestResultAction.class);
        if (action == null) {
            return;
        }
        for (TestResult t : action.getFailedTests()) {
            if (testsChecked[0]++ >= MAX_TESTS_CHECKED) {
                return;
            }
            if (t instanceof CaseResult c) {
                Flakiness.History history = Flakiness.history(c);
                if (history != null) {
                    flaky.add(new Flaky(name, url, c.getFullDisplayName(), history.failures(), history.builds()));
                }
            }
        }
    }

    /** Logs read for {@link #getSameCause()}: the last lines of the last build of a failing job. */
    static final int MAX_LOGS = 50;
    static final int LOG_LINES = 200;

    private void cause(String name, Run<?, ?> run) {
        if (logsRead++ >= MAX_LOGS) {
            return;
        }
        List<String> lines;
        try {
            lines = run.getLog(LOG_LINES);
        } catch (java.io.IOException e) {
            return;
        }
        for (String line : lines) {
            if (ErrorLineAnnotator.isErrorLine(line)) {
                String example = io.jenkins.plugins.majordome.util.Text.truncate(
                        io.jenkins.plugins.majordome.util.Redactor.redact(line.strip()), 200);
                bySignature.computeIfAbsent(signature(line), k -> new SameCause(example, new ArrayList<>()))
                        .jobs().add(name);
                return;
            }
        }
    }

    /** An error line without what changes from job to job: numbers, paths, URLs, hashes, quoted names. */
    static String signature(String line) {
        return io.jenkins.plugins.majordome.util.LogLines.signature(line);
    }

    /**
     * The same error in several jobs within minutes, in the last 7 days, among the jobs the current user may
     * read: a shared service down. Empty when the administrator turned incidents off.
     */
    public List<io.jenkins.plugins.majordome.memory.FailureMemory.Incident> getIncidents() {
        var c = io.jenkins.plugins.majordome.MajorDomeConfiguration.get();
        if (c.getIncidentJobs() <= 0) {
            return List.of();
        }
        var all = io.jenkins.plugins.majordome.memory.FailureMemory.get().incidents(System.currentTimeMillis() - WINDOW_MS,
                c.getIncidentJobs(), TimeUnit.MINUTES.toMillis(c.getIncidentMinutes()),
                io.jenkins.plugins.majordome.memory.FailureMemory::canRead);
        return all.subList(0, Math.min(all.size(), MAX_ROWS));
    }

    public List<SameCause> getSameCause() {
        return sameCause.subList(0, Math.min(sameCause.size(), MAX_ROWS));
    }

    public List<Failing> getFailing() {
        return failing.subList(0, Math.min(failing.size(), MAX_ROWS));
    }

    public List<Unreliable> getUnreliable() {
        return unreliable.subList(0, Math.min(unreliable.size(), MAX_ROWS));
    }

    public List<Flaky> getFlaky() {
        return flaky.subList(0, Math.min(flaky.size(), MAX_ROWS));
    }

    public List<Slower> getSlower() {
        return slower.subList(0, Math.min(slower.size(), MAX_ROWS));
    }

    /** More jobs than {@link #MAX_JOBS}: the page says it read only part of them. */
    public boolean isTruncated() {
        return truncated;
    }
}
