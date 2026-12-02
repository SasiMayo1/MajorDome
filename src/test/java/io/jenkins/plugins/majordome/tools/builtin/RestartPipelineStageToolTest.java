package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Item;
import hudson.model.Result;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.tools.AgentTool;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.concurrent.Callable;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class RestartPipelineStageToolTest {

    private JenkinsRule j;
    private WorkflowJob p;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.BUILD).everywhere().to("dev")
                .grant(Jenkins.READ, Item.READ).everywhere().to("viewer"));
        p = j.createProject(WorkflowJob.class, "pipe");
        p.setDefinition(new CpsFlowDefinition("""
                pipeline {
                  agent none
                  stages {
                    stage('Build') { steps { echo 'compiling' } }
                    stage('Test') { steps { error 'tests failed' } }
                  }
                }
                """, true));
        j.buildAndAssertStatus(Result.FAILURE, p);
    }

    private static String as(String user, Callable<String> body) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return body.call();
        }
    }

    @Test
    void restartsFromTheChosenStage() throws Exception {
        String preview = as("dev", () -> new RestartPipelineStageTool().preview(Json.parse("{\"job\":\"pipe\",\"stage\":\"Test\"}")));
        assertTrue(preview.contains("#1 from stage 'Test'"), preview);

        String result = as("dev", () -> new RestartPipelineStageTool().perform(Json.parse("{\"job\":\"pipe\",\"stage\":\"Test\"}")));
        assertTrue(result.contains("scheduled"), result);
        j.waitUntilNoActivity();

        WorkflowRun second = p.getBuildByNumber(2);
        assertEquals(Result.FAILURE, second.getResult(), "the Test stage fails again");
        j.assertLogContains("skipped due to this build restarting at stage \"Test\"", second);
    }

    @Test
    void unknownStageListsTheRestartableOnes() {
        ToolException e = assertThrows(ToolException.class, () -> as("dev",
                () -> new RestartPipelineStageTool().preview(Json.parse("{\"job\":\"pipe\",\"stage\":\"Deploy\"}"))));
        assertTrue(e.getMessage().contains("Build, Test"), e.getMessage());
    }

    @Test
    void needsBuildPermission() {
        assertThrows(Exception.class, () -> as("viewer",
                () -> new RestartPipelineStageTool().preview(Json.parse("{\"job\":\"pipe\",\"stage\":\"Test\"}"))));
    }

    @Test
    void scriptedPipelinesAndFreestyleAreRefused() throws Exception {
        j.buildAndAssertSuccess(j.createFreeStyleProject("free"));
        ToolException e = assertThrows(ToolException.class, () -> as("dev",
                () -> new RestartPipelineStageTool().preview(Json.parse("{\"job\":\"free\",\"stage\":\"Test\"}"))));
        assertTrue(e.getMessage().contains("not a Declarative Pipeline"), e.getMessage());
    }

    @Test
    void isRegisteredWhenDeclarativePipelineIsInstalled() {
        assertTrue(AgentTool.all().stream().anyMatch(t -> t.getName().equals("restart_pipeline_stage")));
    }
}
