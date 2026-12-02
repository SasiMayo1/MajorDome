package io.jenkins.plugins.majordome.agent;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.llm.ChatMessage;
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
        String detected = Language.detect(text);
        if (detected != null) {
            language = detected;
        }
        return language;
    }

    /** Called with the conversation locked, so no turn is running. */
    void clear() {
        language = null;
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
}
