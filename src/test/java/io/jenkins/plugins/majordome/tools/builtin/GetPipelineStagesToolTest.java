package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.Item;
import hudson.model.Result;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.tools.AgentTool;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.HashMap;
import java.util.Map;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class GetPipelineStagesToolTest {

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ).everywhere().to("dev"));
        WorkflowJob p = j.createProject(WorkflowJob.class, "pipe");
        p.setDefinition(new CpsFlowDefinition("""
                stage('Build') { echo 'compiling' }
                stage('Lint') { unstable 'lint warnings' }
                stage('Test') {
                  parallel linux: { echo 'linux ok' },
                           windows: {
                             echo 'deploy token=s3cr3t-value-123'
                             error 'tests failed on windows'
                           }
                }
                stage('Deploy') { echo 'never runs' }
                """, true));
        j.buildAndAssertStatus(Result.FAILURE, p);
        j.createFreeStyleProject("free");
    }

    private static JsonNode stages(String args) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById("dev", true).impersonate2())) {
            return Json.parse(new GetPipelineStagesTool().execute(Json.parse(args)));
        }
    }

    @Test
    void aStageMuchSlowerThanUsualIsMarked() throws Exception {
        WorkflowJob slow = j.createProject(WorkflowJob.class, "slow");
        slow.setDefinition(new CpsFlowDefinition("""
                stage('Quick') { echo 'same as always' }
                stage('Wait') { sleep(time: currentBuild.number >= 3 ? 2000 : 10, unit: 'MILLISECONDS') }
                """, true));
        j.buildAndAssertSuccess(slow);
        j.buildAndAssertSuccess(slow);
        j.buildAndAssertSuccess(slow);
        String key = GetPipelineStagesTool.class.getName() + ".minSlowerMs";
        System.setProperty(key, "1000"); // instead of a minute
        try {
            Map<String, JsonNode> byName = new HashMap<>();
            stages("{\"job\":\"slow\"}").path("stages").forEach(s -> byName.put(s.path("name").asText(), s));
            assertTrue(byName.get("Wait").path("slowerThanUsual").asText()
                    .endsWith("(median of the last 2 successful builds)"), byName.toString());
            assertFalse(byName.get("Quick").has("slowerThanUsual"));
        } finally {
            System.clearProperty(key);
        }
    }

    @Test
    void reportsStagesBranchesStatusAndTheFailingStep() throws Exception {
        JsonNode out = stages("{\"job\":\"pipe\"}");
        assertEquals("FAILURE", out.path("build").path("result").asText());

        Map<String, JsonNode> byName = new HashMap<>();
        StringBuilder order = new StringBuilder();
        for (JsonNode s : out.path("stages")) {
            byName.put(s.path("name").asText(), s);
            order.append(s.path("name").asText()).append(',');
        }
        assertEquals("Build,Lint,Test,linux,windows,", order.toString(), "execution order; Deploy never started");

        assertEquals("SUCCESS", byName.get("Build").path("status").asText());
        assertTrue(byName.get("Build").has("durationMs"));
        assertEquals("UNSTABLE", byName.get("Lint").path("status").asText());
        assertEquals("FAILED", byName.get("Test").path("status").asText());
        assertEquals("SUCCESS", byName.get("linux").path("status").asText());
        assertTrue(byName.get("linux").path("parallelBranch").asBoolean());
        assertEquals("Test", byName.get("linux").path("inside").asText());

        JsonNode windows = byName.get("windows");
        assertEquals("FAILED", windows.path("status").asText());
        assertTrue(windows.path("error").asText().contains("tests failed on windows"), windows.toString());
        assertEquals("error", windows.path("failedStep").asText());
        assertFalse(out.toString().contains("s3cr3t-value-123"), "secrets are redacted");
    }

    @Test
    void respectsTheBuildLogSwitch() throws Exception {
        MajorDomeConfiguration.get().setAllowBuildLogs(false);
        JsonNode out = stages("{\"job\":\"pipe\",\"number\":1}");
        assertFalse(out.toString().contains("failedStepOutput"));
    }

    @Test
    void freestyleJobsHaveNoStages() throws Exception {
        j.buildAndAssertSuccess(j.jenkins.getItemByFullName("free", hudson.model.FreeStyleProject.class));
        ToolException e = assertThrows(ToolException.class, () -> stages("{\"job\":\"free\"}"));
        assertTrue(e.getMessage().contains("not a Pipeline job"), e.getMessage());
    }

    @Test
    void isRegisteredWhenPipelineIsInstalled() {
        assertTrue(AgentTool.all().stream().anyMatch(t -> t.getName().equals("get_pipeline_stages")));
    }
}
