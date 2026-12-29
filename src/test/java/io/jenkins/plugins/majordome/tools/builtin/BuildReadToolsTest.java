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
import hudson.model.Item;
import hudson.model.Result;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.tasks.ArtifactArchiver;
import hudson.tasks.junit.JUnitResultArchiver;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FakeChangeLogSCM;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** get_test_results, get_changes and list_artifacts on a freestyle job with tests, commits and artifacts. */
@WithJenkins
class BuildReadToolsTest {

    private JenkinsRule j;
    private FreeStyleProject app;

    /** Build 1 passes; build 2 breaks testA; build 3 also breaks testB (with a secret in its output). */
    private static final class ScriptedBuild extends TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                throws java.io.IOException, InterruptedException {
            int n = build.getNumber();
            String a = n >= 2 ? "<failure message=\"expected 1 but was 2\">at core.CalcTest.testA(CalcTest.java:12)</failure>" : "";
            String b = n >= 3 ? "<failure message=\"password=hunter2-secret\">at core.CalcTest.testB(CalcTest.java:20)</failure>" : "";
            build.getWorkspace().child("report.xml").write(
                    "<testsuite name=\"core\" tests=\"4\">"
                            + "<testcase classname=\"core.CalcTest\" name=\"testA\" time=\"0.5\">" + a + "</testcase>"
                            + "<testcase classname=\"core.CalcTest\" name=\"testB\">" + b + "</testcase>"
                            + "<testcase classname=\"core.CalcTest\" name=\"testC\"/>"
                            + "<testcase classname=\"core.IoTest\" name=\"testD\"><skipped message=\"needs network\"/></testcase>"
                            + "</testsuite>",
                    "UTF-8");
            build.getWorkspace().child("dist").deleteRecursive(); // the workspace is reused between builds
            build.getWorkspace().child("dist/app-" + n + ".jar").write("jar", "UTF-8");
            build.getWorkspace().child("dist/notes.txt").write("notes", "UTF-8");
            return true;
        }
    }

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ).everywhere().to("dev")
                .grant(Jenkins.READ).everywhere().to("stranger"));
        app = j.createFreeStyleProject("app");
        FakeChangeLogSCM scm = new FakeChangeLogSCM();
        app.setScm(scm);
        app.getBuildersList().add(new ScriptedBuild());
        app.getPublishersList().add(new ArtifactArchiver("dist/**"));
        app.getPublishersList().add(new JUnitResultArchiver("report.xml"));

        j.buildAndAssertSuccess(app);
        scm.addChange().withAuthor("alice").withMsg("Change rounding in Calc");
        j.buildAndAssertStatus(Result.UNSTABLE, app);
        scm.addChange().withAuthor("bob").withMsg("Remove FooService");
        scm.addChange().withAuthor("carol").withMsg("Bump version");
        j.buildAndAssertStatus(Result.UNSTABLE, app);
    }

    private static JsonNode run(ReadTool tool, String user, String args) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return Json.parse(tool.execute(Json.parse(args)));
        }
    }

    @Test
    void testResultsListFailuresWithAgeAndRedactedErrors() throws Exception {
        JsonNode out = run(new GetTestResultsTool(), "dev", "{\"job\":\"app\"}");

        assertEquals(3, out.path("number").asInt());
        assertEquals(4, out.path("total").asInt());
        assertEquals(2, out.path("failed").asInt());
        assertEquals(1, out.path("skipped").asInt());
        assertEquals(1, out.path("passed").asInt());
        JsonNode cases = out.path("cases");
        assertEquals(2, cases.size());
        assertEquals("core.CalcTest.testA", cases.path(0).path("name").asText());
        assertEquals(2, cases.path(0).path("failingForBuilds").asInt());
        assertTrue(cases.path(0).path("stackTrace").asText().contains("CalcTest.java:12"));
        assertEquals(1, cases.path(1).path("failingForBuilds").asInt());
        assertFalse(out.toString().contains("hunter2-secret"), "test output is redacted");
    }

    /** testF fails in the odd builds and passes in the even ones. */
    private static final class FlakyBuild extends TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                throws java.io.IOException, InterruptedException {
            String f = build.getNumber() % 2 == 1 ? "<failure message=\"timeout\">at core.NetTest.testF</failure>" : "";
            build.getWorkspace().child("report.xml").write("<testsuite name=\"net\" tests=\"1\">"
                    + "<testcase classname=\"core.NetTest\" name=\"testF\">" + f + "</testcase></testsuite>", "UTF-8");
            return true;
        }
    }

    @Test
    void aTestThatFailsOnAndOffIsCalledFlaky() throws Exception {
        FreeStyleProject flappy = j.createFreeStyleProject("flappy");
        flappy.getBuildersList().add(new FlakyBuild());
        flappy.getPublishersList().add(new JUnitResultArchiver("report.xml"));
        j.buildAndAssertStatus(Result.UNSTABLE, flappy);
        j.buildAndAssertSuccess(flappy);
        j.buildAndAssertStatus(Result.UNSTABLE, flappy);

        JsonNode cases = run(new GetTestResultsTool(), "dev", "{\"job\":\"flappy\"}").path("cases");
        assertTrue(cases.path(0).path("flaky").asText().startsWith("failed in 2 of its last 3 builds"), cases.toString());
        JsonNode tests = run(new DiagnoseBuildTool(), "dev", "{\"job\":\"flappy\"}").path("tests");
        assertTrue(tests.path("summary").asText().contains("probably flaky"), tests.toString());

        // testA of app broke in build 2 and stayed broken: not flaky.
        JsonNode steady = run(new GetTestResultsTool(), "dev", "{\"job\":\"app\"}").path("cases");
        assertTrue(steady.path(0).path("flaky").isMissingNode(), steady.toString());
    }

    @Test
    void withoutAJobTheMostRecentBuildIsUsedAndNamed() throws Exception {
        FreeStyleProject other = j.createFreeStyleProject("other");
        j.buildAndAssertSuccess(other); // more recent than app #3

        String out;
        try (ACLContext ignored = ACL.as2(User.getById("dev", true).impersonate2())) {
            out = new GetBuildTool().execute(Json.parse("{}"));
        }
        assertTrue(out.startsWith("No job was given: this is the most recent build of all the jobs you can see,"
                + " build #1 of job 'other'."), out);

        try (ACLContext ignored = ACL.as2(User.getById("dev", true).impersonate2())) {
            ToolException e = assertThrows(ToolException.class,
                    () -> new DiagnoseBuildTool().execute(Json.parse("{\"number\":2}")));
            assertTrue(e.getMessage().contains("needs the job"), e.getMessage());
        }
    }

    @Test
    void diagnosisSaysSinceWhichBuildEachTestFails() throws Exception {
        JsonNode out = run(new DiagnoseBuildTool(), "dev", "{\"job\":\"app\"}");
        assertEquals("2 failing test(s): core.CalcTest.testB (new in this build #3),"
                + " core.CalcTest.testA (failing since build #2).", out.path("tests").path("summary").asText());
    }

    @Test
    void testResultsFilterByStatusNameAndLimit() throws Exception {
        JsonNode skipped = run(new GetTestResultsTool(), "dev", "{\"job\":\"app\",\"status\":\"skipped\"}");
        assertEquals(1, skipped.path("cases").size());
        assertEquals("needs network", skipped.path("cases").path(0).path("skippedMessage").asText());

        JsonNode byName = run(new GetTestResultsTool(), "dev", "{\"job\":\"app\",\"status\":\"all\",\"name\":\"calctest\"}");
        assertEquals(3, byName.path("matching").asInt());

        JsonNode limited = run(new GetTestResultsTool(), "dev", "{\"job\":\"app\",\"status\":\"all\",\"limit\":1}");
        assertEquals(1, limited.path("cases").size());
        assertEquals(3, limited.path("truncated").asInt());

        JsonNode first = run(new GetTestResultsTool(), "dev", "{\"job\":\"app\",\"number\":1}");
        assertEquals(0, first.path("cases").size());

        assertThrows(ToolException.class, () -> run(new GetTestResultsTool(), "dev", "{\"job\":\"app\",\"status\":\"broken\"}"));
    }

    @Test
    void changesCoverOneOrSeveralBuilds() throws Exception {
        JsonNode last = run(new GetChangesTool(), "dev", "{\"job\":\"app\"}");
        JsonNode builds = last.path("builds");
        assertEquals(1, builds.size());
        assertEquals(3, builds.path(0).path("number").asInt());
        assertEquals(2, builds.path(0).path("commits").size());
        assertEquals("bob", builds.path(0).path("commits").path(0).path("author").asText());

        JsonNode range = run(new GetChangesTool(), "dev", "{\"job\":\"app\",\"builds\":5}");
        assertEquals(3, range.path("builds").size(), "stops at the first build");
        assertEquals("alice", range.path("builds").path(1).path("commits").path(0).path("author").asText());
        assertEquals(0, range.path("builds").path(2).path("commits").size());

        JsonNode none = run(new GetChangesTool(), "dev", "{\"job\":\"app\",\"number\":1}");
        assertTrue(none.path("note").asText().contains("No SCM changes"));
    }

    @Test
    void artifactsAreListedWithLinksAndFilter() throws Exception {
        JsonNode all = run(new ListArtifactsTool(), "dev", "{\"job\":\"app\"}");
        assertEquals(2, all.path("artifacts").size());
        assertTrue(all.path("artifacts").path(0).path("url").asText().contains("job/app/3/artifact/dist/"));

        JsonNode jars = run(new ListArtifactsTool(), "dev", "{\"job\":\"app\",\"number\":2,\"path\":\".JAR\"}");
        assertEquals(1, jars.path("artifacts").size());
        assertEquals("dist/app-2.jar", jars.path("artifacts").path(0).path("path").asText());
        assertEquals(3, jars.path("artifacts").path(0).path("sizeBytes").asInt());
    }

    @Test
    void jobsTheUserCannotReadLookMissing() {
        for (ReadTool tool : new ReadTool[] {new GetTestResultsTool(), new GetChangesTool(), new ListArtifactsTool()}) {
            ToolException e = assertThrows(ToolException.class, () -> run(tool, "stranger", "{\"job\":\"app\"}"));
            assertTrue(e.getMessage().contains("not found"), e.getMessage());
        }
    }
}
