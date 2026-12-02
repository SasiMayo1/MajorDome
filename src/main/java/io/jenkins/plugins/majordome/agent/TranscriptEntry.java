package io.jenkins.plugins.majordome.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.util.Json;

/** What the chat UI shows. Separate from the model history, which also holds tool traffic. */
public final class TranscriptEntry {

    public enum Kind {
        USER,
        ASSISTANT,
        PROPOSAL,
        ERROR
    }

    public enum Status {
        PENDING,
        AWAITING_APPROVAL,
        EXECUTED,
        FAILED,
        REJECTED,
        EXPIRED
    }

    private final Kind kind;
    private final String text;
    private final String actionId;
    private final String toolName;
    private volatile Status status;
    private volatile String result;

    private TranscriptEntry(Kind kind, String text, String actionId, String toolName, Status status) {
        this.kind = kind;
        this.text = text;
        this.actionId = actionId;
        this.toolName = toolName;
        this.status = status;
    }

    public static TranscriptEntry user(String text) {
        return new TranscriptEntry(Kind.USER, text, null, null, null);
    }

    public static TranscriptEntry assistant(String text) {
        return new TranscriptEntry(Kind.ASSISTANT, text, null, null, null);
    }

    public static TranscriptEntry error(String text) {
        return new TranscriptEntry(Kind.ERROR, text, null, null, null);
    }

    public static TranscriptEntry proposal(String actionId, String toolName, String preview) {
        return new TranscriptEntry(Kind.PROPOSAL, preview, actionId, toolName, Status.PENDING);
    }

    public Kind getKind() {
        return kind;
    }

    public String getText() {
        return text;
    }

    @CheckForNull
    public String getActionId() {
        return actionId;
    }

    @CheckForNull
    public String getToolName() {
        return toolName;
    }

    @CheckForNull
    public Status getStatus() {
        return status;
    }

    @CheckForNull
    public String getResult() {
        return result;
    }

    void resolve(Status status, @CheckForNull String result) {
        this.status = status;
        this.result = result;
    }

    /** The saved form, read back by {@link #fromJson}. */
    ObjectNode toJson() {
        ObjectNode o = Json.object();
        o.put("kind", kind.name());
        o.put("text", text);
        if (actionId != null) {
            o.put("actionId", actionId);
            o.put("tool", toolName);
            Status s = status;
            o.put("status", s == null ? null : s.name());
            o.put("result", result);
        }
        return o;
    }

    /**
     * An entry saved before a restart. Pending actions and approval requests live in memory only, so a
     * proposal that was still waiting for confirmation or approval comes back expired.
     */
    static TranscriptEntry fromJson(JsonNode o) {
        Kind kind = Kind.valueOf(o.path("kind").asText());
        String text = o.path("text").asText("");
        if (kind != Kind.PROPOSAL) {
            return new TranscriptEntry(kind, text, null, null, null);
        }
        Status status = o.hasNonNull("status") ? Status.valueOf(o.path("status").asText()) : Status.EXPIRED;
        TranscriptEntry entry = new TranscriptEntry(
                kind, text, o.path("actionId").asText(null), o.path("tool").asText(null), status);
        if (status == Status.PENDING) {
            entry.resolve(Status.EXPIRED, "Not confirmed before Jenkins restarted. Ask again if it is still needed.");
        } else if (status == Status.AWAITING_APPROVAL) {
            entry.resolve(Status.EXPIRED, "Not approved before Jenkins restarted. Ask again if it is still needed.");
        } else {
            entry.result = o.hasNonNull("result") ? o.path("result").asText() : null;
        }
        return entry;
    }
}
