package io.jenkins.plugins.majordome.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.Result;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class ErrorLineAnnotatorTest {

    @Test
    void countingLinesAreNotErrors() {
        assertTrue(ErrorLineAnnotator.isErrorLine("[ERROR] Failed to execute goal on project app"));
        assertTrue(ErrorLineAnnotator.isErrorLine("npm ERR! ERESOLVE could not resolve"));
        assertFalse(ErrorLineAnnotator.isErrorLine("Tests run: 12, Failures: 0, Errors: 0, Skipped: 1"));
        assertFalse(ErrorLineAnnotator.isErrorLine("BUILD SUCCESS"));
    }

    @Test
    void theConsoleOfAFailedBuildMarksItsErrorLines(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, MajorDomePermissions.USE).everywhere().to("dev")
                .grant(Jenkins.READ, Item.READ).everywhere().to("viewer"));
        MajorDomeConfiguration.get().setProvider(new ScriptedProvider());
        FreeStyleProject p = j.createFreeStyleProject("app");
        p.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
                listener.getLogger().println("compiling");
                listener.getLogger().println("ERROR: cannot find symbol FooService");
                return build.getNumber() > 1;
            }
        });
        j.buildAndAssertStatus(Result.FAILURE, p);
        j.buildAndAssertSuccess(p);

        String failed = j.createWebClient().login("dev").goTo("job/app/1/console").getWebResponse().getContentAsString();
        assertEquals(1, failed.split("majordome-error-line", -1).length - 1, "only the error line");
        assertFalse(j.createWebClient().login("dev").goTo("job/app/2/console").getWebResponse().getContentAsString()
                .contains("majordome-error-line"), "not on a build that succeeded");
        assertFalse(j.createWebClient().login("viewer").goTo("job/app/1/console").getWebResponse().getContentAsString()
                .contains("majordome-error-line"), "not for who does not use MajorDome");
    }
}
