package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.AbstractBuild;
import hudson.model.Job;
import hudson.model.ParameterValue;
import hudson.model.ParametersAction;
import hudson.model.Result;
import hudson.model.Run;
import hudson.scm.ChangeLogSet;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.test.AbstractTestResultAction;
import hudson.tasks.test.TestResult;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.tools.AgentTool;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Redactor;
import io.jenkins.plugins.majordome.util.Text;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;
import jenkins.scm.RunWithSCM;

/**
 * Everything needed to explain a failure in one call. Large models can assemble this from get_build,
 * get_build_log and older builds; small self-hosted models often cannot, so the tool does the
 * legwork: last success, changes since then, new vs. old test failures and the log lines that matter.
 */
@Extension
public class DiagnoseBuildTool extends ReadTool {

    static final int MAX_BUILDS_WALKED = 50;
    static final int MAX_CHANGES = 40;
    static final int MAX_FAILED_TESTS = 25;
    static final int LOG_SCAN_LINES = 5_000;
    static final int MAX_ERROR_LINES = 40;
    static final int TAIL_LINES = 40;
    static final int MAX_LINE_CHARS = 400;

    /** Lines that usually carry the reason a build failed. */
    public static final Pattern ERROR_LINE = Pattern.compile(
            "(?i)(\\berror\\b|\\berrors?:|exception|\\bfailed\\b|failure|\\bfatal\\b|cannot |could not|"
                    + "not found|permission denied|exit code [1-9]|returned non-zero|\\bkilled\\b|timed? ?out)");

    @Override
    public String getName() {
        return "diagnose_build";
    }

    @Override
    public String getDescription() {
        return "Explain a build in one call: result, how long the job has been failing, the last successful"
                + " build, commits since then, for a Pipeline the stage that failed and its failing step,"
                + " failing tests (new vs. already failing) and the error lines of the log (secrets redacted)."
                + " Defaults to the last completed build.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the job; omit for the most recent build of any job", false)
                .integer("number", "Build number (needs the job); omit for the last completed build", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        String jobName = Args.optString(args, "job");
        Integer number = Args.optInt(args, "number");
        Run<?, ?> run = Lookup.run(jobName, number); // no job: the most recent build of any job
        if (number == null && run.isBuilding()) {
            Job<?, ?> parent = run.getParent();
            run = parent.getLastCompletedBuild();
            if (run == null) {
                throw new ToolException("Job '" + parent.getFullName() + "' has no completed builds");
            }
        }
        Job<?, ?> job = run.getParent();

        ObjectNode out = Json.object();
        out.put("job", job.getFullName());
        ObjectNode build = out.putObject("build");
        build.setAll(BuildInfo.summary(run));
        build.put("displayName", run.getDisplayName());

        history(run, out);
        failedStages(run, out);
        tests(run, out);
        if (MajorDomeConfiguration.get().isAllowBuildLogs()) {
            log(run, out);
        } else {
            out.put("log", "Not available: an administrator disabled sending build logs to the model.");
        }
        return Lookup.latestNote(jobName, run) + Json.write(out);
    }

    /** Last success before this build, how long it has been failing, and the changes in between. */
    private static void history(Run<?, ?> run, ObjectNode out) {
        Result runResult = run.getResult();
        boolean unsuccessful = runResult != null && runResult.isWorseThan(Result.SUCCESS);
        ArrayNode changes = out.putArray("changesSinceLastSuccess");
        Run<?, ?> lastSuccess = null;
        Run<?, ?> firstOfStreak = null;
        int walked = 0;
        int totalChanges = 0;
        for (Run<?, ?> r = run; r != null && walked < MAX_BUILDS_WALKED; r = r.getPreviousBuild(), walked++) {
            Result result = r.getResult();
            if (r != run && Result.SUCCESS.equals(result)) {
                lastSuccess = r;
                break;
            }
            if (result != null && result.isWorseThan(Result.SUCCESS)) {
                firstOfStreak = r;
            }
            if (r instanceof RunWithSCM<?, ?> withScm) {
                for (ChangeLogSet<? extends ChangeLogSet.Entry> set : withScm.getChangeSets()) {
                    for (ChangeLogSet.Entry entry : set) {
                        totalChanges++;
                        if (changes.size() < MAX_CHANGES) {
                            ObjectNode c = changes.addObject();
                            c.put("build", r.getNumber());
                            c.put("commit", entry.getCommitId());
                            c.put("author", entry.getAuthor().getFullName());
                            c.put("message", Text.truncate(entry.getMsg(), 300));
                            ArrayNode paths = c.putArray("paths");
                            entry.getAffectedPaths().stream().limit(10).forEach(paths::add);
                        }
                    }
                }
            }
        }
        if (totalChanges > changes.size()) {
            out.put("changesTruncated", totalChanges - changes.size());
        }
        if (lastSuccess != null) {
            out.set("lastSuccessfulBuild", BuildInfo.summary(lastSuccess));
            if (unsuccessful) {
                differences(lastSuccess, run, totalChanges, out);
            }
        } else {
            out.put("lastSuccessfulBuild", walked >= MAX_BUILDS_WALKED
                    ? "none in the last " + MAX_BUILDS_WALKED + " builds"
                    : "none: the job never succeeded");
        }
        if (unsuccessful && firstOfStreak != null) {
            out.put("unsuccessfulSince", firstOfStreak.getNumber());
            out.put("unsuccessfulBuildsInARow", run.getNumber() - firstOfStreak.getNumber() + 1);
        }
    }

    /**
     * What else changed between the last success and this build: parameters and, for builds that run on
     * one agent, the agent. With no commit and nothing else changed, says so: the cause is then outside the
     * code, which small models do not conclude on their own.
     */
    private static void differences(Run<?, ?> ok, Run<?, ?> run, int commits, ObjectNode out) {
        List<String> found = new java.util.ArrayList<>();
        Map<String, String> before = parameters(ok);
        Map<String, String> now = parameters(run);
        Set<String> names = new java.util.TreeSet<>(before.keySet());
        names.addAll(now.keySet());
        for (String name : names) {
            String a = before.get(name);
            String b = now.get(name);
            if (!java.util.Objects.equals(a, b)) {
                found.add("parameter " + name + ": " + (a == null ? "(not set)" : a) + " → " + (b == null ? "(not set)" : b));
            }
        }
        if (ok instanceof AbstractBuild<?, ?> x && run instanceof AbstractBuild<?, ?> y) {
            if (!x.getBuiltOnStr().equals(y.getBuiltOnStr())) {
                found.add("agent: " + agent(x.getBuiltOnStr()) + " → " + agent(y.getBuiltOnStr()));
            }
        } else {
            for (AgentTool tool : AgentTool.all()) {
                if (tool instanceof FailedStages source) {
                    java.util.SortedSet<String> agentsBefore = source.agents(ok);
                    java.util.SortedSet<String> agentsNow = source.agents(run);
                    // A build that failed before reaching any node block says nothing about agents.
                    if (agentsBefore != null && agentsNow != null && !agentsNow.isEmpty() && !agentsBefore.equals(agentsNow)) {
                        found.add("agents: " + String.join(", ", agentsBefore) + " → " + String.join(", ", agentsNow));
                    }
                    break;
                }
            }
        }
        found.addAll(pluginsUpdatedBetween(ok, run));
        found.addAll(instanceChangesBetween(ok, run));
        if (!found.isEmpty()) {
            ArrayNode d = out.putArray("otherChangesSinceLastSuccess");
            found.forEach(d::add);
        } else if (commits == 0) {
            out.put("otherChangesSinceLastSuccess", "None: no commit, parameter, agent or plugin changed since the last"
                    + " success, so the cause is likely outside the code (the environment, an external service, a"
                    + " flaky test).");
        }
    }

    static final int MAX_INSTANCE_CHANGES = 10;

    /**
     * What else changed in Jenkins between the last success and this build, from MajorDome's record: this
     * job's configuration, its agents, plugins and core, global settings, credentials. Other jobs' changes do
     * not concern this build and are left out.
     */
    static List<String> instanceChangesBetween(Run<?, ?> ok, Run<?, ?> run) {
        String job = run.getParent().getFullName();
        List<String> out = new java.util.ArrayList<>();
        for (var e : io.jenkins.plugins.majordome.memory.InstanceHistory.get().since(ok.getStartTimeInMillis())) {
            if (e.time() >= run.getStartTimeInMillis()) {
                break;
            }
            if (e.kind() == io.jenkins.plugins.majordome.memory.InstanceHistory.Kind.JOB && !e.name().equals(job)) {
                continue;
            }
            // The plugin files' dates already name updated plugins, when the user may see them.
            out.add(io.jenkins.plugins.majordome.memory.InstanceHistory.describe(e));
            if (out.size() == MAX_INSTANCE_CHANGES) {
                break;
            }
        }
        return out;
    }

    /** Plugins installed or updated after the last success started and before this build started. */
    static List<String> pluginsUpdatedBetween(Run<?, ?> ok, Run<?, ?> run) {
        Jenkins jenkins = Jenkins.get();
        List<String> updated = new java.util.ArrayList<>();
        if (!jenkins.hasPermission(Jenkins.SYSTEM_READ)) {
            return updated; // which plugins an instance runs is configuration, not something every user sees
        }
        java.io.File dir = jenkins.getPluginManager().rootDir;
        for (hudson.PluginWrapper plugin : jenkins.getPluginManager().getPlugins()) {
            java.io.File file = new java.io.File(dir, plugin.getShortName() + ".jpi");
            if (!file.isFile()) {
                file = new java.io.File(dir, plugin.getShortName() + ".hpi");
            }
            long time = file.lastModified();
            if (time > ok.getStartTimeInMillis() && time < run.getStartTimeInMillis()) {
                updated.add("plugin installed or updated: " + plugin.getShortName() + " " + plugin.getVersion());
            }
        }
        return updated.size() > 10 ? updated.subList(0, 10) : updated;
    }

    private static String agent(String builtOn) {
        return builtOn.isEmpty() ? "built-in node" : builtOn;
    }

    /** The values of the build parameters, sensitive ones (passwords) left out, the rest redacted. */
    private static Map<String, String> parameters(Run<?, ?> run) {
        Map<String, String> values = new java.util.HashMap<>();
        ParametersAction action = run.getAction(ParametersAction.class);
        if (action != null) {
            for (ParameterValue p : action.getAllParameters()) {
                if (!p.isSensitive()) {
                    values.put(p.getName(), Text.truncate(Redactor.redact(String.valueOf(p.getValue())), 100));
                }
            }
        }
        return values;
    }

    /**
     * For a Pipeline, the stages where it went wrong. Found through {@link FailedStages} among the tools, so
     * that this class never links against Pipeline: without it nothing is added.
     */
    private static void failedStages(Run<?, ?> run, ObjectNode out) {
        for (AgentTool tool : AgentTool.all()) {
            if (tool instanceof FailedStages source) {
                ArrayNode failed;
                try {
                    failed = source.failedStages(run);
                } catch (RuntimeException e) {
                    return; // a bonus: the rest of the diagnosis still stands
                }
                if (failed != null && !failed.isEmpty()) {
                    out.set("failedStages", failed);
                }
                return;
            }
        }
    }

    private static void tests(Run<?, ?> run, ObjectNode out) {
        AbstractTestResultAction<?> action = run.getAction(AbstractTestResultAction.class);
        if (action == null) {
            out.put("tests", "No test results recorded for this build.");
            return;
        }
        ObjectNode t = out.putObject("tests");
        // First, in words: small models read one of the two lists below and miss the other.
        t.put("summary", "");
        t.put("total", action.getTotalCount());
        t.put("failed", action.getFailCount());
        t.put("skipped", action.getSkipCount());
        ArrayNode newFailures = t.putArray("newFailures");
        ArrayNode oldFailures = t.putArray("alreadyFailing");
        List<? extends TestResult> failed = action.getFailedTests();
        List<String> summary = new java.util.ArrayList<>();
        for (TestResult r : failed.subList(0, Math.min(failed.size(), MAX_FAILED_TESTS))) {
            ObjectNode f = Json.object();
            f.put("name", r.getFullDisplayName());
            f.put("error", Text.truncate(Redactor.redact(String.valueOf(r.getErrorDetails())), 500));
            int age = r instanceof CaseResult cr ? cr.getAge() : 1;
            String flaky = r instanceof CaseResult cr && summary.size() < Flakiness.MAX_CASES ? Flakiness.of(cr) : null;
            if (flaky != null) {
                f.put("flaky", flaky);
            }
            String quarantine = QuarantineNotes.forFailure(run.getParent().getFullName(), r);
            if (quarantine != null) {
                f.put("quarantine", quarantine);
            }
            String note = quarantine != null ? ", " + quarantine
                    : flaky == null ? "" : ", probably flaky: it fails on and off";
            if (age > 1) {
                int since = run.getNumber() - age + 1;
                f.put("failingForBuilds", age);
                f.put("failingSinceBuild", since);
                oldFailures.add(f);
                summary.add(r.getFullDisplayName() + " (failing since build #" + since + note + ")");
            } else {
                newFailures.add(f);
                summary.add(r.getFullDisplayName() + " (new in this build #" + run.getNumber() + note + ")");
            }
        }
        t.put("summary", action.getFailCount() == 0
                ? "No failing tests."
                : action.getFailCount() + " failing test(s): " + String.join(", ", summary)
                        + (failed.size() > summary.size() ? ", and " + (failed.size() - summary.size()) + " more" : "")
                        + ".");
    }

    /**
     * Characters of log read from the start, line by line, never held at once: past them only the last
     * {@link #LOG_SCAN_LINES} lines are read. On Apache's jobs, reading only the end of the log hid the error of
     * 3 failed builds in 31.
     */
    static final long MAX_SCAN_CHARS = 64L * 1024 * 1024;

    /** The error lines of a log, first and last ones, as {@code logErrorLines} has them. */
    public static List<String> errorLines(java.io.BufferedReader log, long maxChars) throws java.io.IOException {
        return LogScan.of(log, maxChars).errors().stream().filter(l -> !l.equals(SKIPPED)).toList();
    }

    static final int MAX_SAME_ERROR_JOBS = 5;

    /**
     * Other failures with the same telling error line, in jobs the user may read: how often, where, and the
     * last one that a later successful build fixed, with its commits. Small models do not look this up.
     */
    private static void sameErrorBefore(Run<?, ?> run, List<String> errors, ObjectNode out) {
        String fingerprint = io.jenkins.plugins.majordome.memory.FailureMemory.fingerprint(
                errors.stream().filter(l -> !l.equals(SKIPPED)).toList());
        if (fingerprint == null) {
            return;
        }
        var others = io.jenkins.plugins.majordome.memory.FailureMemory.get().others(fingerprint,
                run.getParent().getFullName(), run.getNumber(), io.jenkins.plugins.majordome.memory.FailureMemory::canRead);
        if (others.isEmpty()) {
            return;
        }
        ObjectNode same = out.putObject("sameErrorBefore");
        same.put("errorLine", io.jenkins.plugins.majordome.memory.FailureMemory.example(
                errors.stream().filter(l -> !l.equals(SKIPPED)).toList()));
        same.put("times", others.size());
        ArrayNode jobs = same.putArray("jobs");
        others.stream().map(o -> o.job()).distinct().limit(MAX_SAME_ERROR_JOBS).forEach(jobs::add);
        var last = others.get(0);
        same.put("last", last.job() + " #" + last.build() + ", " + daysAgo(last.time()));
        for (var o : others) {
            var fix = o.fix();
            if (fix == null) {
                continue;
            }
            ObjectNode fixed = same.putObject("lastFixed");
            fixed.put("failed", o.job() + " #" + o.build());
            fixed.put("fixedBy", o.job() + " #" + fix.build() + ", " + daysAgo(fix.time()));
            ArrayNode commits = fixed.putArray("commitsInBetween");
            fix.commits().forEach(c -> commits.add(Redactor.redact(c)));
            if (fix.commits().isEmpty()) {
                fixed.put("note", "No commit in between: it went away by itself, or after a change outside the code.");
            }
            break;
        }
    }

    /** The same error in several jobs at once: a shared service down, which a small model blames on commits. */
    private static void incident(Run<?, ?> run, ObjectNode out) {
        MajorDomeConfiguration c = MajorDomeConfiguration.get();
        if (c.getIncidentJobs() <= 0) {
            return;
        }
        var i = io.jenkins.plugins.majordome.memory.FailureMemory.get().incidentOf(run.getParent().getFullName(),
                run.getNumber(), c.getIncidentJobs(), java.util.concurrent.TimeUnit.MINUTES.toMillis(c.getIncidentMinutes()),
                io.jenkins.plugins.majordome.memory.FailureMemory::canRead);
        if (i == null) {
            return;
        }
        ObjectNode n = out.putObject("incident");
        n.put("jobs", i.getJobs());
        n.put("minutes", i.getMinutes());
        n.put("note", "The same error in " + i.jobs().size() + " jobs within " + Math.max(1, i.getMinutes())
                + " minutes: most likely a shared service, the network or an agent (registry, repository,"
                + " certificate, disk), not this job's own changes.");
    }

    private static String daysAgo(long time) {
        long days = java.util.concurrent.TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - time);
        return days == 0 ? "today" : days == 1 ? "yesterday" : days + " days ago";
    }

    /** Successful builds whose log is compared with the failing one's. */
    static final int SUCCESSES_COMPARED = 2;
    /** Characters read of each successful build's log, and lines kept from them, by signature. */
    static final long MAX_SEEN_CHARS = 16L * 1024 * 1024;
    static final int MAX_SEEN = 200_000;
    /** Lines the failing build printed and the successful ones did not, first and last half each. */
    static final int MAX_NEW_LINES = 20;
    static final int MAX_NEW_LINE_CHARS = 200;

    /**
     * The error lines of the whole log, plus its tail: usually the reason is in one of the two. With a successful
     * build before it, also the lines it never printed (numbers, paths and hashes put aside), as LogSage of
     * ByteDance does: what is new in the log is often the cause, even when no error word marks it.
     */
    private static void log(Run<?, ?> run, ObjectNode out) throws Exception {
        Set<String> seen = jenkins.util.SystemProperties.getBoolean(DiagnoseBuildTool.class.getName() + ".logDiff", true)
                ? seenInLastSuccesses(run) : null;
        LogScan scan;
        try (java.io.BufferedReader r = new java.io.BufferedReader(run.getLogReader())) {
            scan = LogScan.of(r, MAX_SCAN_CHARS, seen);
        }
        if (scan.stoppedEarly) {
            // A huge log: its start was read, now its end, which getLog reads from the end of the file.
            LogScan end = LogScan.of(new java.io.BufferedReader(new java.io.StringReader(
                    String.join("\n", run.getLog(LOG_SCAN_LINES)))), Long.MAX_VALUE, seen);
            scan = scan.then(end);
        }
        out.put("logErrorLines", String.join("\n", scan.errors()));
        sameErrorBefore(run, scan.errors(), out);
        incident(run, out);
        if (seen != null && !scan.news.isEmpty()) {
            out.put("logLinesNotInLastSuccess", String.join("\n", scan.news.list()));
        }
        // Redact the tail as one text: secrets can span lines (PEM blocks).
        String tail = Redactor.redact(String.join("\n", scan.tail));
        out.put("logTail", String.join("\n",
                List.of(tail.split("\n", -1)).stream().map(l -> Text.truncate(l, MAX_LINE_CHARS)).toList()));
    }

    /**
     * One reading of a log: its first and last error lines ({@link #MAX_ERROR_LINES} in all, the first error is
     * often the cause and the last the one that stopped the build) and its last {@link #TAIL_LINES} lines.
     */
    static final class LogScan {
        final Set<String> first = new LinkedHashSet<>();
        final java.util.ArrayDeque<String> last = new java.util.ArrayDeque<>();
        final java.util.ArrayDeque<String> tail = new java.util.ArrayDeque<>();
        /** Lines whose signature is not among {@link #seen}; empty when there is nothing to compare with. */
        final Ends news = new Ends(MAX_NEW_LINES);
        @edu.umd.cs.findbugs.annotations.CheckForNull
        private Set<String> seen;
        boolean skipped;
        boolean stoppedEarly;

        static LogScan of(java.io.BufferedReader r, long maxChars) throws java.io.IOException {
            return of(r, maxChars, null);
        }

        static LogScan of(java.io.BufferedReader r, long maxChars, @edu.umd.cs.findbugs.annotations.CheckForNull Set<String> seen)
                throws java.io.IOException {
            LogScan s = new LogScan();
            s.seen = seen;
            long read = 0;
            String raw;
            while ((raw = r.readLine()) != null) {
                read += raw.length() + 1;
                if (read > maxChars) {
                    s.stoppedEarly = true;
                    break;
                }
                s.add(hudson.console.ConsoleNote.removeNotes(raw));
            }
            return s;
        }

        private void add(String line) {
            if (tail.size() == TAIL_LINES) {
                tail.removeFirst();
            }
            tail.addLast(line);
            String stripped = line.strip();
            if (seen != null && isNews(stripped, seen)) {
                news.add(Text.truncate(Redactor.redact(stripped), MAX_NEW_LINE_CHARS));
            }
            if (stripped.isEmpty() || !ERROR_LINE.matcher(stripped).find()) {
                return;
            }
            String e = Text.truncate(Redactor.redact(stripped), MAX_LINE_CHARS);
            if (first.size() < MAX_ERROR_LINES / 2) {
                first.add(e);
            } else if (!first.contains(e) && !last.contains(e)) {
                if (last.size() == MAX_ERROR_LINES / 2) {
                    last.removeFirst();
                    skipped = true;
                }
                last.addLast(e);
            }
        }

        /** This reading of the start of a log, followed by {@code end}, a reading of its end. */
        LogScan then(LogScan end) {
            LogScan s = new LogScan();
            s.first.addAll(first);
            for (String e : end.errors()) {
                if (!e.equals(SKIPPED) && !s.first.contains(e)) {
                    s.last.addLast(e);
                }
            }
            while (s.last.size() > MAX_ERROR_LINES / 2) {
                s.last.removeFirst();
            }
            s.skipped = true;
            s.tail.addAll(end.tail);
            s.news.addAll(news);
            s.news.then(end.news);
            return s;
        }

        List<String> errors() {
            List<String> out = new java.util.ArrayList<>(first);
            if (skipped) {
                out.add(SKIPPED);
            }
            out.addAll(last);
            return out;
        }
    }

    static final String SKIPPED = "[… other error lines skipped …]";
    static final String NEWS_SKIPPED = "[… other new lines skipped …]";

    /** The first and the last lines added, half of {@code max} each, without repeats, in the order of the log. */
    static final class Ends {
        private final int half;
        private final Set<String> first = new LinkedHashSet<>();
        private final java.util.ArrayDeque<String> last = new java.util.ArrayDeque<>();
        private boolean skipped;

        Ends(int max) {
            this.half = max / 2;
        }

        void add(String line) {
            if (first.size() < half) {
                first.add(line);
            } else if (!first.contains(line) && !last.contains(line)) {
                if (last.size() == half) {
                    last.removeFirst();
                    skipped = true;
                }
                last.addLast(line);
            }
        }

        void addAll(Ends other) {
            other.list().stream().filter(l -> !l.equals(NEWS_SKIPPED)).forEach(this::add);
        }

        /** {@code end}, read at the end of a log whose start this one read: what lies between is unknown. */
        void then(Ends end) {
            addAll(end);
            skipped = true;
        }

        boolean isEmpty() {
            return first.isEmpty();
        }

        List<String> list() {
            List<String> out = new java.util.ArrayList<>(first);
            if (skipped) {
                out.add(NEWS_SKIPPED);
            }
            out.addAll(last);
            return out;
        }
    }

    /** Whole words of letters: a line without them ("-----", "100%") says nothing new. */
    private static final Pattern WORD = Pattern.compile("\\p{L}{3,}");
    /** One long token with no space: base64, a key, a hash. Never worth showing, maybe a secret. */
    private static final Pattern BLOB = Pattern.compile("\\S{32,}");

    /** Whether {@code line} (stripped) is worth showing as printed by the failing build only. */
    static boolean isNews(String line, Set<String> seen) {
        if (line.isEmpty() || line.startsWith("Finished:") || !WORD.matcher(line).find()
                || BLOB.matcher(line).matches()) {
            return false;
        }
        return !seen.contains(io.jenkins.plugins.majordome.util.LogLines.signature(line));
    }

    /**
     * The signatures of the lines of the last {@link #SUCCESSES_COMPARED} successful builds, or null when there
     * is none in the last {@link #MAX_BUILDS_WALKED} builds: then nothing can be called new.
     */
    @edu.umd.cs.findbugs.annotations.CheckForNull
    static Set<String> seenInLastSuccesses(Run<?, ?> run) {
        Set<String> seen = new java.util.HashSet<>();
        int compared = 0;
        int walked = 0;
        for (Run<?, ?> r = run.getPreviousBuild(); r != null && walked < MAX_BUILDS_WALKED && compared < SUCCESSES_COMPARED;
                r = r.getPreviousBuild(), walked++) {
            if (r.isBuilding() || !Result.SUCCESS.equals(r.getResult())) {
                continue;
            }
            compared++;
            long read = 0;
            try (java.io.BufferedReader in = new java.io.BufferedReader(r.getLogReader())) {
                String raw;
                while ((raw = in.readLine()) != null && read < MAX_SEEN_CHARS && seen.size() < MAX_SEEN) {
                    read += raw.length() + 1;
                    seen.add(io.jenkins.plugins.majordome.util.LogLines.signature(
                            hudson.console.ConsoleNote.removeNotes(raw).strip()));
                }
            } catch (java.io.IOException e) {
                compared--; // a log that cannot be read compares nothing
            }
        }
        return compared == 0 ? null : seen;
    }
}
