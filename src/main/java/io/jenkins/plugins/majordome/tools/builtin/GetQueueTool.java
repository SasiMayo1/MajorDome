package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Queue;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.util.Json;
import java.time.Instant;
import jenkins.model.Jenkins;

@Extension
public class GetQueueTool extends ReadTool {

    @Override
    public String getName() {
        return "get_queue";
    }

    @Override
    public String getDescription() {
        return "List builds waiting in the queue and why each one is waiting (e.g. no free executor,"
                + " waiting for a label, blocked by another build), and running builds that take much longer"
                + " than usual (possibly hung).";
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    @Override
    public String execute(JsonNode args) {
        ObjectNode out = Json.object();
        ArrayNode items = out.putArray("items");
        // Queue.getItems() only returns items the current user can see.
        for (Queue.Item item : Jenkins.get().getQueue().getItems()) {
            ObjectNode i = items.addObject();
            i.put("id", item.getId());
            i.put("task", item.task.getFullDisplayName());
            i.put("why", item.getWhy());
            i.put("inQueueSince", Instant.ofEpochMilli(item.getInQueueSince()).toString());
            i.put("stuck", item.isStuck());
            i.put("blocked", item.isBlocked());
        }
        ArrayNode longRunning = out.putArray("runningMuchLongerThanUsual");
        long now = System.currentTimeMillis();
        for (hudson.model.Computer computer : Jenkins.get().getComputers()) {
            java.util.List<hudson.model.Executor> executors = new java.util.ArrayList<>(computer.getExecutors());
            executors.addAll(computer.getOneOffExecutors());
            for (hudson.model.Executor executor : executors) {
                if (!(executor.getCurrentExecutable() instanceof hudson.model.Run<?, ?> run)
                        || !run.getParent().hasPermission(hudson.model.Item.READ)) {
                    continue;
                }
                long running = now - run.getStartTimeInMillis();
                long usual = run.getEstimatedDuration();
                if (isMuchLonger(running, usual)) {
                    ObjectNode r = longRunning.addObject();
                    r.put("job", run.getParent().getFullName());
                    r.put("number", run.getNumber());
                    r.put("runningMinutes", running / 60_000);
                    if (usual > 0) {
                        r.put("usuallyMinutes", Math.max(1, usual / 60_000));
                    }
                }
            }
        }
        return Json.write(out);
    }

    /**
     * Three times its usual duration and half an hour more, or six hours when there is no usual duration
     * (no earlier successful build).
     */
    static boolean isMuchLonger(long runningMs, long usualMs) {
        return usualMs > 0 ? runningMs > 3 * usualMs && runningMs - usualMs > 30 * 60_000L : runningMs > 6 * 3_600_000L;
    }
}
