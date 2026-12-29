package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.FreeStyleProject;
import io.jenkins.plugins.majordome.util.Json;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FailureBuilder;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.UnstableBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class ListJobsToolTest {

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.buildAndAssertSuccess(j.createFreeStyleProject("ok"));
        FreeStyleProject bad = j.createFreeStyleProject("bad");
        bad.getBuildersList().add(new FailureBuilder());
        j.buildAndAssertStatus(hudson.model.Result.FAILURE, bad);
        FreeStyleProject flaky = j.createFreeStyleProject("flaky");
        flaky.getBuildersList().add(new UnstableBuilder());
        j.buildAndAssertStatus(hudson.model.Result.UNSTABLE, flaky);
        j.createFreeStyleProject("off").disable();
    }

    private static JsonNode list(String argsJson) throws Exception {
        return Json.parse(new ListJobsTool().execute(Json.parse(argsJson)));
    }

    private static List<String> names(JsonNode out) {
        List<String> names = new ArrayList<>();
        out.path("jobs").forEach(job -> names.add(job.path("fullName").asText()));
        return names;
    }

    @Test
    void failingMeansFailureOrUnstable() throws Exception {
        assertEquals(List.of("bad", "flaky"), names(list("{\"lastResult\":\"FAILING\"}")));
        // qwen2.5:3b put the result in the name filter.
        assertEquals(List.of("bad", "flaky"), names(list("{\"filter\":\"failing\"}")));
        assertEquals(List.of("bad"), names(list("{\"lastResult\":\"failure\"}")));
    }

    @Test
    void flagsAppearOnlyWhenTrue() throws Exception {
        for (JsonNode job : list("{}").path("jobs")) {
            boolean off = job.path("fullName").asText().equals("off");
            assertEquals(off, job.has("disabled"), job.toString());
            assertFalse(job.has("building"), job.toString());
        }
        assertTrue(list("{\"filter\":\"off\"}").path("jobs").get(0).path("disabled").asBoolean());
    }
}
