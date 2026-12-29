package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Job;
import hudson.model.Run;
import hudson.tasks.junit.CaseResult;
import hudson.tasks.junit.SuiteResult;
import hudson.tasks.junit.TestResult;
import hudson.tasks.junit.TestResultAction;
import hudson.tasks.test.AbstractTestResultAction;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Redactor;
import io.jenkins.plugins.majordome.util.Text;
import java.util.List;
import java.util.Locale;
import jenkins.model.Jenkins;

/**
 * The test report of a build: totals, then individual test cases filtered by status and name, with
 * the error and the top of the stack trace for failures. Test output is redacted like logs.
 */
@Extension
public class GetTestResultsTool extends ReadTool {

    static final int DEFAULT_LIMIT = 30;
    static final int MAX_LIMIT = 200;
    /** Stack traces only for the first failures, to keep the result small. */
    static final int MAX_STACK_TRACES = 5;
    static final int MAX_STACK_TRACE_CHARS = 1_500;
    static final int MAX_ERROR_CHARS = 600;

    @Override
    public String getName() {
        return "get_test_results";
    }

    @Override
    public String getDescription() {
        return "Get the test report of a build: totals, then test cases filtered by status (failed by"
                + " default, or skipped, passed, all) and optionally by name, with error message, duration,"
                + " for how many builds a failure has lasted, and the stack trace of the first failures."
                + " Defaults to the last build.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the job", true)
                .integer("number", "Build number; omit for the last build", false)
                .string("status", "Which test cases to list: failed (default), skipped, passed or all", false)
                .string("name", "Only test cases whose class or test name contains this text (case-insensitive)", false)
                .integer("limit", "Maximum test cases to list (default 30, max 200)", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        Job<?, ?> job = Lookup.jobForBuild(Args.requireString(args, "job"), Args.optInt(args, "number"));
        Run<?, ?> run = Lookup.run(job, Args.optInt(args, "number"));
        String status = Args.optString(args, "status");
        status = status == null ? "failed" : status.toLowerCase(Locale.ROOT);
        if (!status.matches("failed|skipped|passed|all")) {
            throw new ToolException("Argument 'status' must be one of: failed, skipped, passed, all");
        }
        String name = Args.optString(args, "name");
        String needle = name == null ? null : name.toLowerCase(Locale.ROOT);
        int limit = Args.intInRange(args, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT);

        ObjectNode out = Json.object();
        out.put("job", job.getFullName());
        out.put("number", run.getNumber());
        AbstractTestResultAction<?> action = run.getAction(AbstractTestResultAction.class);
        if (action == null) {
            out.put("tests", run.isBuilding()
                    ? "No test results yet: the build is still running."
                    : "No test results were recorded for this build.");
            return Json.write(out);
        }
        out.put("total", action.getTotalCount());
        out.put("failed", action.getFailCount());
        out.put("skipped", action.getSkipCount());
        out.put("passed", action.getTotalCount() - action.getFailCount() - action.getSkipCount());

        if (!(action instanceof TestResultAction junit)) {
            // Another test report format: only the failures are available generically.
            out.put("note", "Detailed listing is only available for JUnit-style reports; showing failures.");
            ArrayNode cases = out.putArray("cases");
            action.getFailedTests().stream()
                    .filter(t -> needle == null || t.getFullDisplayName().toLowerCase(Locale.ROOT).contains(needle))
                    .limit(limit)
                    .forEach(t -> cases.addObject()
                            .put("name", t.getFullDisplayName())
                            .put("status", "FAILED")
                            .put("error", Text.truncate(Redactor.redact(String.valueOf(t.getErrorDetails())), MAX_ERROR_CHARS)));
            return Json.write(out);
        }

        TestResult result = junit.getResult();
        ArrayNode cases = out.putArray("cases");
        int matched = 0;
        int traces = 0;
        int histories = 0;
        for (SuiteResult suite : result.getSuites()) {
            for (CaseResult c : suite.getCases()) {
                if (!matches(c, status) || (needle != null && !c.getFullDisplayName().toLowerCase(Locale.ROOT).contains(needle))) {
                    continue;
                }
                matched++;
                if (cases.size() >= limit) {
                    continue;
                }
                ObjectNode o = cases.addObject();
                o.put("name", c.getFullDisplayName());
                o.put("status", c.getStatus().name());
                o.put("durationSec", c.getDuration());
                if (c.isFailed()) {
                    o.put("failingForBuilds", c.getAge());
                    o.put("failingSinceBuild", run.getNumber() - c.getAge() + 1);
                    o.put("error", Text.truncate(Redactor.redact(String.valueOf(c.getErrorDetails())), MAX_ERROR_CHARS));
                    String flaky = histories++ < Flakiness.MAX_CASES ? Flakiness.of(c) : null;
                    if (flaky != null) {
                        o.put("flaky", flaky);
                    }
                    String quarantine = QuarantineNotes.forFailure(job.getFullName(), c);
                    if (quarantine != null) {
                        o.put("quarantine", quarantine);
                    }
                    String trace = c.getErrorStackTrace();
                    if (trace != null && traces < MAX_STACK_TRACES) {
                        traces++;
                        o.put("stackTrace", Text.truncate(Redactor.redact(trace), MAX_STACK_TRACE_CHARS));
                    }
                } else if (c.isSkipped() && c.getSkippedMessage() != null) {
                    o.put("skippedMessage", Text.truncate(c.getSkippedMessage(), 300));
                }
            }
        }
        out.put("matching", matched);
        if (matched > cases.size()) {
            out.put("truncated", matched - cases.size());
        }
        List<QuarantineNotes.State> states = QuarantineNotes.states(job.getFullName(), junit);
        if (!states.isEmpty()) {
            ArrayNode q = out.putArray("testsInQuarantine");
            states.forEach(s -> q.add(s.describe()));
        }
        return Json.write(out);
    }

    private static boolean matches(CaseResult c, String status) {
        return switch (status) {
            case "failed" -> c.isFailed();
            case "skipped" -> c.isSkipped();
            case "passed" -> c.isPassed();
            default -> true;
        };
    }
}
