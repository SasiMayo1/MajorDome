package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Item;
import hudson.model.Job;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.util.List;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;

/**
 * Changes the script of a Pipeline job whose script is written in Jenkins (not in a repository), one exact
 * piece at a time, after checking that the result is still a valid Jenkinsfile. The card shows the diff.
 * Needs Job/Configure. A script outside the sandbox stays outside it, and Jenkins asks an administrator to
 * approve it, as when it is changed from the Configure page.
 */
@Extension(optional = true)
public class UpdatePipelineScriptTool extends WriteTool {

    @Override
    public boolean isRisky() {
        return true;
    }

    @Override
    public boolean isUndoable() {
        return true;
    }

    @Override
    public String snapshot(JsonNode args) throws Exception {
        return script(args);
    }

    @Override
    public JsonNode undoArgs(JsonNode args, String before, String after) throws Exception {
        return ScriptEdit.reverse(args, before, after);
    }

    private static String script(JsonNode args) throws Exception {
        Job<?, ?> found = Lookup.job(Args.requireString(args, "job"));
        found.checkPermission(Item.CONFIGURE);
        if (found instanceof WorkflowJob job && job.getDefinition() instanceof CpsFlowDefinition d) {
            return d.getScript();
        }
        throw new ToolException("'" + found.getFullName() + "' has no script written in Jenkins");
    }

    @Override
    public List<String> requestWords() {
        return List.of("modific", "cambi", "aggiung", "rimuov", "togli", "sostitu", "correggi", "sistem", "aggiorn",
                "change", "add", "remove", "replace", "edit", "modify", "fix", "update", "stage", "step", "script",
                "jenkinsfile", "pipeline");
    }

    @Override
    public String getName() {
        return "update_pipeline_script";
    }

    @Override
    public String getDescription() {
        return "Change the script of a Pipeline job written in Jenkins (Definition: Pipeline script) by replacing"
                + " one exact piece of it with new code. get_job_config shows the current script.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the Pipeline job", true)
                .string("find", "The exact text of the script to replace; it must appear exactly once", true)
                .string("replace", "The new code in its place", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    record Change(WorkflowJob job, CpsFlowDefinition definition, String after) {}

    static Change change(JsonNode args) throws Exception {
        Job<?, ?> found = Lookup.job(Args.requireString(args, "job"));
        if (!(found instanceof WorkflowJob job)) {
            throw new ToolException("'" + found.getFullName() + "' is not a Pipeline job");
        }
        job.checkPermission(Item.CONFIGURE);
        if (job.getDefinition() instanceof CpsScmFlowDefinition scm) {
            throw new ToolException("The Jenkinsfile of '" + job.getFullName() + "' is in its repository ("
                    + scm.getScriptPath() + "): it is changed there, with a commit. Show the user the change instead.");
        }
        if (!(job.getDefinition() instanceof CpsFlowDefinition definition)) {
            throw new ToolException("'" + job.getFullName() + "' has no script written in Jenkins to change");
        }
        String after;
        if (definition.getScript().isBlank()) {
            // Nothing to find in an empty script (created so before MajorDome wrote one): the new code is all of it.
            after = args.path("replace").asText("");
            if (after.isBlank()) {
                throw new ToolException("The script of '" + job.getFullName() + "' is empty: 'replace' must be the"
                        + " whole new Jenkinsfile");
            }
        } else {
            after = ScriptEdit.apply(definition.getScript(), args, "the script of '" + job.getFullName() + "'",
                    "get_job_config");
        }
        if (!after.isBlank()) { // undoing the change above empties the script again
            ScriptEdit.requireValid(after);
        }
        return new Change(job, definition, after);
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Change c = change(args);
        return Impact.append("Change the Pipeline script of '" + c.job().getFullName() + "':\n"
                + GetJobConfigTool.redact(UpdateJobConfigTool.diff(c.definition().getScript(), c.after())), c.job());
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Change c = change(args);
        c.job().setDefinition(new CpsFlowDefinition(c.after(), c.definition().isSandbox()));
        return "Pipeline script of '" + c.job().getFullName() + "' changed. It is used from the next build.";
    }
}
