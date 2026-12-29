package io.jenkins.plugins.majordome.web;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Action;
import hudson.model.Result;
import hudson.model.Run;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.Messages;
import io.jenkins.plugins.majordome.agent.Suggestions;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import jenkins.model.Jenkins;
import jenkins.model.TransientActionFactory;

/**
 * A link in the side panel of a build that did not succeed: it opens the chat with the question about
 * it already written. The question is only written, never sent: a link someone else made cannot make
 * the user ask anything, and the user can still change it.
 */
@Extension
@SuppressWarnings("rawtypes")
public final class AskAboutBuild extends TransientActionFactory<Run> {

    @Override
    public Class<Run> type() {
        return Run.class;
    }

    @NonNull
    @Override
    public Collection<? extends Action> createFor(@NonNull Run run) {
        Result result = run.getResult();
        if (run.isBuilding() || result == null || !result.isWorseThan(Result.SUCCESS)
                || !MajorDomeConfiguration.get().isReady() || !Jenkins.get().hasPermission(MajorDomePermissions.USE)) {
            return List.of();
        }
        String question = Suggestions.forPage("/" + run.getUrl(), UiLanguage.current()).get(0);
        return List.of(new Link("/majordome/?ask=" + URLEncoder.encode(question, StandardCharsets.UTF_8)));
    }

    /** The side-panel entry: the full-page chat, with the question in its {@code ask} parameter. */
    public record Link(String url) implements Action {

        @Override
        public String getIconFileName() {
            return "symbol-chatbubbles-outline plugin-ionicons-api";
        }

        @Override
        public String getDisplayName() {
            return Messages.AskAboutBuild_DisplayName();
        }

        @Override
        public String getUrlName() {
            return url;
        }
    }
}
