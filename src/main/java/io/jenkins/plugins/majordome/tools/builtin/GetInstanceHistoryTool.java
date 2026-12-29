package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import io.jenkins.plugins.majordome.memory.InstanceHistory;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.util.Json;
import java.util.List;
import java.util.concurrent.TimeUnit;
import jenkins.model.Jenkins;

/**
 * What changed in Jenkins recently, newest first: jobs and nodes, plugins and core, global settings,
 * credentials (never their values). Changes of a job to who may read it, the rest to who may read the
 * system configuration.
 */
@Extension
public class GetInstanceHistoryTool extends ReadTool {

    static final int MAX_EVENTS = 40;

    @Override
    public String getName() {
        return "get_instance_history";
    }

    @Override
    public String getDescription() {
        return "What changed in Jenkins recently, and who did it: job and node configuration, plugin and core"
                + " updates, global settings, credentials (never their values). Use it when builds started failing"
                + " without a code change.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .integer("days", "How many days back (default 7, at most 90)", false)
                .string("job", "Only the changes of this job, and those of the whole instance", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        Integer d = Args.optInt(args, "days");
        int days = d == null ? 7 : Math.max(1, Math.min(InstanceHistory.MAX_AGE_DAYS, d));
        String job = Args.optString(args, "job");
        List<InstanceHistory.Event> events = InstanceHistory.get()
                .since(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days)).stream()
                .filter(e -> job == null || e.kind() != InstanceHistory.Kind.JOB || e.name().equals(job))
                .toList();
        ObjectNode out = Json.object();
        out.put("days", days);
        ArrayNode list = out.putArray("changes");
        for (int i = events.size() - 1; i >= 0 && list.size() < MAX_EVENTS; i--) {
            list.add(InstanceHistory.describe(events.get(i)));
        }
        if (events.size() > MAX_EVENTS) {
            out.put("note", (events.size() - MAX_EVENTS) + " older changes not shown");
        }
        if (events.isEmpty()) {
            out.put("note", "No change recorded in " + days + " days that you may see. MajorDome records changes"
                    + " from the day it was installed.");
        }
        return Json.write(out);
    }
}
