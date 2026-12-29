package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.AbstractItem;
import hudson.model.Item;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.xml.transform.stream.StreamSource;
import jenkins.model.Jenkins;

/**
 * Replaces one exact piece of a job's config.xml with another: small, reviewable changes ("build every
 * night", "keep 10 builds", "branch develop") instead of a whole new file a small model would get wrong.
 * The confirmation card shows the change as a diff of the lines it touches. Needs Job/Configure.
 */
@Extension
public class UpdateJobConfigTool extends WriteTool {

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
        return item(args).getConfigFile().asString();
    }

    @Override
    public JsonNode undoArgs(JsonNode args, String before, String after) throws Exception {
        return ScriptEdit.reverse(args, before, after);
    }

    private static AbstractItem item(JsonNode args) throws Exception {
        return GetJobConfigTool.configurable(Lookup.job(Args.requireString(args, "job")), Item.CONFIGURE);
    }

    static final int CONTEXT_LINES = 2;
    static final int MAX_DIFF_LINES = 60;

    @Override
    public List<String> requestWords() {
        return List.of("configur", "modific", "cambi", "imposta", "aggiung", "rimuov", "togli", "sostitu",
                "change", "set", "add", "remove", "replace", "edit", "modify", "trigger", "cron", "schedul",
                "branch", "parametr", "parameter", "conserv", "keep", "discard", "timeout");
    }

    @Override
    public String getName() {
        return "update_job_config";
    }

    @Override
    public String getDescription() {
        return "Change a job's config.xml by replacing one exact piece of it (copied from get_job_config) with"
                + " new XML. Use it only for a change the user asked for.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("job", "Full name of the job", true)
                .string("find", "The exact text of config.xml to replace, as get_job_config shows it; it must"
                        + " appear exactly once", true)
                .string("replace", "The new text in its place", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    record Change(AbstractItem item, String before, String after) {}

    static Change change(JsonNode args) throws Exception {
        AbstractItem item = GetJobConfigTool.configurable(Lookup.job(Args.requireString(args, "job")), Item.CONFIGURE);
        String before = item.getConfigFile().asString();
        String after = ScriptEdit.apply(before, args, "the configuration of '" + item.getFullName() + "'",
                "get_job_config");
        return new Change(item, before, after);
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Change c = change(args);
        String preview = "Change the configuration of '" + c.item().getFullName() + "':\n"
                + GetJobConfigTool.redact(diff(c.before(), c.after()));
        return c.item() instanceof hudson.model.Job<?, ?> job ? Impact.append(preview, job) : preview;
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Change c = change(args);
        try {
            c.item().updateByXml(new StreamSource(new ByteArrayInputStream(c.after().getBytes(StandardCharsets.UTF_8))));
        } catch (java.io.IOException | RuntimeException e) {
            // updateByXml keeps the old configuration when the new one does not load.
            throw new ToolException("Jenkins did not accept the new configuration, nothing changed: " + e.getMessage());
        }
        return "Configuration of '" + c.item().getFullName() + "' changed.";
    }

    /**
     * The lines that differ, as "- old" / "+ new", with a little unchanged context around them. Both texts
     * differ in one place only (one replacement), so a common prefix and suffix are enough.
     */
    static String diff(String before, String after) {
        String[] a = before.split("\n", -1);
        String[] b = after.split("\n", -1);
        int start = 0;
        while (start < a.length && start < b.length && a[start].equals(b[start])) {
            start++;
        }
        int endA = a.length - 1;
        int endB = b.length - 1;
        while (endA >= start && endB >= start && a[endA].equals(b[endB])) {
            endA--;
            endB--;
        }
        StringBuilder sb = new StringBuilder();
        int lines = 0;
        for (int i = Math.max(0, start - CONTEXT_LINES); i < start; i++) {
            sb.append("  ").append(a[i].strip()).append('\n');
        }
        for (int i = start; i <= endA && lines < MAX_DIFF_LINES; i++, lines++) {
            sb.append("- ").append(a[i].strip()).append('\n');
        }
        for (int i = start; i <= endB && lines < MAX_DIFF_LINES; i++, lines++) {
            sb.append("+ ").append(b[i].strip()).append('\n');
        }
        if (lines >= MAX_DIFF_LINES) {
            sb.append("  … (longer change, cut here)\n");
        }
        for (int i = endA + 1; i < Math.min(a.length, endA + 1 + CONTEXT_LINES); i++) {
            sb.append("  ").append(a[i].strip()).append('\n');
        }
        return sb.toString().stripTrailing();
    }
}
