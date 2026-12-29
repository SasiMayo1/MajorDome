package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.PluginWrapper;
import hudson.model.Descriptor;
import hudson.model.Item;
import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.UpdateSite;
import io.jenkins.plugins.majordome.memory.InstanceHistory;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;

/**
 * Before updating a plugin: which jobs use it (elements of their configuration and Pipeline steps it provides),
 * which installed plugins depend on it, the Jenkins version and the other updates it needs, published security
 * warnings, where its release notes are. After an update MajorDome recorded: the failures of those jobs in the
 * week before and after. Chains of plugin dependencies are the most frequent complaint about Jenkins.
 */
@Extension
public class CheckPluginUpdateTool extends ReadTool {

    static final int MAX_JOBS_SCANNED = 5_000;
    static final int MAX_JOBS_NAMED = 30;
    static final int MAX_JOBS_COMPARED = 20;
    static final long WEEK_MS = TimeUnit.DAYS.toMillis(7);

    @Override
    public String getName() {
        return "check_plugin_update";
    }

    @Override
    public String getDescription() {
        return "Before or after updating a plugin: the jobs that use it, the plugins that depend on it, the Jenkins"
                + " version and other updates it needs, security warnings, and, after an update, how those jobs"
                + " did before and after it.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("plugin", "Short name of the plugin, as list_plugins shows it (e.g. 'git')", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.SYSTEM_READ);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        Jenkins jenkins = Jenkins.get();
        jenkins.checkPermission(Jenkins.SYSTEM_READ);
        String name = Args.requireString(args, "plugin").trim();
        PluginWrapper installed = jenkins.getPluginManager().getPlugin(name);
        if (installed == null) {
            throw new ToolException("Plugin '" + name + "' is not installed. Use list_plugins for the short names.");
        }
        ObjectNode out = Json.object();
        out.put("plugin", name);
        out.put("installed", installed.getVersion());
        UpdateSite.Plugin update = installed.getUpdateInfo();
        if (update == null) {
            out.put("update", "none available (as of the last check of the update sites by Jenkins)");
        } else {
            out.put("update", update.version);
            out.put("requiresJenkins", update.requiredCore);
            if (update.isForNewerHudson()) {
                out.put("blocked", "needs Jenkins " + update.requiredCore + ", this one is " + Jenkins.VERSION
                        + ": update Jenkins first");
            }
            ArrayNode needed = out.putArray("alsoUpdatedOrInstalled");
            update.getNeededDependencies().forEach(p -> needed.add(p.name + " " + p.version));
            if (SecurityWarnings.appliesTo(name, update.version)) {
                out.put("securityWarning", "the new version has published security warnings");
            }
        }
        if (SecurityWarnings.applicable().stream().anyMatch(w -> w.component().equals(name))) {
            out.put("securityWarningNow", "the installed version has published security warnings: updating fixes them"
                    + " if the new version has none");
        }
        out.put("releaseNotes", "https://plugins.jenkins.io/" + name + "/releases/");
        ArrayNode dependents = out.putArray("pluginsThatDependOnIt");
        installed.getDependents().stream().sorted().forEach(dependents::add);

        Usage usage = usage(name);
        ArrayNode jobs = out.putArray("jobsUsingIt");
        usage.jobs().stream().limit(MAX_JOBS_NAMED).forEach(j -> jobs.add(j.getFullName()));
        if (usage.jobs().size() > MAX_JOBS_NAMED) {
            out.put("moreJobs", usage.jobs().size() - MAX_JOBS_NAMED);
        }
        if (usage.unknown() > 0) {
            out.put("notChecked", usage.unknown() + " job(s) whose configuration you may not read, or whose"
                    + " Jenkinsfile is in a repository: they may use it too");
        }
        lastUpdate(name, usage.jobs(), out);
        return Json.write(out);
    }

    record Usage(List<Job<?, ?>> jobs, int unknown) {}

    /** Jobs whose config.xml has an element of the plugin ({@code plugin="git@5.0"}) or calls one of its steps. */
    static Usage usage(String plugin) {
        Pattern marker = Pattern.compile("plugin=\"" + Pattern.quote(plugin) + "@");
        Pattern steps = stepsOf(plugin);
        List<Job<?, ?>> jobs = new ArrayList<>();
        int unknown = 0;
        int scanned = 0;
        for (Job<?, ?> job : Jenkins.get().allItems(Job.class)) {
            if (++scanned > MAX_JOBS_SCANNED) {
                break;
            }
            if (!job.hasPermission(Item.EXTENDED_READ)) {
                unknown++;
                continue;
            }
            String xml;
            try {
                xml = job.getConfigFile().asString();
            } catch (IOException e) {
                unknown++;
                continue;
            }
            if (marker.matcher(xml).find() || (steps != null && xml.contains("<script>") && steps.matcher(xml).find())) {
                jobs.add(job);
            } else if (xml.contains("CpsScmFlowDefinition")) {
                unknown++; // its Jenkinsfile is in the repository
            }
        }
        return new Usage(jobs, unknown);
    }

    /**
     * The Pipeline steps the plugin provides, as a pattern for a call ({@code checkout(}, {@code git url:}), or
     * null. Found by name among the step descriptors, so that this class does not link against Pipeline.
     */
    @edu.umd.cs.findbugs.annotations.CheckForNull
    static Pattern stepsOf(String plugin) {
        List<String> names = new ArrayList<>();
        for (Descriptor<?> d : Jenkins.get().getExtensionList(Descriptor.class)) {
            if (!isStepDescriptor(d.getClass())) {
                continue;
            }
            PluginWrapper owner = Jenkins.get().getPluginManager().whichPlugin(d.getClass());
            if (owner == null || !owner.getShortName().equals(plugin)) {
                continue;
            }
            try {
                Object fn = d.getClass().getMethod("getFunctionName").invoke(d);
                if (fn instanceof String s && !s.isBlank()) {
                    names.add(Pattern.quote(s));
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                // not a step after all
            }
        }
        return names.isEmpty() ? null
                // In config.xml the script is escaped: junit &apos;r.xml&apos;
                : Pattern.compile("(?<![\\w.])(" + String.join("|", names) + ")\\s*(\\(|\\{|'|\"|&apos;|&quot;|\\w+\\s*:)");
    }

    private static boolean isStepDescriptor(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (k.getName().equals("org.jenkinsci.plugins.workflow.steps.StepDescriptor")) {
                return true;
            }
        }
        return false;
    }

    /** After an update MajorDome recorded: how the jobs using the plugin did the week before and after. */
    private static void lastUpdate(String plugin, List<Job<?, ?>> jobs, ObjectNode out) {
        InstanceHistory.Event last = null;
        for (InstanceHistory.Event e : InstanceHistory.get().since(0)) {
            if (e.kind() == InstanceHistory.Kind.PLUGIN && e.name().equals(plugin)) {
                last = e;
            }
        }
        if (last == null) {
            return;
        }
        ObjectNode u = out.putObject("lastUpdate");
        u.put("change", InstanceHistory.describe(last));
        long at = last.time();
        int[] before = new int[2];
        int[] after = new int[2];
        ArrayNode worse = u.putArray("jobsFailingMoreSince");
        for (Job<?, ?> job : jobs.subList(0, Math.min(MAX_JOBS_COMPARED, jobs.size()))) {
            int[] b = new int[2];
            int[] a = new int[2];
            for (Run<?, ?> r : job.getBuilds().limit(200)) {
                long t = r.getStartTimeInMillis();
                if (t < at - WEEK_MS) {
                    break;
                }
                if (r.isBuilding()) {
                    continue;
                }
                int[] side = t < at ? b : t < at + WEEK_MS ? a : null;
                if (side != null) {
                    side[0]++;
                    Result result = r.getResult();
                    if (result != null && result.isWorseThan(Result.SUCCESS)) {
                        side[1]++;
                    }
                }
            }
            before[0] += b[0];
            before[1] += b[1];
            after[0] += a[0];
            after[1] += a[1];
            if (a[0] > 0 && rate(a) > rate(b) + 0.25) {
                worse.add(job.getFullName() + ": " + b[1] + "/" + b[0] + " failed the week before, " + a[1] + "/"
                        + a[0] + " since");
            }
        }
        u.put("buildsFailedWeekBefore", before[1] + "/" + before[0]);
        u.put("buildsFailedSince", after[1] + "/" + after[0]);
    }

    private static double rate(int[] counts) {
        return counts[0] == 0 ? 0 : (double) counts[1] / counts[0];
    }
}
