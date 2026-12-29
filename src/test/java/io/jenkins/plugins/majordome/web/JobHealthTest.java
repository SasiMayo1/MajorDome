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
import hudson.tasks.junit.JUnitResultArchiver;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class JobHealthTest {

    /** testF fails in the odd builds. */
    private static final class FlakyBuild extends TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                throws java.io.IOException, InterruptedException {
            String f = build.getNumber() % 2 == 1 ? "<failure message=\"timeout\">x</failure>" : "";
            build.getWorkspace().child("report.xml").write("<testsuite name=\"net\" tests=\"1\">"
                    + "<testcase classname=\"core.NetTest\" name=\"testF\">" + f + "</testcase></testsuite>", "UTF-8");
            return true;
        }
    }

    @Test
    void showsWhatFailsAndWhatIsFlakyAmongTheJobsTheUserSees(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        FreeStyleProject broken = j.createFreeStyleProject("broken");
        FreeStyleProject flappy = j.createFreeStyleProject("flappy");
        FreeStyleProject secret = j.createFreeStyleProject("secret");
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, MajorDomePermissions.USE).everywhere().to("dev")
                .grant(Item.READ).onItems(broken, flappy).to("dev"));
        MajorDomeConfiguration.get().setProvider(new ScriptedProvider());

        j.buildAndAssertSuccess(broken);
        broken.getBuildersList().add(new FailureBuilder());
        j.buildAndAssertStatus(Result.FAILURE, broken);
        j.buildAndAssertStatus(Result.FAILURE, broken);
        flappy.getBuildersList().add(new FlakyBuild());
        flappy.getPublishersList().add(new JUnitResultArchiver("report.xml"));
        j.buildAndAssertStatus(Result.UNSTABLE, flappy);
        j.buildAndAssertSuccess(flappy);
        j.buildAndAssertStatus(Result.UNSTABLE, flappy);
        secret.getBuildersList().add(new FailureBuilder());
        j.buildAndAssertStatus(Result.FAILURE, secret);

        JenkinsRule.WebClient wc = j.createWebClient().login("dev");
        String failing = wc.goTo("majordome/health").getElementById("majordome-health-failing").getTextContent();
        assertTrue(failing.contains("broken") && failing.contains("build #2, 2 builds in a row"), failing);
        assertFalse(failing.contains("secret"), "a job the user cannot see is not there");
        String unreliable = wc.goTo("majordome/health").getElementById("majordome-health-unreliable").getTextContent();
        assertTrue(unreliable.contains("2 of 3 (67%)"), unreliable);
        String flaky = wc.goTo("majordome/health").getElementById("majordome-health-flaky").getTextContent();
        assertTrue(flaky.contains("core.NetTest.testF") && flaky.contains("failed in 2 of the last 3 builds"), flaky);
    }

    /** Fails with a certificate error, in its own workspace. */
    private static final class PkixFailure extends TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
            listener.getLogger().println("Downloading from central");
            listener.getLogger().println("ERROR: PKIX path building failed for /var/lib/jenkins/workspace/"
                    + build.getParent().getName() + "/pom.xml at line " + build.getNumber() * 7);
            return false;
        }
    }

    @Test
    void jobsFailingWithTheSameErrorAreGrouped(JenkinsRule j) throws Exception {
        MajorDomeConfiguration.get().setProvider(new ScriptedProvider());
        for (String name : new String[] {"api", "web", "batch"}) {
            FreeStyleProject p = j.createFreeStyleProject(name);
            p.getBuildersList().add(name.equals("batch") ? new FailureBuilder() : new PkixFailure());
            j.buildAndAssertStatus(Result.FAILURE, p);
        }
        assertEquals(JobHealth.signature("ERROR: PKIX failed for /a/b at line 7"),
                JobHealth.signature("error: pkix failed for /c/d/e at line 14"));

        String same = j.createWebClient().goTo("majordome/health").getElementById("majordome-health-same").getTextContent();
        assertTrue(same.contains("PKIX path building failed") && same.contains("api") && same.contains("web"), same);
        assertFalse(same.contains("batch"), "a different error is not in the group");
    }
}
