package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Item;
import hudson.model.Job;
import hudson.model.Queue;
import hudson.model.Run;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.util.List;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.pipeline.modeldefinition.actions.RestartDeclarativePipelineAction;

/**
 * Restarts a completed Declarative Pipeline build from one of its top-level stages, as the "Restart from
 * Stage" page does: a new build runs the same Pipeline script, skipping the stages before. It never runs
 * a modified script (that would be arbitrary Groovy). Loaded only with Declarative Pipeline installed.
 */
@Extension(optional = true)
public class RestartPipelineStageTool extends WriteTool {

    @Override
    public java.util.List<String> requestWords() {
        return java.util.List.of("stage", "riavvi", "restart", "ripart", "rilanci", "retry", "riprov", "rerun");
    }

    @Override
    public String getName() {
        return "restart_pipeline_stage";
    }

    @Override
    public String getDescription() {
        return "Restart a completed Declarative Pipeline build from one of its top-level stages: a new build"
                + " skips the stages before it. Defaults to the last completed build. Use get_pipeline_stages"
                + " to see the stage names.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the Pipeline job", true)
                .string("stage", "Name of the top-level stage to restart from", true)
                .integer("number", "Build number; omit for the last completed build", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    private record Plan(Run<?, ?> run, RestartDeclarativePipelineAction action, String stage) {}

    private Plan plan(JsonNode args) throws ToolException {
        Job<?, ?> job = Lookup.job(Args.requireString(args, "job"));
        String stage = Args.requireString(args, "stage");
        Integer number = Args.optInt(args, "number");
        Run<?, ?> run;
        if (number != null) {
            run = Lookup.run(job, number);
        } else {
            run = job.getLastCompletedBuild();
            if (run == null) {
                throw new ToolException("Job '" + job.getFullName() + "' has no completed builds");
            }
        }
        job.checkPermission(Item.BUILD);
        RestartDeclarativePipelineAction action = run.getAction(RestartDeclarativePipelineAction.class);
        if (action == null) {
            throw new ToolException(run.getFullDisplayName() + " is not a Declarative Pipeline build: it cannot be restarted from a stage");
        }
        if (run.isBuilding()) {
            throw new ToolException(run.getFullDisplayName() + " is still running: wait for it to finish");
        }
        if (!action.isRestartEnabled()) {
            throw new ToolException(run.getFullDisplayName() + " cannot be restarted from a stage (job disabled,"
                    + " or the build's Pipeline data is no longer available)");
        }
        List<String> stages = action.getRestartableStages();
        if (!stages.contains(stage)) {
            throw new ToolException("'" + stage + "' is not a top-level stage of " + run.getFullDisplayName()
                    + " that can be restarted. Restartable stages: " + String.join(", ", stages));
        }
        return new Plan(run, action, stage);
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Plan plan = plan(args);
        return "Restart " + plan.run().getFullDisplayName() + " from stage '" + plan.stage()
                + "' (a new build, skipping the stages before it)";
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Plan plan = plan(args);
        Queue.Item item = plan.action().run(plan.stage());
        if (item == null) {
            return "Jenkins did not schedule the restart of " + plan.run().getFullDisplayName();
        }
        return "Restart of " + plan.run().getFullDisplayName() + " from stage '" + plan.stage() + "' scheduled";
    }
}
