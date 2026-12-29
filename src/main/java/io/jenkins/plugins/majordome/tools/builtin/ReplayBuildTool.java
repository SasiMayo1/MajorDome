package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Queue;
import hudson.model.Run;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.util.List;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.replay.ReplayAction;

/**
 * Replay: runs a Pipeline build again with a changed script, without changing the job or the repository. The
 * way to try a fix ("add a timeout to the Deploy stage") before committing it. Needs Run/Replay, checked by
 * Jenkins as on the Replay page.
 */
@Extension(optional = true)
public class ReplayBuildTool extends WriteTool {

    @Override
    public boolean isRisky() {
        return true;
    }

    @Override
    public List<String> requestWords() {
        return List.of("replay", "rigioc", "riesegu", "rilanc", "prova", "try", "test", "rerun", "re-run",
                "modific", "cambi", "change", "fix", "correggi");
    }

    @Override
    public String getName() {
        return "replay_build";
    }

    @Override
    public String getDescription() {
        return "Replay a Pipeline build with one exact piece of its script replaced by new code, to try a change"
                + " without committing it. The job and its repository do not change.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the Pipeline job", true)
                .integer("build", "Build number to replay (default: the last build)", false)
                .string("find", "The exact text of the build's script to replace; it must appear exactly once", true)
                .string("replace", "The new code in its place", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    record Replay(Run<?, ?> run, ReplayAction action, String before, String after) {}

    static Replay replay(JsonNode args) throws Exception {
        Run<?, ?> run = Lookup.run(Lookup.job(Args.requireString(args, "job")), Args.optInt(args, "build"));
        ReplayAction action = run.getAction(ReplayAction.class);
        if (action == null) {
            throw new ToolException(run.getFullDisplayName() + " is not a Pipeline build: it cannot be replayed");
        }
        run.getParent().checkPermission(ReplayAction.REPLAY);
        if (!action.isEnabled()) {
            throw new ToolException(run.getFullDisplayName() + " cannot be replayed: it is still running, its"
                    + " script was not kept, or its script is outside the sandbox and only administrators replay it");
        }
        String before = action.getOriginalScript();
        String after = ScriptEdit.apply(before, args, "the script of " + run.getFullDisplayName(), "get_job_config");
        ScriptEdit.requireValid(after);
        return new Replay(run, action, before, after);
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Replay r = replay(args);
        return "Replay " + r.run().getFullDisplayName() + " with this change (the job does not change):\n"
                + GetJobConfigTool.redact(UpdateJobConfigTool.diff(r.before(), r.after()));
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Replay r = replay(args);
        Queue.Item item = r.action().run2(r.after(), r.action().getOriginalLoadedScripts());
        if (item == null) {
            throw new ToolException("Jenkins did not queue the replay of " + r.run().getFullDisplayName());
        }
        return "Replay of " + r.run().getFullDisplayName() + " queued. Its result is in the next build.";
    }
}
