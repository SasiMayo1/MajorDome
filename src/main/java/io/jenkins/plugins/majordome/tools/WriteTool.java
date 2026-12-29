package io.jenkins.plugins.majordome.tools;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A tool that changes something. The model can only <em>propose</em> it: the agent loop calls
 * {@link #preview} and stores a pending action; {@link #perform} runs only after a human confirms,
 * as the confirming user. No code path in the agent loop calls {@link #perform}.
 */
public abstract non-sealed class WriteTool extends AgentTool {

    /**
     * Validates the arguments and the current user's permissions and returns an exact,
     * human-readable description of what {@link #perform} would do. Must not change anything.
     * Called again at confirmation time, so it also re-checks that the change is still valid.
     */
    public abstract String preview(JsonNode args) throws Exception;

    /** Applies the change as the current user and returns a short result for the user and model. */
    public abstract String perform(JsonNode args) throws Exception;

    /**
     * Starts of the words a user writes to ask for this change, in English and Italian, lower case ("ferm"
     * for fermare, ferma, fermi). The agent creates a proposal only when the user's message, or the question
     * of the assistant it answers, contains one at the start of a word: a small model asked for something no
     * tool does (e.g. "create a multibranch job") picked an unrelated tool (taking the built-in node offline).
     * Empty for no check.
     */
    public java.util.List<String> requestWords() {
        return java.util.List.of();
    }

    /**
     * Tools that can do anything, such as running a Groovy script as an administrator: not offered until an
     * administrator switches them on in the tool policies, and the one-click modes (read only, four eyes,
     * enabled) leave them as they are, except that read only hides them too. Their proposals carry a warning
     * when the conversation read text written by others.
     */
    public boolean isOffByDefault() {
        return false;
    }

    /**
     * Changes that run code or stop work for everyone (scripts, job and Pipeline definitions, plugins, quiet
     * down, nodes offline), as opposed to starting or stopping one build. When the administrator asks for it,
     * those proposed after reading text written by others wait for a second administrator.
     */
    public boolean isRisky() {
        return isOffByDefault();
    }

    /**
     * Whether a change made with this tool can be undone from MajorDome: then {@link #snapshot} and
     * {@link #undoArgs} are implemented. A risky change that cannot be undone says so in its proposal.
     */
    public boolean isUndoable() {
        return false;
    }

    /**
     * The current state of what {@code args} point at, whatever change they ask for: the job's config.xml, its
     * script, "disabled". Taken before and after the change; an undo runs only while it is still the state
     * right after.
     */
    public String snapshot(JsonNode args) throws Exception {
        throw new UnsupportedOperationException(getName() + " cannot be undone");
    }

    /**
     * The arguments, for this same tool, that bring {@code after} back to {@code before}: the snapshots
     * around the change {@code args} made. Called right after {@link #perform}, as the user who confirmed it.
     */
    public JsonNode undoArgs(JsonNode args, String before, String after) throws Exception {
        throw new UnsupportedOperationException(getName() + " cannot be undone");
    }

    /** Whether {@code request} asks for this change, by {@link #requestWords()}. */
    public final boolean isAskedIn(String request) {
        java.util.List<String> words = requestWords();
        if (words.isEmpty()) {
            return true;
        }
        String lower = request.toLowerCase(java.util.Locale.ROOT);
        for (String w : words) {
            if (java.util.regex.Pattern.compile("(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(w)).matcher(lower).find()) {
                return true;
            }
        }
        return false;
    }
}
