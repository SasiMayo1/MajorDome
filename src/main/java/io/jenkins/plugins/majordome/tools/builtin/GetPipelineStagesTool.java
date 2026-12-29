package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.console.AnnotatedLargeText;
import hudson.console.ConsoleNote;
import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Redactor;
import io.jenkins.plugins.majordome.util.Text;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.actions.ErrorAction;
import org.jenkinsci.plugins.workflow.actions.LabelAction;
import org.jenkinsci.plugins.workflow.actions.LogAction;
import org.jenkinsci.plugins.workflow.actions.TagsAction;
import org.jenkinsci.plugins.workflow.actions.ThreadNameAction;
import org.jenkinsci.plugins.workflow.actions.TimingAction;
import org.jenkinsci.plugins.workflow.actions.WarningAction;
import org.jenkinsci.plugins.workflow.actions.WorkspaceAction;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
import org.jenkinsci.plugins.workflow.graph.BlockEndNode;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graphanalysis.DepthFirstScanner;
import org.jenkinsci.plugins.workflow.steps.FlowInterruptedException;

/**
 * Stages and parallel branches of a Pipeline build, with status, timing and, for a failed stage, the
 * error and the step that raised it. Loaded only when the Pipeline plugins are installed ({@code
 * optional = true}): every Pipeline class is referenced from this class only.
 */
@Extension(optional = true)
public class GetPipelineStagesTool extends ReadTool implements FailedStages {

    static final int MAX_STAGES = 100;
    static final int MAX_FAILED_STAGES = 5;
    private static final Set<String> PROBLEMS = Set.of("FAILED", "ABORTED", "UNSTABLE");
    static final int MAX_NODES_SCANNED = 50_000;
    static final int STEP_LOG_TAIL_LINES = 30;
    static final int STEP_LOG_TAIL_BYTES = 16_000;
    static final int MAX_LINE_CHARS = 400;

    /** Declarative Pipeline marks skipped stages with this tag. */
    static final String STAGE_STATUS_TAG = "STAGE_STATUS";

    @Override
    public String getName() {
        return "get_pipeline_stages";
    }

    @Override
    public String getDescription() {
        return "Get the stages and parallel branches of a Pipeline build in order, with status (SUCCESS,"
                + " FAILED, UNSTABLE, ABORTED, SKIPPED, RUNNING, NOT_EXECUTED), start time and duration. For"
                + " a failed stage it also gives the error, the step that failed and the end of that step's"
                + " output (secrets redacted). Use it to see where a Pipeline failed. Defaults to the last build.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the Pipeline job (for a multibranch branch: folder/repo/branch)", true)
                .integer("number", "Build number; omit for the last build", false)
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
        if (!(run instanceof FlowExecutionOwner.Executable)) {
            throw new ToolException("'" + job.getFullName() + "' is not a Pipeline job: it has no stages");
        }
        FlowExecution execution = execution(run);
        if (execution == null) {
            throw new ToolException("The Pipeline of build #" + run.getNumber() + " is not available (it may not have started)");
        }
        Graph graph = scan(execution);

        ObjectNode out = Json.object();
        out.put("job", job.getFullName());
        ObjectNode build = out.putObject("build");
        build.setAll(BuildInfo.summary(run));
        ArrayNode stages = out.putArray("stages");
        boolean logs = MajorDomeConfiguration.get().isAllowBuildLogs();
        for (FlowNode start : graph.stageStarts()) {
            if (stages.size() >= MAX_STAGES) {
                out.put("stagesOmitted", graph.stageStarts().size() - MAX_STAGES);
                break;
            }
            stages.add(stage(start, graph, execution, logs));
        }
        if (graph.stageStarts().isEmpty()) {
            out.put("note", "This Pipeline has no stages: use the build log instead.");
        } else {
            slowerThanUsual(run, stages);
        }
        if (graph.partial()) {
            out.put("note", "The Pipeline graph is very large: only part of it was scanned.");
        }
        return Json.write(out);
    }

    @Override
    @CheckForNull
    public ArrayNode failedStages(Run<?, ?> run) {
        FlowExecution execution = execution(run);
        if (execution == null) {
            return null;
        }
        Graph graph = scan(execution);
        boolean logs = MajorDomeConfiguration.get().isAllowBuildLogs();
        List<FlowNode> starts = new ArrayList<>();
        List<ObjectNode> details = new ArrayList<>();
        for (FlowNode start : graph.stageStarts()) {
            ObjectNode s = stage(start, graph, execution, logs);
            if (PROBLEMS.contains(s.path("status").asText())) {
                starts.add(start);
                details.add(s);
            }
        }
        // A failure inside a parallel branch also fails the stage around it: report only where it happened.
        Set<String> enclosingProblems = new HashSet<>();
        for (FlowNode start : starts) {
            for (BlockStartNode enclosing : start.getEnclosingBlocks()) {
                enclosingProblems.add(enclosing.getId());
            }
        }
        ArrayNode out = Json.MAPPER.createArrayNode();
        for (int i = 0; i < starts.size() && out.size() < MAX_FAILED_STAGES; i++) {
            if (!enclosingProblems.contains(starts.get(i).getId())) {
                ObjectNode s = details.get(i);
                s.remove("startTime");
                out.add(s);
            }
        }
        return out;
    }

    /** How many earlier successful builds give a stage its usual duration, and how far back they are looked for. */
    static final int USUAL_BUILDS = 5;
    static final int USUAL_WALK = 20;

    /**
     * Marks the stages that took (or, running, have taken) at least twice their usual time and a minute more:
     * "why is it so slow" has no answer in a log, and the comparison is plain arithmetic.
     */
    private static void slowerThanUsual(Run<?, ?> run, ArrayNode stages) {
        Map<String, List<Long>> usual = new HashMap<>();
        int found = 0;
        int walked = 0;
        for (Run<?, ?> r = run.getPreviousBuild(); r != null && found < USUAL_BUILDS && walked < USUAL_WALK;
                r = r.getPreviousBuild(), walked++) {
            FlowExecution execution = Result.SUCCESS.equals(r.getResult()) ? execution(r) : null;
            if (execution == null) {
                continue;
            }
            found++;
            Graph graph = scan(execution);
            for (FlowNode start : graph.stageStarts()) {
                BlockEndNode<?> end = graph.ends().get(start.getId());
                long from = TimingAction.getStartTime(start);
                long to = end == null ? 0 : TimingAction.getStartTime(end);
                if (from > 0 && to >= from) {
                    usual.computeIfAbsent(name(start), k -> new ArrayList<>()).add(to - from);
                }
            }
        }
        for (JsonNode node : stages) {
            List<Long> times = usual.get(node.path("name").asText());
            if (times == null || !node.has("durationMs")) {
                continue;
            }
            List<Long> sorted = new ArrayList<>(times);
            sorted.sort(null);
            long median = sorted.get(sorted.size() / 2);
            long took = node.path("durationMs").asLong();
            if (took >= 2 * median && took - median >= Long.getLong(GetPipelineStagesTool.class.getName() + ".minSlowerMs", 60_000)) {
                boolean running = "RUNNING".equals(node.path("status").asText());
                ((ObjectNode) node).put("slowerThanUsual", (running ? "running for " : "took ") + minutes(took)
                        + ", usually about " + minutes(median) + " (median of the last " + sorted.size()
                        + " successful builds)");
            }
        }
    }

    private static String minutes(long ms) {
        long s = ms / 1000;
        return s < 60 ? s + " s" : s / 60 + " min" + (s % 60 == 0 ? "" : " " + s % 60 + " s");
    }

    @Override
    @CheckForNull
    public java.util.SortedSet<String> agents(Run<?, ?> run) {
        FlowExecution execution = execution(run);
        if (execution == null) {
            return null;
        }
        java.util.SortedSet<String> agents = new java.util.TreeSet<>();
        int scanned = 0;
        for (FlowNode node : new DepthFirstScanner().allNodes(execution)) {
            if (++scanned > MAX_NODES_SCANNED) {
                break;
            }
            WorkspaceAction ws = node.getPersistentAction(WorkspaceAction.class);
            if (ws != null) {
                agents.add(ws.getNode().isEmpty() ? "built-in node" : ws.getNode());
            }
        }
        return agents;
    }

    /** What one pass over the flow graph tells us. */
    private record Graph(
            List<FlowNode> stageStarts, Map<String, BlockEndNode<?>> ends, Map<String, Result> warnings, boolean partial) {}

    @CheckForNull
    private static FlowExecution execution(Run<?, ?> run) {
        if (!(run instanceof FlowExecutionOwner.Executable executable)) {
            return null;
        }
        FlowExecutionOwner owner = executable.asFlowExecutionOwner();
        return owner == null ? null : owner.getOrNull();
    }

    /** One pass over the graph: stage starts in order, block ends by start id, the worst warning inside each block. */
    private static Graph scan(FlowExecution execution) {
        Map<String, BlockEndNode<?>> ends = new HashMap<>();
        Map<String, Result> warnings = new HashMap<>();
        List<FlowNode> stageStarts = new ArrayList<>();
        int scanned = 0;
        boolean partial = false;
        for (FlowNode node : new DepthFirstScanner().allNodes(execution)) {
            if (++scanned > MAX_NODES_SCANNED) {
                partial = true;
                break;
            }
            if (node instanceof BlockEndNode<?> end) {
                ends.put(end.getStartNode().getId(), end);
            }
            if (isStage(node)) {
                stageStarts.add(node);
            }
            WarningAction warning = node.getPersistentAction(WarningAction.class);
            if (warning != null) {
                for (BlockStartNode enclosing : node.getEnclosingBlocks()) {
                    warnings.merge(enclosing.getId(), warning.getResult(), (a, b) -> a.isWorseThan(b) ? a : b);
                }
            }
        }
        stageStarts.sort(Comparator.comparingLong(GetPipelineStagesTool::order));
        return new Graph(stageStarts, ends, warnings, partial);
    }

    /** A stage body, or a parallel branch. */
    private static boolean isStage(FlowNode node) {
        return node instanceof BlockStartNode
                && (node.getPersistentAction(LabelAction.class) != null || node.getPersistentAction(ThreadNameAction.class) != null);
    }

    private static boolean isBranch(FlowNode node) {
        return node.getPersistentAction(ThreadNameAction.class) != null;
    }

    private static String name(FlowNode node) {
        ThreadNameAction thread = node.getPersistentAction(ThreadNameAction.class);
        if (thread != null) {
            return thread.getThreadName();
        }
        LabelAction label = node.getPersistentAction(LabelAction.class);
        return label != null ? label.getDisplayName() : node.getDisplayName();
    }

    /** Node ids are increasing integers in practice; fall back to 0 for anything else. */
    private static long order(FlowNode node) {
        try {
            return Long.parseLong(node.getId());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static ObjectNode stage(FlowNode start, Graph graph, FlowExecution execution, boolean logs) {
        BlockEndNode<?> end = graph.ends().get(start.getId());
        Result warning = graph.warnings().get(start.getId());
        ObjectNode s = Json.object();
        s.put("name", name(start));
        if (isBranch(start)) {
            s.put("parallelBranch", true);
        }
        List<String> parents = new ArrayList<>();
        for (BlockStartNode enclosing : start.getEnclosingBlocks()) {
            if (isStage(enclosing)) {
                parents.add(0, name(enclosing));
            }
        }
        if (!parents.isEmpty()) {
            s.put("inside", String.join(" » ", parents));
        }

        long startTime = TimingAction.getStartTime(start);
        if (startTime > 0) {
            s.put("startTime", Instant.ofEpochMilli(startTime).toString());
        }
        String skipped = skippedStatus(start);
        ErrorAction error = end == null ? null : end.getPersistentAction(ErrorAction.class);
        String status;
        if (skipped != null) {
            status = "SKIPPED";
            s.put("skipReason", skipped);
        } else if (end == null) {
            status = execution.isComplete() ? "NOT_EXECUTED" : "RUNNING";
        } else if (error != null) {
            status = error.getError() instanceof FlowInterruptedException fie && fie.getResult() == Result.ABORTED
                    ? "ABORTED"
                    : "FAILED";
        } else if (warning != null && warning.isWorseThan(Result.SUCCESS)) {
            status = warning == Result.UNSTABLE ? "UNSTABLE" : warning.toString();
        } else {
            status = "SUCCESS";
        }
        s.put("status", status);
        if (startTime > 0) {
            long endTime = end != null ? TimingAction.getStartTime(end) : System.currentTimeMillis();
            if (endTime >= startTime && (end != null || !execution.isComplete())) {
                s.put("durationMs", endTime - startTime);
            }
        }
        if (error != null) {
            s.put("error", Text.truncate(Redactor.redact(String.valueOf(error.getError())), 600));
            failedStep(error, execution, logs, s);
        }
        return s;
    }

    @CheckForNull
    private static String skippedStatus(FlowNode start) {
        TagsAction tags = start.getPersistentAction(TagsAction.class);
        String value = tags == null ? null : tags.getTagValue(STAGE_STATUS_TAG);
        return value == null || !value.startsWith("SKIPPED") ? null : value;
    }

    /** The step that raised the error (not the blocks it propagated through), with the end of its output. */
    private static void failedStep(ErrorAction error, FlowExecution execution, boolean logs, ObjectNode s) {
        FlowNode origin;
        try {
            origin = ErrorAction.findOrigin(error.getError(), execution);
        } catch (RuntimeException e) {
            return;
        }
        if (origin == null) {
            return;
        }
        s.put("failedStep", origin.getDisplayFunctionName());
        if (!logs) {
            return;
        }
        LogAction log = origin.getPersistentAction(LogAction.class);
        if (log == null) {
            return;
        }
        try {
            AnnotatedLargeText<? extends FlowNode> text = log.getLogText();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            long from = Math.max(0, text.length() - STEP_LOG_TAIL_BYTES);
            if (text.writeLogTo(from, bytes) <= from) {
                return; // the step wrote nothing
            }
            String[] lines = Redactor.redact(bytes.toString(StandardCharsets.UTF_8)).split("\n", -1);
            List<String> tail = new ArrayList<>();
            for (int i = Math.max(0, lines.length - STEP_LOG_TAIL_LINES); i < lines.length; i++) {
                tail.add(Text.truncate(ConsoleNote.removeNotes(lines[i]), MAX_LINE_CHARS));
            }
            s.put("failedStepOutput", String.join("\n", tail).strip());
        } catch (Exception e) {
            // The output is a bonus: the status and the error are already there.
        }
    }
}
