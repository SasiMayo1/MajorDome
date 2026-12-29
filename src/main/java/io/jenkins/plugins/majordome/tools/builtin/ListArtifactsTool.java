package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.Functions;
import hudson.model.Job;
import hudson.model.Run;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.List;
import java.util.Locale;
import jenkins.model.Jenkins;

/** Names, sizes and links of the archived artifacts of a build. Never their content. */
@Extension
public class ListArtifactsTool extends ReadTool {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;
    /** Upper bound on artifacts scanned when filtering by name. */
    static final int MAX_SCANNED = 5_000;

    @Override
    public String getName() {
        return "list_artifacts";
    }

    @Override
    public String getDescription() {
        return "List the artifacts archived by a build: path, size and a link the user can open."
                + " Optionally filter by path. Defaults to the last build.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the job", true)
                .integer("number", "Build number; omit for the last build", false)
                .string("path", "Only artifacts whose path contains this text (case-insensitive)", false)
                .integer("limit", "Maximum artifacts to list (default 50, max 200)", false)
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
        // Same rule as the build's artifact page: the Artifacts permission applies only when enabled.
        if (Functions.isArtifactsPermissionEnabled() && !run.hasPermission(Run.ARTIFACTS)) {
            throw new ToolException("You do not have permission to see the artifacts of this build");
        }
        String path = Args.optString(args, "path");
        String needle = path == null ? null : path.toLowerCase(Locale.ROOT);
        int limit = Args.intInRange(args, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT);

        ObjectNode out = Json.object();
        out.put("job", job.getFullName());
        out.put("number", run.getNumber());
        // Absolute when the root URL is configured; otherwise relative to the Jenkins root.
        String rootUrl = Jenkins.get().getRootUrl();
        String base = (rootUrl == null ? "" : rootUrl) + run.getUrl() + "artifact/";
        List<? extends Run<?, ?>.Artifact> artifacts = run.getArtifactsUpTo(MAX_SCANNED);
        ArrayNode list = out.putArray("artifacts");
        int matched = 0;
        for (Run<?, ?>.Artifact a : artifacts) {
            if (needle != null && !a.relativePath.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            matched++;
            if (list.size() < limit) {
                list.addObject()
                        .put("path", a.relativePath)
                        .put("sizeBytes", a.getFileSize())
                        .put("url", base + a.getHref());
            }
        }
        out.put("matching", matched);
        if (matched > list.size()) {
            out.put("truncated", matched - list.size());
        }
        if (artifacts.size() >= MAX_SCANNED) {
            out.put("note", "Only the first " + MAX_SCANNED + " artifacts were scanned.");
        }
        if (artifacts.isEmpty()) {
            out.put("note", run.isBuilding() ? "The build is still running." : "This build archived no artifacts.");
        }
        return Json.write(out);
    }
}
