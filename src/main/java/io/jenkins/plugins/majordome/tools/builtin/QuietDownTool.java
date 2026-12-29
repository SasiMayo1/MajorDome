package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.util.List;
import java.util.Objects;
import jenkins.model.Jenkins;

/**
 * "Prepare for shutdown": Jenkins starts no new builds, the running ones finish, so it can be restarted or
 * maintained without killing work. Or the opposite, back to normal. Administrators only. It does not restart.
 */
@Extension
public class QuietDownTool extends WriteTool {

    @Override
    public boolean isRisky() {
        return true;
    }

    @Override
    public boolean isUndoable() {
        return true;
    }

    @Override
    public String snapshot(JsonNode args) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        return Jenkins.get().isQuietingDown() ? "quiet" : "normal";
    }

    @Override
    public JsonNode undoArgs(JsonNode args, String before, String after) {
        ObjectNode out = ((ObjectNode) args.deepCopy()).put("quiet", "quiet".equals(before));
        out.remove("reason");
        return out;
    }

    @Override
    public List<String> requestWords() {
        return List.of("quiet", "shutdown", "spegn", "riavv", "restart", "manutenz", "maintenance", "preparar",
                "prepare", "blocc", "sblocc", "nuove build", "new build", "annulla", "cancel", "normal");
    }

    @Override
    public String getName() {
        return "quiet_down";
    }

    @Override
    public String getDescription() {
        return "Prepare Jenkins for shutdown or maintenance (no new builds start, running builds finish), or"
                + " cancel it so builds start again. Does not restart Jenkins.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .bool("quiet", "true (the default) to stop starting new builds, false to go back to normal", false)
                .string("reason", "Why, shown to users on every page", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.ADMINISTER);
    }

    private static boolean check(JsonNode args) throws ToolException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        // Small models omit booleans: without it, the request is to prepare. The card shows which.
        boolean quiet = !args.path("quiet").isBoolean() || args.path("quiet").asBoolean();
        if (Jenkins.get().isQuietingDown() == quiet) {
            throw new ToolException(quiet
                    ? "Jenkins is already preparing for shutdown: no new builds start."
                    : "Jenkins is not preparing for shutdown: builds already start normally.");
        }
        return quiet;
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        if (check(args)) {
            String reason = Args.optString(args, "reason");
            int running = runningBuilds();
            return "Prepare Jenkins for shutdown: no new builds start, the " + running + " running build(s) finish"
                    + (reason == null ? "" : " (reason: " + reason + ")");
        }
        return "Cancel the shutdown preparation: builds start again";
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        if (check(args)) {
            String reason = Objects.requireNonNullElse(Args.optString(args, "reason"), "Requested via MajorDome");
            Jenkins.get().doQuietDown(false, 0, reason, false);
            return "Jenkins is preparing for shutdown: no new builds start; " + runningBuilds()
                    + " build(s) still running.";
        }
        Jenkins.get().doCancelQuietDown();
        return "Shutdown preparation cancelled: builds start again.";
    }

    private static int runningBuilds() {
        int n = 0;
        for (hudson.model.Computer c : Jenkins.get().getComputers()) {
            n += c.countBusy();
        }
        return n;
    }
}
