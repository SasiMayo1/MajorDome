package io.jenkins.plugins.majordome.web;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.model.Action;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * The explanation MajorDome wrote for a build that did not succeed, before anyone asked. Kept with the
 * build (so it is seen exactly by who can see the build) and shown on its page by {@code summary.jelly}.
 */
public final class PreparedDiagnosis implements Action {

    private final String text;
    private final String question;
    private final long time;

    public PreparedDiagnosis(String text, String question, long time) {
        this.text = text;
        this.question = question;
        this.time = time;
    }

    public String getText() {
        return text;
    }

    public String getQuestion() {
        return question;
    }

    public long getTime() {
        return time;
    }

    /** The chat, with the question written: the user goes on from here. */
    public String getChatUrl() {
        return "majordome/?ask=" + URLEncoder.encode(question, StandardCharsets.UTF_8);
    }

    // Only a summary on the build page: no side-panel entry, no URL of its own.

    @CheckForNull
    @Override
    public String getIconFileName() {
        return null;
    }

    @CheckForNull
    @Override
    public String getDisplayName() {
        return null;
    }

    @CheckForNull
    @Override
    public String getUrlName() {
        return null;
    }
}
