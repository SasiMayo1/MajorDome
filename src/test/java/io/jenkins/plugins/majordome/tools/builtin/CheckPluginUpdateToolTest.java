package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.tasks.junit.JUnitResultArchiver;
import io.jenkins.plugins.majordome.memory.InstanceHistory;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class CheckPluginUpdateToolTest {

    private static JsonNode check(String plugin) throws Exception {
        return Json.parse(new CheckPluginUpdateTool().execute(Json.parse("{\"plugin\":\"" + plugin + "\"}")));
    }

    @Test
    void namesTheJobsThatUseAPluginAndHowTheyDidSinceItsUpdate(JenkinsRule j) throws Exception {
        FreeStyleProject tests = j.createFreeStyleProject("tests");
        tests.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                    throws java.io.IOException, InterruptedException {
                build.getWorkspace().child("r.xml").write("<testsuite name=\"s\" tests=\"1\"><testcase classname=\"a.B\""
                        + " name=\"t\"/></testsuite>", "UTF-8");
                return build.getNumber() == 1;
            }
        });
        tests.getPublishersList().add(new JUnitResultArchiver("r.xml"));
        WorkflowJob pipe = j.createProject(WorkflowJob.class, "pipe");
        pipe.setDefinition(new CpsFlowDefinition("node { junit 'r.xml' }", true));
        WorkflowJob plain = j.createProject(WorkflowJob.class, "plain");
        plain.setDefinition(new CpsFlowDefinition("echo 'hello junit fans'", true));

        j.buildAndAssertSuccess(tests);
        Thread.sleep(5);
        InstanceHistory.get().record(InstanceHistory.Kind.PLUGIN, "junit", "1.0 → 2.0");
        Thread.sleep(5);
        j.buildAndAssertStatus(Result.FAILURE, tests);

        JsonNode out = check("junit");
        String jobs = out.path("jobsUsingIt").toString();
        assertTrue(jobs.contains("\"tests\""), "an element of its configuration: " + jobs);
        assertTrue(jobs.contains("\"pipe\""), "one of its Pipeline steps: " + jobs);
        assertFalse(jobs.contains("plain"), "the word alone is not a call: " + jobs);
        assertTrue(out.path("releaseNotes").asText().endsWith("/junit/releases/"));
        assertEquals("0/1", out.path("lastUpdate").path("buildsFailedWeekBefore").asText(), out.toString());
        assertEquals("1/1", out.path("lastUpdate").path("buildsFailedSince").asText());
        assertTrue(out.path("lastUpdate").path("jobsFailingMoreSince").path(0).asText().startsWith("tests: 0/1"), out.toString());

        assertThrows(ToolException.class, () -> check("no-such-plugin"));
    }
}
