package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.Item;
import hudson.model.Job;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Text;
import java.io.IOException;
import java.util.Locale;
import jenkins.model.Jenkins;

/**
 * The jobs whose configuration mentions a text: a credential id, a step or plugin, a repository URL, an agent
 * label. A question administrators otherwise answer with a Script Console loop. Only jobs whose configuration
 * the user may read (Job/ExtendedRead) are searched, and each match shows its line with secrets redacted.
 */
@Extension
public class FindJobsUsingTool extends ReadTool {

    static final int MAX_JOBS_SCANNED = 5_000;
    static final int MAX_RESULTS = 50;
    static final int MAX_LINE_CHARS = 200;

    @Override
    public String getName() {
        return "find_jobs_using";
    }

    @Override
    public String getDescription() {
        return "Find the jobs whose configuration contains a text: a credential id, a step or plugin name, a"
                + " repository URL, an agent label. Shows the first matching line of each.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object().string("text", "Text to look for, case-insensitive (at least 3 characters)", true).build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        String text = Args.requireString(args, "text").strip();
        if (text.length() < 3) {
            throw new ToolException("Argument 'text' needs at least 3 characters");
        }
        String needle = text.toLowerCase(Locale.ROOT);
        ObjectNode out = Json.object();
        out.put("text", text);
        ArrayNode jobs = out.putArray("jobs");
        int scanned = 0;
        int readable = 0;
        int matches = 0;
        for (Job<?, ?> job : Jenkins.get().allItems(Job.class)) {
            if (++scanned > MAX_JOBS_SCANNED) {
                out.put("note", "Only the first " + MAX_JOBS_SCANNED + " jobs were searched.");
                break;
            }
            if (!job.hasPermission(Item.EXTENDED_READ)) {
                continue;
            }
            readable++;
            String xml;
            try {
                xml = job.getConfigFile().asString();
            } catch (IOException e) {
                continue;
            }
            String line = firstLine(xml, needle);
            if (line == null) {
                continue;
            }
            matches++;
            if (jobs.size() < MAX_RESULTS) {
                jobs.addObject().put("job", job.getFullName())
                        .put("line", Text.truncate(GetJobConfigTool.redact(line), MAX_LINE_CHARS));
            }
        }
        out.put("jobsSearched", readable);
        out.put("matching", matches);
        if (matches > jobs.size()) {
            out.put("truncated", matches - jobs.size());
        }
        if (readable == 0) {
            out.put("note", "No job configuration is readable with your permissions (Job/ExtendedRead).");
        }
        return Json.write(out);
    }

    /** The first line of {@code xml} containing {@code needle} (lower case), trimmed; null when none does. */
    static String firstLine(String xml, String needle) {
        for (String line : xml.split("\\R")) {
            if (line.toLowerCase(Locale.ROOT).contains(needle)) {
                return line.strip();
            }
        }
        return null;
    }
}
