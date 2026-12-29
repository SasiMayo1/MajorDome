package io.jenkins.plugins.majordome.agent;

import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Removes MajorDome's own notes when a small model copies them into its reply, e.g. a line
 * "[MajorDome: write your reply to the user in Italian.]" or a reply starting with "MajorDome:".
 * Works on streamed text too: it holds back only the start of a line that could still become a note.
 */
final class EchoFilter implements Consumer<String> {

    private static final String NOTE = "[MajorDome:";
    private static final String SPEAKER = "MajorDome:";
    private static final Pattern NOTES = Pattern.compile("(?m)\\[MajorDome:[^\\]]*\\][ \\t]*\\n?|^MajorDome:[ \\t]*");

    private final Consumer<String> out;
    private final StringBuilder pending = new StringBuilder();
    private boolean atLineStart = true;

    EchoFilter(Consumer<String> out) {
        this.out = out;
    }

    /**
     * A tool result the model copied as its reply, in the chat template's tool_response tags, then the JSON.
     * Unclosed, it runs to the end of the reply.
     */
    private static final Pattern TOOL_RESPONSES = Pattern.compile("(?s)<tool_response>.*?(</tool_response>|\\z)\\s*");

    /** {@code text} without the notes and copied tool results, for the final reply. */
    static String strip(String text) {
        return TOOL_RESPONSES.matcher(NOTES.matcher(text).replaceAll("")).replaceAll("");
    }

    @Override
    public void accept(String delta) {
        pending.append(delta);
        drain(false);
    }

    /** Emits what is held back, at the end of the model's text. */
    void flush() {
        drain(true);
        if (pending.length() > 0) {
            out.accept(strip(pending.toString()));
            pending.setLength(0);
        }
    }

    private void drain(boolean end) {
        while (pending.length() > 0) {
            String p = pending.toString();
            if (atLineStart) {
                if (p.startsWith(NOTE)) {
                    int close = p.indexOf(']');
                    if (close < 0) {
                        return; // wait for the end of the note
                    }
                    int cut = close + 1;
                    while (cut < p.length() && (p.charAt(cut) == ' ' || p.charAt(cut) == '\n')) {
                        cut++;
                    }
                    pending.delete(0, cut);
                    continue;
                }
                if (p.startsWith(SPEAKER)) {
                    int cut = SPEAKER.length();
                    while (cut < p.length() && p.charAt(cut) == ' ') {
                        cut++;
                    }
                    pending.delete(0, cut);
                    atLineStart = false;
                    continue;
                }
                if (!end && List.of(NOTE, SPEAKER).stream().anyMatch(m -> m.startsWith(p))) {
                    return; // could still become a note
                }
            }
            int nl = p.indexOf('\n');
            if (nl < 0) {
                out.accept(p);
                pending.setLength(0);
                atLineStart = false;
                return;
            }
            out.accept(p.substring(0, nl + 1));
            pending.delete(0, nl + 1);
            atLineStart = true;
        }
    }
}
