package io.jenkins.plugins.majordome.tools.builtin;

import hudson.model.AbstractProject;
import hudson.model.Item;
import hudson.model.Job;
import hudson.model.Queue;
import hudson.model.Run;
import hudson.triggers.Trigger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import jenkins.model.Jenkins;
import jenkins.model.ParameterizedJobMixIn;
import jenkins.triggers.ReverseBuildTrigger;

/**
 * What else a change to a job touches, for the card the user confirms: its builds running or waiting now, and
 * the jobs that start when it finishes. Confirmations given without reading are the risk; a line that names
 * the jobs downstream is read. Only the jobs the user may read are named.
 */
final class Impact {

    private Impact() {}

    static final int MAX_JOBS_SCANNED = 5000;
    static final int MAX_NAMED = 10;
    static final int MAX_BUILDS_LOOKED_AT = 20;

    /** "Running now: 1 build. Waiting in the queue: 1. Jobs started after it: deploy, smoke.", or empty. */
    static String of(Job<?, ?> job) {
        List<String> parts = new ArrayList<>();
        int running = 0;
        int looked = 0;
        for (Run<?, ?> r : job.getBuilds()) {
            if (++looked > MAX_BUILDS_LOOKED_AT) {
                break;
            }
            if (r.isBuilding()) {
                running++;
            }
        }
        if (running > 0) {
            parts.add("Running now: " + running + (running == 1 ? " build" : " builds") + ".");
        }
        if (job instanceof Queue.Task task) {
            int queued = Jenkins.get().getQueue().getItems(task).size();
            if (queued > 0) {
                parts.add("Waiting in the queue: " + queued + ".");
            }
        }
        Set<String> downstream = downstream(job);
        if (!downstream.isEmpty()) {
            List<String> names = new ArrayList<>(downstream);
            String shown = String.join(", ", names.subList(0, Math.min(MAX_NAMED, names.size())));
            parts.add("Jobs started after it: " + shown + (names.size() > MAX_NAMED ? " and " + (names.size() - MAX_NAMED)
                    + " more" : "") + ".");
        }
        return String.join(" ", parts);
    }

    /** The preview with the impact on its own line, when there is one. */
    static String append(String preview, Job<?, ?> job) {
        String impact = of(job);
        return impact.isEmpty() ? preview : preview + "\n" + impact;
    }

    /** Jobs that start after {@code job}: the dependency graph of Freestyle jobs, and "upstream" triggers of Pipelines. */
    static Set<String> downstream(Job<?, ?> job) {
        Set<String> out = new LinkedHashSet<>();
        if (job instanceof AbstractProject<?, ?> p) {
            for (AbstractProject<?, ?> d : p.getDownstreamProjects()) {
                if (d.hasPermission(Item.READ)) {
                    out.add(d.getFullName());
                }
            }
        }
        int scanned = 0;
        for (Job<?, ?> other : Jenkins.get().allItems(Job.class)) {
            if (++scanned > MAX_JOBS_SCANNED) {
                break;
            }
            if (other == job || other instanceof AbstractProject || !(other instanceof ParameterizedJobMixIn.ParameterizedJob<?, ?> pj)) {
                continue; // Freestyle jobs are in the dependency graph already
            }
            for (Trigger<?> t : pj.getTriggers().values()) {
                if (t instanceof ReverseBuildTrigger rbt && names(rbt.getUpstreamProjects(), other, job)) {
                    out.add(other.getFullName());
                }
            }
        }
        return out;
    }

    /** Whether the comma-separated {@code upstream} of {@code owner} names {@code job}. */
    private static boolean names(String upstream, Job<?, ?> owner, Job<?, ?> job) {
        for (String name : upstream.split(",")) {
            String n = name.strip();
            if (!n.isEmpty() && Jenkins.get().getItem(n, owner.getParent(), Job.class) == job) {
                return true;
            }
        }
        return false;
    }
}
