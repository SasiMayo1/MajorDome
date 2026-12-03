package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Action;
import hudson.model.Cause;
import hudson.model.CauseAction;
import hudson.model.FileParameterValue;
import hudson.model.Item;
import hudson.model.Job;
import hudson.model.ParameterDefinition;
import hudson.model.ParameterValue;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.Run;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import io.jenkins.plugins.majordome.util.Redactor;
import io.jenkins.plugins.majordome.util.Text;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import jenkins.model.Jenkins;
import jenkins.model.ParameterizedJobMixIn;

/**
 * Runs a build again with the parameter values of an earlier build. Secret values (password parameters)
 * and uploaded files are never copied: they fall back to the job's defaults, and the preview says so.
 * Parameters the job no longer defines are dropped; new ones get their defaults.
 */
@Extension
public class RebuildBuildTool extends WriteTool {

    static final int MAX_SHOWN_CHARS = 200;

    @Override
    public java.util.List<String> requestWords() {
        return java.util.List.of("rebuild", "rilanci", "rifai", "ripet", "rieseg", "again", "di nuovo", "build", "rerun", "retry", "riprov", "re-run");
    }

    @Override
    public String getName() {
        return "rebuild_build";
    }

    @Override
    public String getDescription() {
        return "Start a new build of a job with the same parameter values as an earlier build (secret and"
                + " file parameters use their defaults). Defaults to the last completed build.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the job", true)
                .integer("number", "Number of the build to run again; omit for the last completed build", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    private record Plan(
            ParameterizedJobMixIn.ParameterizedJob<?, ?> job,
            Run<?, ?> source,
            List<ParameterValue> values,
            Map<String, String> shown,
            List<String> dropped) {}

    private Plan plan(JsonNode args) throws ToolException {
        Job<?, ?> job = Lookup.job(Args.requireString(args, "job"));
        if (!(job instanceof ParameterizedJobMixIn.ParameterizedJob<?, ?> pj)) {
            throw new ToolException("'" + job.getFullName() + "' cannot be started this way");
        }
        Integer number = Args.optInt(args, "number");
        Run<?, ?> source;
        if (number != null) {
            source = Lookup.run(job, number);
        } else {
            source = job.getLastCompletedBuild();
            if (source == null) {
                throw new ToolException("Job '" + job.getFullName() + "' has no completed builds to run again");
            }
        }
        job.checkPermission(Item.BUILD);
        if (!job.isBuildable()) {
            throw new ToolException("'" + job.getFullName() + "' is not buildable (disabled?)");
        }

        Map<String, ParameterValue> old = new LinkedHashMap<>();
        ParametersAction oldAction = source.getAction(ParametersAction.class);
        if (oldAction != null) {
            for (ParameterValue v : oldAction.getParameters()) {
                old.put(v.getName(), v);
            }
        }

        List<ParameterValue> values = new ArrayList<>();
        Map<String, String> shown = new LinkedHashMap<>();
        ParametersDefinitionProperty defs = job.getProperty(ParametersDefinitionProperty.class);
        if (defs != null) {
            for (ParameterDefinition def : defs.getParameterDefinitions()) {
                ParameterValue previous = old.remove(def.getName());
                ParameterValue value;
                if (previous != null && !previous.isSensitive() && !(previous instanceof FileParameterValue)) {
                    value = previous;
                    shown.put(def.getName(), display(previous));
                } else {
                    value = def.getDefaultParameterValue();
                    String why = previous == null ? "default"
                            : previous.isSensitive() ? "default: the earlier value is secret and is not copied"
                            : "default: uploaded files are not copied";
                    shown.put(def.getName(), value == null ? "(no default)"
                            : value.isSensitive() ? "(" + why + ", hidden)"
                            : "(" + why + ") " + display(value));
                }
                if (value != null) {
                    values.add(value);
                }
            }
        }
        return new Plan(pj, source, values, shown, new ArrayList<>(old.keySet()));
    }

    private static String display(ParameterValue value) {
        return Text.truncate(Redactor.redact(String.valueOf(value.getValue())), MAX_SHOWN_CHARS);
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Plan plan = plan(args);
        StringBuilder text = new StringBuilder("Start a new build of '")
                .append(((Job<?, ?>) plan.job()).getFullName())
                .append("' like build #")
                .append(plan.source().getNumber());
        if (plan.shown().isEmpty()) {
            text.append(" (no parameters)");
        } else {
            text.append(" with parameters: ").append(plan.shown().entrySet().stream()
                    .map(e -> e.getKey() + " = " + e.getValue())
                    .collect(Collectors.joining(", ")));
        }
        if (!plan.dropped().isEmpty()) {
            text.append(". Not passed, the job no longer defines them: ").append(String.join(", ", plan.dropped()));
        }
        return text.toString();
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Plan plan = plan(args);
        List<Action> actions = new ArrayList<>();
        actions.add(new CauseAction(new Cause.UserIdCause()));
        if (!plan.values().isEmpty()) {
            actions.add(new ParametersAction(plan.values()));
        }
        var future = plan.job().scheduleBuild2(0, actions.toArray(new Action[0]));
        String name = ((Job<?, ?>) plan.job()).getFullName();
        if (future == null) {
            return "Jenkins did not schedule a new build of '" + name + "' (an identical build may already be queued)";
        }
        return "New build of '" + name + "' scheduled with the parameters of #" + plan.source().getNumber();
    }
}
