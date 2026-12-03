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
            throw new ToolException("'find' is not in " + what + ": read it again with " + readAgain
                    + " and copy the text exactly");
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
