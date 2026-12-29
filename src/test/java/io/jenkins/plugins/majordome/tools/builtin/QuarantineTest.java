package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.Result;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.tasks.junit.JUnitResultArchiver;
import io.jenkins.plugins.majordome.memory.Quarantine;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.web.JobHealth;
import java.util.concurrent.Callable;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.springframework.security.access.AccessDeniedException;

@WithJenkins
class QuarantineTest {

    private JenkinsRule j;
    private FreeStyleProject flappy;

    /** In flappy, testF fails in builds 1 and 3 only; in steady, testS fails every time. */
    private static final class Report extends TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                throws java.io.IOException, InterruptedException {
            boolean flaky = build.getParent().getName().equals("flappy");
            int n = build.getNumber();
            String f = flaky && (n == 1 || n == 3) ? "<failure message=\"timeout\">at core.NetTest.testF</failure>" : "";
            build.getWorkspace().child("report.xml").write("<testsuite name=\"net\" tests=\"2\">"
                    + "<testcase classname=\"core.NetTest\" name=\"testF\">" + f + "</testcase>"
                    + "<testcase classname=\"core.CalcTest\" name=\"testS\">"
                    + (build.getParent().getName().equals("steady") ? "<failure message=\"4 != 5\"/>" : "")
                    + "</testcase></testsuite>", "UTF-8");
            return true;
        }
    }

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.CONFIGURE).everywhere().to("lead")
                .grant(Jenkins.READ, Item.READ).everywhere().to("dev"));
        flappy = j.createFreeStyleProject("flappy");
        flappy.getBuildersList().add(new Report());
        flappy.getPublishersList().add(new JUnitResultArchiver("report.xml"));
        j.buildAndAssertStatus(Result.UNSTABLE, flappy);
        j.buildAndAssertSuccess(flappy);
        j.buildAndAssertStatus(Result.UNSTABLE, flappy);
    }

    private static <T> T as(String user, Callable<T> body) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return body.call();
        }
    }

    private static JsonNode args(String json) throws Exception {
        return Json.parse(json);
    }

    @Test
    void aFlakyTestGoesInQuarantineAndIsReportedAsKnown() throws Exception {
        SetTestQuarantineTool tool = new SetTestQuarantineTool();
        JsonNode in = args("{\"job\":\"flappy\",\"test\":\"testF\",\"quarantined\":true,\"reason\":\"network timeout\","
                + "\"days\":7}");
        String preview = as("lead", () -> tool.preview(in));
        assertTrue(preview.startsWith("Put test 'core.NetTest.testF' of job 'flappy' in quarantine for 7 days"), preview);
        assertTrue(preview.contains("owner lead, because: network timeout"), preview);
        assertTrue(preview.contains("failed in 2 of its last 3 builds"), preview);
        assertEquals("none", as("lead", () -> tool.snapshot(in)));
        as("lead", () -> tool.perform(in));
        Quarantine.Entry e = Quarantine.get().find("flappy", "core.NetTest.testF");
        assertNotNull(e);
        assertEquals("lead", e.owner());

        JsonNode tests = as("dev", () -> Json.parse(new GetTestResultsTool().execute(args("{\"job\":\"flappy\"}"))));
        assertTrue(tests.path("cases").path(0).path("quarantine").asText().startsWith("in quarantine until"),
                tests.toString());
        assertTrue(tests.path("testsInQuarantine").path(0).asText().contains("owner lead"), tests.toString());
        JsonNode diagnosis = as("dev", () -> Json.parse(new DiagnoseBuildTool().execute(args("{\"job\":\"flappy\"}"))));
        assertTrue(diagnosis.path("tests").path("summary").asText().contains("a known flaky test"), diagnosis.toString());

        // Undone, it comes out again.
        assertEquals(false, tool.undoArgs(in, "none", "x").path("quarantined").asBoolean(true));
    }

    @Test
    void aTestThatFailsEveryTimeIsARealFailure() throws Exception {
        FreeStyleProject steady = j.createFreeStyleProject("steady");
        steady.getBuildersList().add(new Report());
        steady.getPublishersList().add(new JUnitResultArchiver("report.xml"));
        j.buildAndAssertStatus(Result.UNSTABLE, steady);
        j.buildAndAssertStatus(Result.UNSTABLE, steady);

        ToolException e = assertThrows(ToolException.class, () -> as("lead", () -> new SetTestQuarantineTool()
                .preview(args("{\"job\":\"steady\",\"test\":\"testS\",\"quarantined\":true}"))));
        assertTrue(e.getMessage().contains("real failure"), e.getMessage());
        assertTrue(e.getMessage().contains("each of the last 2 builds"), e.getMessage());
    }

    @Test
    void onlyWhoMayConfigureTheJobMayChooseAndNobodyUnknownOwnsIt() throws Exception {
        JsonNode in = args("{\"job\":\"flappy\",\"test\":\"testF\",\"quarantined\":true}");
        assertThrows(AccessDeniedException.class, () -> as("dev", () -> new SetTestQuarantineTool().preview(in)));
        ToolException e = assertThrows(ToolException.class, () -> as("lead", () -> new SetTestQuarantineTool()
                .preview(args("{\"job\":\"flappy\",\"test\":\"testF\",\"quarantined\":true,\"owner\":\"nobody\"}"))));
        assertTrue(e.getMessage().contains("no user 'nobody'"), e.getMessage());
    }

    @Test
    void aTestPassingAgainIsStableAndComesOut() throws Exception {
        Quarantine.get().add("flappy", "core.NetTest.testF", "lead", "", 7);
        for (int i = 0; i < QuarantineNotes.STABLE_AFTER; i++) {
            j.buildAndAssertSuccess(flappy);
        }
        JsonNode tests = as("dev", () -> Json.parse(new GetTestResultsTool().execute(args("{\"job\":\"flappy\"}"))));
        assertTrue(tests.path("testsInQuarantine").path(0).asText().contains("stable again"), tests.toString());
        JobHealth health = as("dev", JobHealth::compute);
        assertEquals("stable", health.getQuarantine().get(0).state());

        SetTestQuarantineTool tool = new SetTestQuarantineTool();
        JsonNode out = args("{\"job\":\"flappy\",\"test\":\"NetTest.testF\",\"quarantined\":false}");
        assertTrue(as("lead", () -> tool.preview(out)).startsWith("Take test 'core.NetTest.testF' of job 'flappy' out"));
        as("lead", () -> tool.perform(out));
        assertNull(Quarantine.get().find("flappy", "core.NetTest.testF"));
    }
}
