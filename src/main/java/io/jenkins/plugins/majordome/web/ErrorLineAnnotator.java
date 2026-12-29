package io.jenkins.plugins.majordome.web;

import hudson.Extension;
import hudson.MarkupText;
import hudson.console.ConsoleAnnotator;
import hudson.console.ConsoleAnnotatorFactory;
import hudson.model.Result;
import hudson.model.Run;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.tools.builtin.DiagnoseBuildTool;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;

/**
 * Marks, in the console of a build that did not succeed, the lines that usually carry the reason: the same
 * test {@code diagnose_build} uses to pick them, minus the summaries that only count ("Failures: 0"). Long
 * logs are the first thing people find hard in Jenkins, and this needs no model.
 */
@Extension
public final class ErrorLineAnnotator extends ConsoleAnnotatorFactory<Object> {

    /** Counting lines that only look like errors. */
    static final Pattern NOT_AN_ERROR = Pattern.compile(
            "(?i)(failures: 0|errors: 0|\\b0 (errors?|failures?|failed)\\b|failed: 0|error_?prone|-Werror|"
                    + "onerror|\\bif .*error|\\[pipeline] |marked build as failure|^Finished: )");

    static final String STYLE = "border-left: 3px solid var(--error-color, #e6001f); padding-left: 4px;"
            + " background: color-mix(in srgb, var(--error-color, #e6001f) 8%, transparent)";

    @Override
    public ConsoleAnnotator<Object> newInstance(Object context) {
        if (!(context instanceof Run<?, ?> run) || run.isBuilding()) {
            return null;
        }
        Result result = run.getResult();
        if (result == null || !result.isWorseThan(Result.SUCCESS) || result == Result.ABORTED) {
            return null;
        }
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        if (!config.isReady() || !Jenkins.get().hasPermission(MajorDomePermissions.USE)) {
            return null;
        }
        return new Marker();
    }

    /** Whether a console line is marked. */
    public static boolean isErrorLine(String line) {
        return DiagnoseBuildTool.ERROR_LINE.matcher(line).find() && !NOT_AN_ERROR.matcher(line).find();
    }

    private static final class Marker extends ConsoleAnnotator<Object> {
        private static final long serialVersionUID = 1L;

        @Override
        public ConsoleAnnotator<Object> annotate(Object context, MarkupText text) {
            if (isErrorLine(text.getText())) {
                text.addMarkup(0, text.length(), "<span class=\"majordome-error-line\" style=\"" + STYLE + "\">", "</span>");
            }
            return this;
        }
    }
}
