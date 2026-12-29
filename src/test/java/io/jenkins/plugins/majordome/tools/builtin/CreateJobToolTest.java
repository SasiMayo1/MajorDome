package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.hudson.plugins.folder.Folder;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class CreateJobToolTest {

    private JenkinsRule j;
    private final CreateJobTool tool = new CreateJobTool();

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.CREATE, Item.CONFIGURE).everywhere().to("dev")
                .grant(Jenkins.READ, Item.READ).everywhere().to("viewer"));
    }

    private static String as(String user, ThrowingCall call) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return call.run();
        }
    }

    private interface ThrowingCall {
        String run() throws Exception;
    }

    private String create(String args) throws Exception {
        return as("dev", () -> tool.perform(Json.parse(args)));
    }

    @Test
    void aMultibranchPipelineReadsTheBranchesOfItsRepository() throws Exception {
        String args = "{\"name\":\"test\",\"type\":\"multibranch\",\"repository\":\"https://git.example.invalid/team/app.git\"}";
        assertEquals("Create the multibranch pipeline 'test': one job for each branch of"
                + " https://git.example.invalid/team/app.git that has a Jenkinsfile",
                as("dev", () -> tool.preview(Json.parse(args))));
        assertNull(j.jenkins.getItem("test"), "a preview creates nothing");

        assertTrue(create(args).startsWith("Created 'test'. Branches are being scanned now."));
        WorkflowMultiBranchProject mb = j.jenkins.getItemByFullName("test", WorkflowMultiBranchProject.class);
        assertNotNull(mb);
        assertEquals(1, mb.getSCMSources().size());
        assertEquals("https://git.example.invalid/team/app.git",
                ((jenkins.plugins.git.GitSCMSource) mb.getSCMSources().get(0)).getRemote());

        ToolException noUrl = assertThrows(ToolException.class,
                () -> as("dev", () -> tool.preview(Json.parse("{\"name\":\"other\",\"type\":\"multibranch\"}"))));
        assertTrue(noUrl.getMessage().contains("needs the URL"), noUrl.getMessage());
        ToolException notUrl = assertThrows(ToolException.class, () -> as("dev", () -> tool.preview(Json.parse(
                "{\"name\":\"other\",\"type\":\"multibranch\",\"repository\":\"di test\"}"))));
        assertTrue(notUrl.getMessage().contains("not a Git repository URL"), notUrl.getMessage());
        assertThrows(ToolException.class, () -> as("dev", () -> tool.preview(Json.parse(args))), "already exists");
        // The branch scan started by the creation still writes in jobs/test/indexing: without waiting for it,
        // JenkinsRule may fail to delete JENKINS_HOME (DirectoryNotEmptyException, seen in CI).
        j.waitUntilNoActivity();
    }

    @Test
    void pipelinesFoldersAndFreestyleJobs() throws Exception {
        create("{\"name\":\"team\",\"type\":\"folder\"}");
        assertNotNull(j.jenkins.getItemByFullName("team", Folder.class));

        String script = "pipeline { agent any\n stages { stage('Build') { steps { echo 'a < b & c' } } } }";
        String inline = "{\"name\":\"build\",\"type\":\"pipeline\",\"folder\":\"team\",\"script\":" + Json.write(
                com.fasterxml.jackson.databind.node.TextNode.valueOf(script)) + "}";
        assertTrue(as("dev", () -> tool.preview(Json.parse(inline)))
                .startsWith("Create the pipeline 'build' in folder 'team' with this script:\npipeline {"));
        create(inline);
        WorkflowJob build = j.jenkins.getItemByFullName("team/build", WorkflowJob.class);
        assertEquals(script, ((CpsFlowDefinition) build.getDefinition()).getScript());
        assertTrue(((CpsFlowDefinition) build.getDefinition()).isSandbox());
        j.buildAndAssertSuccess(build);

        create("{\"name\":\"from-git\",\"type\":\"pipeline\",\"repository\":\"git@git.example.invalid:team/app.git\",\"branch\":\"develop\"}");
        CpsScmFlowDefinition scm = (CpsScmFlowDefinition) j.jenkins.getItemByFullName("from-git", WorkflowJob.class).getDefinition();
        assertEquals("Jenkinsfile", scm.getScriptPath());
        assertEquals("*/develop", ((hudson.plugins.git.GitSCM) scm.getScm()).getBranches().get(0).getName());

        create("{\"name\":\"old-style\",\"type\":\"freestyle\"}");
        assertNotNull(j.jenkins.getItemByFullName("old-style", FreeStyleProject.class));
    }

    @Test
    void aPipelineWithoutAScriptGetsOneThatRuns() throws Exception {
        // Seen in the pilot: "with an empty script to fill in", and then the script was never written.
        String args = "{\"name\":\"hello\",\"type\":\"pipeline\"}";
        assertEquals("Create the pipeline 'hello' with this script:\n" + CreateJobTool.MINIMAL_SCRIPT,
                as("dev", () -> tool.preview(Json.parse(args))));
        create(args);
        WorkflowJob hello = j.jenkins.getItemByFullName("hello", WorkflowJob.class);
        assertEquals(CreateJobTool.MINIMAL_SCRIPT, ((CpsFlowDefinition) hello.getDefinition()).getScript());
        j.assertLogContains("Hello from Jenkins", j.buildAndAssertSuccess(hello));
        assertEquals("echo 'it\\'s \\\\ ok'", CreateJobTool.echo("it's \\ ok"));
    }

    @Test
    void onlyWhoMayCreateJobsCreatesThem() throws Exception {
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> as("viewer", () -> tool.preview(Json.parse("{\"name\":\"x\",\"type\":\"freestyle\"}"))));
        assertThrows(ToolException.class, () -> as("dev", () -> tool.preview(Json.parse("{\"name\":\"a/b\",\"type\":\"freestyle\"}"))));
        assertThrows(ToolException.class, () -> as("dev", () -> tool.preview(Json.parse("{\"name\":\"x\",\"type\":\"matrix\"}"))));
        assertThrows(ToolException.class, () -> as("dev", () -> tool.preview(Json.parse(
                "{\"name\":\"x\",\"type\":\"pipeline\",\"folder\":\"nope\"}"))));
        assertFalse(tool.isAskedIn("perché la build è fallita?"));
        assertTrue(tool.isAskedIn("mi crei una pipeline multibranch dal nome test"));
    }
}
