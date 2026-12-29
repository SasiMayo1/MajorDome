package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import hudson.scm.ChangeLogSet;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Text;
import java.time.Instant;
import java.util.List;
import jenkins.model.Jenkins;
import jenkins.scm.RunWithSCM;

/** The SCM changes (commits) that went into one build or a range of recent builds. */
@Extension
public class GetChangesTool extends ReadTool {

    static final int MAX_BUILDS = 20;
    static final int MAX_COMMITS = 60;
    static final int MAX_PATHS_PER_COMMIT = 15;

    @Override
    public String getName() {
        return "get_changes";
    }

    @Override
    public String getDescription() {
        return "Get the SCM changes (commits: id, author, date, message, changed files) that went into a build,"
                + " or into the last few builds ending at it. Defaults to the last build.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the job", true)
                .integer("number", "Build number; omit for the last build", false)
                .integer("builds", "How many builds to cover, going back from that build (default 1, max 20)", false)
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
        int builds = Args.intInRange(args, "builds", 1, 1, MAX_BUILDS);

        ObjectNode out = Json.object();
        out.put("job", job.getFullName());
        if (!(run instanceof RunWithSCM<?, ?>)) {
            out.put("changes", "This kind of job does not record SCM changes.");
            return Json.write(out);
        }
        ArrayNode list = out.putArray("builds");
        int commits = 0;
        int omitted = 0;
        Run<?, ?> r = run;
        for (int i = 0; i < builds && r != null; i++, r = r.getPreviousBuild()) {
            ObjectNode b = list.addObject();
            b.put("number", r.getNumber());
            Result result = r.getResult();
            b.put("result", result == null ? null : result.toString());
            ArrayNode changes = b.putArray("commits");
            for (ChangeLogSet<? extends ChangeLogSet.Entry> set : changeSets(r)) {
                for (ChangeLogSet.Entry entry : set) {
                    if (commits >= MAX_COMMITS) {
                        omitted++;
                        continue;
                    }
                    commits++;
                    changes.add(commit(entry));
                }
            }
        }
        if (omitted > 0) {
            out.put("commitsOmitted", omitted);
        }
        if (commits == 0) {
            out.put("note", "No SCM changes were recorded in these builds (no new commits, or the job does not use SCM).");
        }
        return Json.write(out);
    }

    private static List<? extends ChangeLogSet<? extends ChangeLogSet.Entry>> changeSets(Run<?, ?> run) {
        return run instanceof RunWithSCM<?, ?> withScm ? withScm.getChangeSets() : List.of();
    }

    private static ObjectNode commit(ChangeLogSet.Entry entry) {
        ObjectNode c = Json.object();
        c.put("commit", entry.getCommitId());
        c.put("author", entry.getAuthor().getFullName());
        long ts = entry.getTimestamp();
        if (ts > 0) {
            c.put("date", Instant.ofEpochMilli(ts).toString());
        }
        c.put("message", Text.truncate(entry.getMsg(), 500));
        ArrayNode files = c.putArray("files");
        int total = 0;
        try {
            for (ChangeLogSet.AffectedFile file : entry.getAffectedFiles()) {
                if (++total <= MAX_PATHS_PER_COMMIT) {
                    files.add((file.getEditType() == null ? "" : file.getEditType().getName() + " ") + file.getPath());
                }
            }
        } catch (UnsupportedOperationException e) {
            // Older SCM plugins only implement the plain path list.
            for (String path : entry.getAffectedPaths()) {
                if (++total <= MAX_PATHS_PER_COMMIT) {
                    files.add(path);
                }
            }
        }
        if (total > MAX_PATHS_PER_COMMIT) {
            c.put("filesOmitted", total - MAX_PATHS_PER_COMMIT);
        }
        return c;
    }
}
