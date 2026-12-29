package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Item;
import hudson.model.Job;
import hudson.model.Run;
import hudson.model.User;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.test.AbstractTestResultAction;
import hudson.tasks.test.TestResult;
import io.jenkins.plugins.majordome.memory.Quarantine;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import io.jenkins.plugins.majordome.util.Json;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import jenkins.model.Jenkins;

/**
 * Puts a flaky test of a job in quarantine, with an owner, a reason and an end date, or takes it out. Only a test
 * that fails on and off goes in: one that fails every time is a real failure, to fix. The test keeps running and
 * its failures stay in the reports; MajorDome reports them as known, with their owner, until the end date.
 */
@Extension
public class SetTestQuarantineTool extends WriteTool {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);

    @Override
    public String getName() {
        return "set_test_quarantine";
    }

    @Override
    public String getDescription() {
        return "Put a flaky test (one that fails on and off) of a job in quarantine, with an owner, a reason and a"
                + " number of days, or take it out. The test still runs; its failures are reported as known.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the job", true)
                .string("test", "The test, as get_test_results names it (or a unique part of its name)", true)
                .bool("quarantined", "true to put it in quarantine, false to take it out", true)
                .string("owner", "User id of who will fix it; omit for the signed-in user", false)
                .string("reason", "Why, in a few words", false)
                .integer("days", "How long, in days (default " + Quarantine.DEFAULT_DAYS + ", max "
                        + Quarantine.MAX_DAYS + ")", false)
                .build();
    }

    @Override
    public java.util.List<String> requestWords() {
        return java.util.List.of("quarantin", "quarantena");
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    @Override
    public boolean isUndoable() {
        return true;
    }

    @Override
    public String snapshot(JsonNode args) throws Exception {
        Target t = target(args);
        Quarantine.Entry e = Quarantine.get().find(t.job().getFullName(), t.test());
        return e == null ? "none" : Json.write(Json.object().put("owner", e.owner()).put("reason", e.reason())
                .put("since", e.since()).put("until", e.until()));
    }

    @Override
    public JsonNode undoArgs(JsonNode args, String before, String after) throws Exception {
        ObjectNode undo = Json.object().put("job", args.path("job").asText()).put("test", args.path("test").asText());
        if ("none".equals(before)) {
            return undo.put("quarantined", false);
        }
        JsonNode was = Json.parse(before);
        long left = was.path("until").asLong() - System.currentTimeMillis();
        int days = (int) Math.max(1, Math.min(Quarantine.MAX_DAYS, (left + TimeUnit.DAYS.toMillis(1) - 1)
                / TimeUnit.DAYS.toMillis(1)));
        return undo.put("quarantined", true).put("owner", was.path("owner").asText())
                .put("reason", was.path("reason").asText()).put("days", days);
    }

    record Target(Job<?, ?> job, String test, String display, String flaky) {}

    private Target target(JsonNode args) throws ToolException {
        Job<?, ?> job = Lookup.job(Args.requireString(args, "job"));
        job.checkPermission(Item.CONFIGURE);
        String wanted = Args.requireString(args, "test");
        boolean in = Args.requireBool(args, "quarantined");
        if (!in) {
            List<String> matches = new ArrayList<>();
            for (Quarantine.Entry e : Quarantine.get().forJob(job.getFullName())) {
                if (e.test().equalsIgnoreCase(wanted)) {
                    return new Target(job, e.test(), e.test(), null);
                }
                if (e.test().toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT))) {
                    matches.add(e.test());
                }
            }
            if (matches.size() == 1) {
                return new Target(job, matches.get(0), matches.get(0), null);
            }
            throw new ToolException(matches.isEmpty()
                    ? "No test of '" + job.getFullName() + "' matching '" + wanted + "' is in quarantine."
                    : "Several tests in quarantine match '" + wanted + "': " + String.join(", ", matches)
                            + ". Ask the user which one.");
        }
        Run<?, ?> run = job.getLastCompletedBuild();
        AbstractTestResultAction<?> action = run == null ? null : run.getAction(AbstractTestResultAction.class);
        if (action == null) {
            throw new ToolException("The last build of '" + job.getFullName() + "' has no test report.");
        }
        List<TestResult> matches = new ArrayList<>();
        for (TestResult r : action.getFailedTests()) {
            String full = r.getFullName();
            if (full.equalsIgnoreCase(wanted) || r.getFullDisplayName().equalsIgnoreCase(wanted)) {
                matches = List.of(r);
                break;
            }
            if (full.toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT))
                    || r.getFullDisplayName().toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT))) {
                matches.add(r);
            }
        }
        if (matches.isEmpty()) {
            throw new ToolException("No test matching '" + wanted + "' failed in the last build of '"
                    + job.getFullName() + "' (#" + run.getNumber() + "): only a failing test goes in quarantine.");
        }
        if (matches.size() > 1) {
            throw new ToolException("Several failing tests match '" + wanted + "': " + String.join(", ",
                    matches.stream().limit(5).map(TestResult::getFullDisplayName).toList()) + ". Ask the user which one.");
        }
        TestResult r = matches.get(0);
        Flakiness.History history = r instanceof CaseResult c ? Flakiness.history(c) : null;
        if (history == null) {
            int age = r instanceof CaseResult c ? c.getAge() : 1;
            throw new ToolException("Not proposed: '" + r.getFullDisplayName() + "' does not fail on and off"
                    + (age > 1 ? "; it has failed in each of the last " + age + " builds" : "")
                    + ". That is a real failure, to fix, not a flaky test to put in quarantine.");
        }
        return new Target(job, r.getFullName(), r.getFullDisplayName(),
                "failed in " + history.failures() + " of its last " + history.builds() + " builds");
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Target t = target(args);
        String job = t.job().getFullName();
        Quarantine.Entry e = Quarantine.get().find(job, t.test());
        if (!Args.requireBool(args, "quarantined")) {
            return "Take test '" + t.display() + "' of job '" + job + "' out of quarantine"
                    + (e == null ? "" : " (owner " + e.owner() + ", until " + day(e.until()) + ")")
                    + ": MajorDome reports its failures as new ones again.";
        }
        int days = Args.intInRange(args, "days", Quarantine.DEFAULT_DAYS, 1, Quarantine.MAX_DAYS);
        String owner = owner(args);
        String reason = Args.optString(args, "reason");
        return (e == null ? "Put" : "Keep") + " test '" + t.display() + "' of job '" + job + "' in quarantine for "
                + days + " days, until " + day(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(days))
                + ", owner " + owner + (reason == null ? "" : ", because: " + reason) + ". It " + t.flaky()
                + ". It keeps running and its failures stay in the reports, and the build result does not change:"
                + " MajorDome reports them as known until then.";
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Target t = target(args);
        String job = t.job().getFullName();
        if (!Args.requireBool(args, "quarantined")) {
            Quarantine.get().remove(job, t.test());
            return "Test '" + t.display() + "' of job '" + job + "' taken out of quarantine";
        }
        int days = Args.intInRange(args, "days", Quarantine.DEFAULT_DAYS, 1, Quarantine.MAX_DAYS);
        String reason = Args.optString(args, "reason");
        Quarantine.Entry e = Quarantine.get().add(job, t.test(), owner(args), reason == null ? "" : reason, days);
        return "Test '" + t.display() + "' of job '" + job + "' in quarantine until " + day(e.until())
                + ", owner " + e.owner();
    }

    private static String owner(JsonNode args) throws ToolException {
        String owner = Args.optString(args, "owner");
        if (owner == null) {
            User me = User.current();
            return me == null ? "anonymous" : me.getId();
        }
        if (User.getById(owner, false) == null) {
            throw new ToolException("There is no user '" + owner + "'. Ask the user for the owner's user id.");
        }
        return owner;
    }

    static String day(long millis) {
        return DAY.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }
}
