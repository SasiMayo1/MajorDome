package io.jenkins.plugins.majordome.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.Result;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import io.jenkins.plugins.majordome.llm.ChatMessage;
import io.jenkins.plugins.majordome.usage.UsageStore;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class PreparedDiagnosesTest {

    private JenkinsRule j;
    private ScriptedProvider model;
    private FreeStyleProject app;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, MajorDomePermissions.USE).everywhere().to("dev"));
        model = new ScriptedProvider();
        MajorDomeConfiguration.get().setProvider(model);
        app = j.createFreeStyleProject("app");
        app.getBuildersList().add(new FailureBuilder());
    }

    private static PreparedDiagnosis await(FreeStyleBuild build) throws InterruptedException {
        for (int i = 0; i < 300 && build.getAction(PreparedDiagnosis.class) == null; i++) {
            Thread.sleep(100);
        }
        return build.getAction(PreparedDiagnosis.class);
    }

    @Test
    void offByDefault() throws Exception {
        assertFalse(MajorDomeConfiguration.get().isPrepareDiagnoses());
        FreeStyleBuild b = j.buildAndAssertStatus(Result.FAILURE, app);
        Thread.sleep(1000);
        assertNull(b.getAction(PreparedDiagnosis.class));
        assertTrue(model.requests().isEmpty(), "no model call nobody asked for");
    }

    @Test
    void aFailedBuildGetsItsExplanationBeforeAnyoneAsks() throws Exception {
        MajorDomeConfiguration.get().setPrepareDiagnoses(true);
        model.text("The build step failed on purpose (FailureBuilder).");
        FreeStyleBuild b = j.buildAndAssertStatus(Result.FAILURE, app);

        PreparedDiagnosis d = await(b);
        assertNotNull(d);
        assertEquals("The build step failed on purpose (FailureBuilder).", d.getText());
        // The model got diagnose_build already answered: the result of the build is in the tool result.
        ChatMessage last = model.requests().get(0).messages().get(2);
        assertTrue(last.getToolResults().get(0).content().contains("\"FAILURE\""), last.getToolResults().toString());
        assertEquals(1, UsageStore.get().of(PreparedDiagnoses.ACTOR, UsageStore.currentMonth()).requests());

        String page = j.createWebClient().login("dev").goTo("job/app/1/").getWebResponse().getContentAsString();
        assertTrue(page.contains("The build step failed on purpose"), "shown on the build page");
    }

    @Test
    void aModelThatWantsMoreToolsLeavesNothingBehind() throws Exception {
        MajorDomeConfiguration.get().setPrepareDiagnoses(true);
        model.toolCall("get_build_log", "{\"job\":\"app\"}");
        FreeStyleBuild b = j.buildAndAssertStatus(Result.FAILURE, app);
        for (int i = 0; i < 100 && model.requests().isEmpty(); i++) {
            Thread.sleep(100);
        }
        Thread.sleep(500);
        assertEquals(1, model.requests().size());
        assertNull(b.getAction(PreparedDiagnosis.class), "half an answer is not shown");
    }
}
