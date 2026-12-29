package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ToolException;

/**
 * One exact piece of a text replaced by another: how the model changes a script or a configuration. Small and
 * reviewable, where rewriting the whole text lets a 3B model drop or invent parts of it.
 */
final class ScriptEdit {

    private ScriptEdit() {}

    /** {@code text} with the arguments' "find" replaced by "replace"; {@code what} names the text in errors. */
    static String apply(String text, JsonNode args, String what, String readAgain) throws ToolException {
        String find = Args.requireString(args, "find");
        String replace = args.path("replace").isTextual() ? args.path("replace").asText() : null;
        if (replace == null) {
            throw new ToolException("Missing argument 'replace'");
        }
        if (find.isEmpty()) {
            throw new ToolException("'find' is empty: copy the exact text to change from " + readAgain);
        }
        if (find.contains("REDACTED")) {
            throw new ToolException("'find' contains a redacted secret: change a part without secrets, or ask the"
                    + " user to change it in Jenkins");
        }
        int at = text.indexOf(find);
        if (at < 0) {
            String changed = changedWord(text, find, replace);
            if (changed != null) {
                return changed;
            }
            // A 3B guesses the text ("REGISTRY_PORT = 5000") instead of reading it: show it what is there, so it
            // can call again in the same turn.
            throw new ToolException("'find' is not in " + what + ", nothing was proposed. " + nearby(text, find)
                    + "Call the tool again with 'find' copied exactly from it (read it with " + readAgain + ").");
        }
        if (text.indexOf(find, at + 1) >= 0) {
            throw new ToolException("'find' appears more than once in " + what + ": include more of the"
                    + " surrounding text so it appears once");
        }
        String after = text.substring(0, at) + replace + text.substring(at + find.length());
        if (after.equals(text)) {
            throw new ToolException("'replace' is the same as 'find': nothing would change");
        }
        return after;
    }

    /**
     * The arguments that turn {@code after} back into {@code before}: the part that changed, widened on both
     * sides until it appears once in {@code after}, and what was there before. {@code args} gives the other
     * arguments (the job). Works also when the change replaced a word in several places: then the part spans
     * them all.
     */
    static JsonNode reverse(JsonNode args, String before, String after) throws ToolException {
        if (before.equals(after)) {
            throw new ToolException("Nothing changed: nothing to undo");
        }
        int p = 0;
        while (p < before.length() && p < after.length() && before.charAt(p) == after.charAt(p)) {
            p++;
        }
        int s = 0;
        while (s < before.length() - p && s < after.length() - p
                && before.charAt(before.length() - 1 - s) == after.charAt(after.length() - 1 - s)) {
            s++;
        }
        // Widen until the part of "after" appears once, and does not start or end with spaces (the arguments are
        // trimmed): then apply() finds it.
        int step = 1;
        while (true) {
            String find = after.substring(p, after.length() - s);
            String replace = before.substring(p, before.length() - s);
            int lead = find.length() - find.stripLeading().length();
            int trail = find.length() - find.stripTrailing().length();
            boolean widerHelps = (lead > 0 && p > 0) || (trail > 0 && s > 0) || find.isBlank();
            if (!widerHelps && lead + trail > 0 && replace.length() >= lead + trail
                    && replace.startsWith(find.substring(0, lead)) && replace.endsWith(find.substring(find.length() - trail))) {
                // At the start or end of the text: leave out the spaces both sides share.
                replace = replace.substring(lead, replace.length() - trail);
                find = find.strip();
                lead = 0;
                trail = 0;
            }
            if (!find.isBlank() && lead + trail == 0 && after.indexOf(find) == after.lastIndexOf(find)) {
                com.fasterxml.jackson.databind.node.ObjectNode out = args.deepCopy();
                out.put("find", find);
                out.put("replace", replace);
                return out;
            }
            if (p == 0 && s == 0) {
                throw new ToolException("The change cannot be found again: it cannot be undone");
            }
            p = Math.max(0, p - step);
            s = Math.max(0, s - step);
            step = Math.min(step * 2, 256);
        }
    }

    static final int WHOLE_TEXT_UP_TO = 3_000;

    /**
     * When the model guessed the text around a change ("REGISTRY_PORT = 5000" → "REGISTRY_PORT = 5001") and
     * {@code find} and {@code replace} differ in one word or number that is in the text ({@code 5000}): the text
     * with that word replaced wherever it is. What changes is in the diff the user confirms. Null otherwise.
     */
    @edu.umd.cs.findbugs.annotations.CheckForNull
    static String changedWord(String text, String find, String replace) {
        int p = 0;
        while (p < find.length() && p < replace.length() && find.charAt(p) == replace.charAt(p)) {
            p++;
        }
        int s = 0;
        while (s < find.length() - p && s < replace.length() - p
                && find.charAt(find.length() - 1 - s) == replace.charAt(replace.length() - 1 - s)) {
            s++;
        }
        // Widen the difference to whole words: "500[0]" → "5000".
        while (p > 0 && wordChar(find.charAt(p - 1))) {
            p--;
        }
        while (s > 0 && wordChar(find.charAt(find.length() - s))) {
            s--;
        }
        String before = find.substring(p, find.length() - s);
        String after = replace.substring(p, replace.length() - s);
        // A port, a version, a name: not "true", which a config.xml holds everywhere.
        boolean specific = before.chars().anyMatch(Character::isDigit) ? before.length() >= 2 : before.length() >= 6;
        if (!specific || after.isEmpty() || !before.chars().allMatch(c -> wordChar((char) c))
                || !after.chars().allMatch(c -> wordChar((char) c) || c == '.' || c == '-')) {
            return null;
        }
        java.util.regex.Pattern word = java.util.regex.Pattern.compile(
                "(?<![\\p{L}\\p{N}_])" + java.util.regex.Pattern.quote(before) + "(?![\\p{L}\\p{N}_])");
        long count = word.matcher(text).results().count();
        if (count == 0 || count > 3) {
            return null;
        }
        return word.matcher(text).replaceAll(java.util.regex.Matcher.quoteReplacement(after));
    }

    private static boolean wordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /** The text, if short, or its lines that share a word or number with {@code find}; secrets redacted. */
    static String nearby(String text, String find) {
        if (text.length() <= WHOLE_TEXT_UP_TO) {
            return "This is the text now:\n" + GetJobConfigTool.redact(text) + "\n";
        }
        java.util.Set<String> words = new java.util.HashSet<>();
        for (String w : find.split("[^\\p{L}\\p{N}_]+")) {
            if (w.length() >= 3) {
                words.add(w);
            }
        }
        StringBuilder lines = new StringBuilder();
        int found = 0;
        for (String line : text.split("\n")) {
            if (found < 10 && words.stream().anyMatch(line::contains)) {
                lines.append(line.strip()).append('\n');
                found++;
            }
        }
        return found == 0 ? "" : "Its lines that look related:\n" + GetJobConfigTool.redact(lines.toString());
    }

    /** Errors of a script that does not validate, as one message for the model to fix its change. */
    static void requireValid(String script) throws ToolException {
        java.util.List<String> errors;
        try {
            errors = ValidateJenkinsfileTool.check(script).errors();
        } catch (LinkageError e) {
            errors = GroovySyntax.errors(script); // without Declarative Pipeline installed
        }
        if (!errors.isEmpty()) {
            throw new ToolException("The changed script is not valid, nothing was proposed: " + String.join("; ", errors));
        }
    }
}
