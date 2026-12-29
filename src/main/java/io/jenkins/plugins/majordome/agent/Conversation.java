package io.jenkins.plugins.majordome.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.llm.ChatMessage;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Language;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * One user's conversation. Turns synchronize on the instance for their whole duration, so a user
 * cannot run two turns in parallel on the same model history. The transcript and the notes have their
 * own locks, so reading the transcript or confirming a proposal never waits for a running turn.
 */
public final class Conversation {

    static final int MAX_MESSAGES = 80;
    static final int MAX_TRANSCRIPT = 200;

    private final String userId;
    private String providerFingerprint;
    private final List<ChatMessage> messages = new ArrayList<>();
    private final List<TranscriptEntry> transcript = new ArrayList<>();
    /** Proposals of the running turn, not yet in the transcript. Guarded by {@code transcript}. */
    private final List<TranscriptEntry> staged = new ArrayList<>();
    /** Facts the model must learn on the next turn, e.g. outcomes of confirmed actions. */
    private final List<String> notes = new ArrayList<>();
    /** The language the user writes in, from the last message where it was clear. */
    private String language;
    /**
     * The job the tools worked on last, so that "build #2" in a later message has a job. Only in
     * memory: after a restart the model history starts again too. Guarded by the turn lock.
     */
    @CheckForNull
    private String focusJob;
    /**
     * Whether the model read text written by others (build logs, test output, commit messages, the system
     * log) in this conversation: a prompt injection there may have written the script it proposes next.
     * Stays set until the conversation is cleared, since the text stays in the history.
     */
    private volatile boolean readUntrusted;

    Conversation(String userId) {
        this.userId = userId;
    }

    public String getUserId() {
        return userId;
    }

    public List<TranscriptEntry> getTranscript() {
        synchronized (transcript) {
            return List.copyOf(transcript);
        }
    }

    List<ChatMessage> messages() {
        return messages;
    }

    void addTranscript(TranscriptEntry entry) {
        synchronized (transcript) {
            transcript.add(entry);
            if (transcript.size() > MAX_TRANSCRIPT) {
                transcript.subList(0, transcript.size() - MAX_TRANSCRIPT).clear();
            }
        }
    }

    /**
     * A proposal made by the running turn. It joins the transcript when the turn ends (after the reply
     * that explains it), but the user can already confirm it, so {@link #proposal} finds it meanwhile.
     */
    void stageProposal(TranscriptEntry entry) {
        synchronized (transcript) {
            staged.add(entry);
        }
    }

    /** Moves the proposals of the turn into the transcript, in order. */
    void postStagedProposals() {
        synchronized (transcript) {
            for (TranscriptEntry entry : staged) {
                addTranscript(entry);
            }
            staged.clear();
        }
    }

    Optional<TranscriptEntry> proposal(String actionId) {
        synchronized (transcript) {
            return Stream.concat(transcript.stream(), staged.stream())
                    .filter(e -> actionId.equals(e.getActionId()))
                    .findFirst();
        }
    }

    void addNote(String note) {
        synchronized (notes) {
            notes.add(note);
        }
    }

    List<String> drainNotes() {
        synchronized (notes) {
            List<String> out = List.copyOf(notes);
            notes.clear();
            return out;
        }
    }

    /** Clears the model history when the provider changed: native message copies are not portable. */
    void ensureProvider(String fingerprint) {
        if (providerFingerprint != null && !providerFingerprint.equals(fingerprint)) {
            messages.clear();
        }
        providerFingerprint = fingerprint;
    }

    /**
     * The user's language after {@code text}: the language of {@code text} when it is clear, otherwise
     * the one seen earlier ("ok", "sì" say little). Null if never clear. Called with the conversation locked.
     */
    @CheckForNull
    String updateLanguage(String text) {
        String detected = Language.detect(Language.userWords(text)); // not the language of a pasted log
        if (detected != null) {
            language = detected;
        }
        return language;
    }

    @CheckForNull
    String focusJob() {
        return focusJob;
    }

    void focusJob(@CheckForNull String job) {
        focusJob = job;
    }

    boolean hasReadUntrusted() {
        return readUntrusted;
    }

    void readUntrusted() {
        readUntrusted = true;
    }

    /** Called with the conversation locked, so no turn is running. */
    void clear() {
        language = null;
        focusJob = null;
        readUntrusted = false;
        messages.clear();
        synchronized (transcript) {
            transcript.clear();
            staged.clear();
        }
        synchronized (notes) {
            notes.clear();
        }
    }

    /**
     * Drops the oldest turns beyond {@link #MAX_MESSAGES}. Cuts only before a plain user message,
     * so a tool call is never separated from its result.
     */
    void trim() {
        if (messages.size() <= MAX_MESSAGES) {
            return;
        }
        int start = messages.size() - MAX_MESSAGES;
        while (start < messages.size() && !messages.get(start).isPlainUserText()) {
            start++;
        }
        if (start < messages.size()) {
            messages.subList(0, start).clear();
        }
    }

    @CheckForNull
    String getProviderFingerprint() {
        return providerFingerprint;
    }

    /** Serializes saves of this conversation, so an older snapshot never overwrites a newer one. */
    final Object saveLock = new Object();

    /**
     * What survives a restart: the transcript the user sees and their language. The model history does
     * not: it holds provider-native messages, and after a restart the model starts a fresh context.
     */
    ObjectNode toJson() {
        ObjectNode root = Json.object();
        root.put("format", FORMAT);
        root.put("user", userId);
        root.put("language", language);
        ArrayNode entries = root.putArray("transcript");
        synchronized (transcript) {
            for (TranscriptEntry e : transcript) {
                entries.add(e.toJson());
            }
            // Proposals of a running turn too: the user may confirm one before the turn ends.
            for (TranscriptEntry e : staged) {
                entries.add(e.toJson());
            }
        }
        return root;
    }

    /** Fills a new conversation from {@link #toJson()}. Entries that cannot be read are skipped. */
    void restore(JsonNode root) {
        language = root.hasNonNull("language") ? root.path("language").asText() : null;
        int restored = 0;
        synchronized (transcript) {
            for (JsonNode e : root.path("transcript")) {
                try {
                    transcript.add(TranscriptEntry.fromJson(e));
                    restored++;
                } catch (IllegalArgumentException ignored) {
                    // an entry kind or status from a newer version: skip it
                }
            }
            if (transcript.size() > MAX_TRANSCRIPT) {
                transcript.subList(0, transcript.size() - MAX_TRANSCRIPT).clear();
            }
        }
        if (restored > 0) {
            addNote("Jenkins restarted since the earlier messages of this conversation. The user still sees"
                    + " them, but you do not: if they refer to something said before, ask them to repeat it"
                    + " or look it up again with the tools.");
        }
    }

    static final int FORMAT = 1;
}
