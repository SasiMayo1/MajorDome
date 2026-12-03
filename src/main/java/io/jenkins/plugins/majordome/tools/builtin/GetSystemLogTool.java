package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Redactor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;
import jenkins.model.Jenkins;

/**
 * The recent records of the Jenkins system log (Manage Jenkins → System Log → All Jenkins Logs), the most
 * serious first by default: what an administrator reads when "Jenkins is acting strange". Secrets redacted.
 */
@Extension
public class GetSystemLogTool extends ReadTool {

    static final int MAX_MESSAGE = 600;
    static final int STACK_LINES = 6;

    @Override
    public String getName() {
        return "get_system_log";
    }

    @Override
    public String getDescription() {
        return "Administrator view of the recent Jenkins system log (not a build log): warnings and errors of"
                + " Jenkins itself and its plugins, newest first.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("level", "Lowest level to list: SEVERE, WARNING (default) or INFO", false)
                .string("contains", "Only records whose logger or message contains this text", false)
                .integer("max", "Most records to return (default 20, at most 100)", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.SYSTEM_READ);
    }

    static Level level(String name) throws ToolException {
        if (name == null || name.isBlank()) {
            return Level.WARNING;
        }
        return switch (name.trim().toUpperCase(Locale.ROOT)) {
            case "SEVERE", "ERROR" -> Level.SEVERE;
            case "WARNING", "WARN" -> Level.WARNING;
            case "INFO" -> Level.INFO;
            default -> throw new ToolException("level must be SEVERE, WARNING or INFO");
        };
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);
        Level min = level(Args.optString(args, "level"));
        String contains = Args.optString(args, "contains");
        String needle = contains == null ? null : contains.toLowerCase(Locale.ROOT);
        int max = Args.intInRange(args, "max", 20, 1, 100);

        List<LogRecord> records = new ArrayList<>(Jenkins.logRecords); // newest first
        SimpleFormatter formatter = new SimpleFormatter();
        ObjectNode out = Json.object();
        ArrayNode list = out.putArray("records");
        int matching = 0;
        for (LogRecord r : records) {
            if (r.getLevel().intValue() < min.intValue()) {
                continue;
            }
            String message = formatter.formatMessage(r);
            String logger = r.getLoggerName() == null ? "" : r.getLoggerName();
            if (needle != null && !message.toLowerCase(Locale.ROOT).contains(needle)
                    && !logger.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            matching++;
            if (list.size() >= max) {
                continue;
            }
            ObjectNode o = list.addObject();
            o.put("time", Instant.ofEpochMilli(r.getMillis()).toString());
            o.put("level", r.getLevel().getName());
            o.put("logger", logger);
            o.put("message", shorten(Redactor.redact(message), MAX_MESSAGE));
            if (r.getThrown() != null) {
                o.put("exception", Redactor.redact(stack(r.getThrown())));
            }
        }
        out.put("matching", matching);
        if (matching > list.size()) {
            out.put("note", "Only the newest " + list.size() + " of " + matching + " matching records.");
        }
        return Json.write(out);
    }

    /** The exception and the first frames of it and of its root cause: enough to tell what failed where. */
    static String stack(Throwable t) {
        StringBuilder sb = new StringBuilder(t.toString());
        StackTraceElement[] frames = t.getStackTrace();
        for (int i = 0; i < Math.min(STACK_LINES, frames.length); i++) {
            sb.append("\n\tat ").append(frames[i]);
        }
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        if (root != t) {
            sb.append("\nCaused by: ").append(root);
        }
        return shorten(sb.toString(), MAX_MESSAGE * 2);
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
