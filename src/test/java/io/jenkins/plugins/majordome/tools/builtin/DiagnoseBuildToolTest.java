package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.util.Json;
import java.util.List;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FakeChangeLogSCM;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class DiagnoseBuildToolTest {

    private JenkinsRule j;
    private FreeStyleProject app;

    /** Build 1 passes; build 2 breaks testA; build 3 also breaks testB and logs a secret. */
    private static final class ScriptedBuild extends TestBuilder {
        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                throws java.io.IOException, InterruptedException {
            int n = build.getNumber();
            listener.getLogger().println("compiling module core");
            if (n >= 3) {
                listener.getLogger().println("deploy token=s3cr3t-value-123");
                listener.getLogger().println("ERROR: cannot find symbol: class FooService");
            }
            String a = n >= 2 ? "<failure message=\"expected 1 but was 2\">trace</failure>" : "";
            String b = n >= 3 ? "<failure message=\"NullPointerException\">trace</failure>" : "";
            build.getWorkspace().child("report.xml").write(
                    "<testsuite name=\"core\" tests=\"3\">"
                            + "<testcase classname=\"core.CalcTest\" name=\"testA\">" + a + "</testcase>"
                            + "<testcase classname=\"core.CalcTest\" name=\"testB\">" + b + "</testcase>"
                            + "<testcase classname=\"core.CalcTest\" name=\"testC\"/>"
                            + "</testsuite>",
                    "UTF-8");
            return true;
        }
    }

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ).everywhere().to("dev"));
        app = j.createFreeStyleProject("app");
        FakeChangeLogSCM scm = new FakeChangeLogSCM();
        app.setScm(scm);
        app.getBuildersList().add(new ScriptedBuild());
        app.getPublishersList().add(new JUnitResultArchiver("report.xml"));

        j.buildAndAssertSuccess(app);
        scm.addChange().withAuthor("alice").withMsg("Change rounding in Calc");
        j.buildAndAssertStatus(Result.UNSTABLE, app);
        scm.addChange().withAuthor("bob").withMsg("Remove FooService");
        j.buildAndAssertStatus(Result.UNSTABLE, app);
    }

    private static JsonNode diagnose(String args) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById("dev", true).impersonate2())) {
            return Json.parse(new DiagnoseBuildTool().execute(Json.parse(args)));
        }
    }

    @Test
    void namesWhatElseChangedSinceTheLastSuccess() throws Exception {
        FreeStyleProject deploy = j.createFreeStyleProject("deploy");
        deploy.addProperty(new hudson.model.ParametersDefinitionProperty(
                new hudson.model.StringParameterDefinition("TARGET", "test"),
                new hudson.model.PasswordParameterDefinition("TOKEN", "x", "")));
        deploy.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
                return !"prod".equals(build.getBuildVariables().get("TARGET")) && build.getNumber() < 3;
            }
        });
        j.buildAndAssertSuccess(deploy);
        j.assertBuildStatus(Result.FAILURE, deploy.scheduleBuild2(0, new hudson.model.ParametersAction(
                new hudson.model.StringParameterValue("TARGET", "prod"),
                new hudson.model.PasswordParameterValue("TOKEN", "other-secret"))));
        JsonNode changed = diagnose("{\"job\":\"deploy\",\"number\":2}");
        assertEquals("parameter TARGET: test → prod", changed.path("otherChangesSinceLastSuccess").path(0).asText());
        assertEquals(1, changed.path("otherChangesSinceLastSuccess").size(), "a password is never compared");

        // Build 3: the default parameters again, no commit, and still failing.
        j.buildAndAssertStatus(Result.FAILURE, deploy);
        assertTrue(diagnose("{\"job\":\"deploy\"}").path("otherChangesSinceLastSuccess").asText()
                .startsWith("None: no commit, parameter, agent or plugin changed"));
    }

    @Test
    void aPluginUpdatedBetweenTheBuildsIsNamedToWhoMaySeePlugins() throws Exception {
        FreeStyleProject p = j.createFreeStyleProject("plugged");
        hudson.model.FreeStyleBuild ok = j.buildAndAssertSuccess(p);
        hudson.PluginWrapper plugin = j.jenkins.getPluginManager().getPlugins().get(0);
        java.io.File jpi = new java.io.File(j.jenkins.getPluginManager().rootDir, plugin.getShortName() + ".jpi");
        Thread.sleep(50);
        if (!jpi.isFile()) {
            java.nio.file.Files.writeString(jpi.toPath(), "updated"); // the harness loads plugins from elsewhere
        }
        assertTrue(jpi.setLastModified(System.currentTimeMillis()));
        Thread.sleep(50);
        p.getBuildersList().add(new org.jvnet.hudson.test.FailureBuilder());
        hudson.model.FreeStyleBuild broken = j.buildAndAssertStatus(Result.FAILURE, p);

        try (ACLContext ignored = ACL.as2(ACL.SYSTEM2)) {
            assertEquals(List.of("plugin installed or updated: " + plugin.getShortName() + " " + plugin.getVersion()),
                    DiagnoseBuildTool.pluginsUpdatedBetween(ok, broken));
        }
        try (ACLContext ignored = ACL.as2(User.getById("dev", true).impersonate2())) {
            assertTrue(DiagnoseBuildTool.pluginsUpdatedBetween(ok, broken).isEmpty(), "dev may not see the plugins");
        }
    }

    @Test
    void aPipelineThatMovedToAnotherAgentSaysSo() throws Exception {
        j.createOnlineSlave(hudson.model.labels.LabelAtom.get("other"));
        WorkflowJob p = j.createProject(WorkflowJob.class, "moved");
        p.setDefinition(new CpsFlowDefinition("""
                node(currentBuild.number == 1 ? 'built-in' : 'other') {
                  if (currentBuild.number > 1) { error 'broken here' }
                }
                """, true));
        j.buildAndAssertSuccess(p);
        j.buildAndAssertStatus(Result.FAILURE, p);
        String changed = diagnose("{\"job\":\"moved\"}").path("otherChangesSinceLastSuccess").path(0).asText();
        assertTrue(changed.startsWith("agents: built-in node → slave"), changed);
    }

    @Test
    void gathersEverythingNeededToExplainAFailure() throws Exception {
        JsonNode out = diagnose("{\"job\":\"app\"}");

        assertEquals(3, out.path("build").path("number").asInt());
        assertEquals("UNSTABLE", out.path("build").path("result").asText());
        assertEquals(1, out.path("lastSuccessfulBuild").path("number").asInt());
        assertEquals(2, out.path("unsuccessfulSince").asInt());
        assertEquals(2, out.path("unsuccessfulBuildsInARow").asInt());

        // Both commits since the last success, newest build first.
        JsonNode changes = out.path("changesSinceLastSuccess");
        assertEquals(2, changes.size());
        assertEquals("bob", changes.path(0).path("author").asText());
        assertEquals(3, changes.path(0).path("build").asInt());
        assertEquals("alice", changes.path(1).path("author").asText());

        // testB broke in this build; testA was already failing.
        JsonNode tests = out.path("tests");
        assertEquals(2, tests.path("failed").asInt());
        assertEquals("core.CalcTest.testB", tests.path("newFailures").path(0).path("name").asText());
        assertEquals("core.CalcTest.testA", tests.path("alreadyFailing").path(0).path("name").asText());
        assertEquals(2, tests.path("alreadyFailing").path(0).path("failingForBuilds").asInt());

        String errors = out.path("logErrorLines").asText();
        assertTrue(errors.contains("cannot find symbol: class FooService"), errors);
        assertFalse(errors.contains("compiling module core"), errors);
        assertFalse(out.toString().contains("s3cr3t-value-123"), "secrets are redacted");
        assertTrue(out.path("failedStages").isMissingNode(), "a freestyle build has no stages");
    }

    @Test
    void pointsAtTheStageThatFailedInAPipeline() throws Exception {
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

        JsonNode failed = diagnose("{\"job\":\"pipe\"}").path("failedStages");
        assertEquals(2, failed.size(), failed.toString());
        assertEquals("Lint", failed.path(0).path("name").asText());
        assertEquals("UNSTABLE", failed.path(0).path("status").asText());
        // Only the branch where it happened, not the 'Test' stage the failure propagated to.
        JsonNode windows = failed.path(1);
        assertEquals("windows", windows.path("name").asText());
        assertEquals("Test", windows.path("inside").asText());
        assertEquals("FAILED", windows.path("status").asText());
        assertEquals("error", windows.path("failedStep").asText());
        assertTrue(windows.path("error").asText().contains("tests failed on windows"), windows.toString());
        assertFalse(failed.toString().contains("s3cr3t-value-123"), "secrets are redacted");

        MajorDomeConfiguration.get().setAllowBuildLogs(false);
        JsonNode noLogs = diagnose("{\"job\":\"pipe\"}").path("failedStages");
        assertEquals("error", noLogs.path(1).path("failedStep").asText(), "the stage is still named");
        assertFalse(noLogs.toString().contains("failedStepOutput"), "but not its output");
    }

    @Test
    void olderBuildComparesWithTheSuccessBeforeIt() throws Exception {
        JsonNode out = diagnose("{\"job\":\"app\",\"number\":2}");
        assertEquals(1, out.path("lastSuccessfulBuild").path("number").asInt());
        assertEquals(1, out.path("changesSinceLastSuccess").size());
        assertEquals("core.CalcTest.testA", out.path("tests").path("newFailures").path(0).path("name").asText());
    }

    @Test
    void respectsTheBuildLogSwitch() throws Exception {
        MajorDomeConfiguration.get().setAllowBuildLogs(false);
        JsonNode out = diagnose("{\"job\":\"app\"}");
        assertTrue(out.path("log").asText().contains("disabled"));
        assertTrue(out.path("logErrorLines").isMissingNode());
        assertFalse(out.toString().contains("cannot find symbol"), "no log content at all");
    }
    /** What the failing build printed and the last successful one did not: here the cause, with no error word. */
    @Test
    void linesNeverPrintedByTheLastSuccessAreShown() throws Exception {
        FreeStyleProject upload = j.createFreeStyleProject("upload");
        upload.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
                listener.getLogger().println("Downloading lib-" + build.getNumber() + ".2.3 from /cache/" + build.getNumber());
                listener.getLogger().println("Uploading report took " + (100 + build.getNumber()) + " ms");
                if (build.getNumber() == 3) {
                    listener.getLogger().println("Remote host closed the connection during the handshake");
                    listener.getLogger().println("MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC7");
                    return false;
                }
                return true;
            }
        });
        j.buildAndAssertSuccess(upload);
        j.buildAndAssertSuccess(upload);
        j.buildAndAssertStatus(Result.FAILURE, upload);

        String news = diagnose("{\"job\":\"upload\"}").path("logLinesNotInLastSuccess").asText();
        assertTrue(news.contains("Remote host closed the connection"), news);
        assertFalse(news.contains("Downloading lib"), "numbers and paths changed, the line did not: " + news);
        assertFalse(news.contains("Uploading report"), news);
        assertFalse(news.contains("MIIEvQ"), "a long token may be a secret, and says nothing: " + news);
        assertFalse(news.contains("Finished"), news);

        FreeStyleProject never = j.createFreeStyleProject("never");
        never.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
                return false;
            }
        });
        j.buildAndAssertStatus(Result.FAILURE, never);
        assertTrue(diagnose("{\"job\":\"never\"}").path("logLinesNotInLastSuccess").isMissingNode(),
                "nothing to compare with: nothing is called new");
    }

    /** The cause at the start of a long log is still found, and the end of the log still read. */
    @Test
    void anErrorFarFromTheEndOfALongLogIsFound() throws Exception {
        StringBuilder log = new StringBuilder("[ERROR] cannot connect to registry.example.com\n");
        for (int i = 0; i < 20_000; i++) {
            log.append("downloading artifact ").append(i).append('\n');
        }
        for (int i = 0; i < 100; i++) {
            log.append("ERROR: retry ").append(i).append(" failed\n");
        }
        log.append("Finished: FAILURE\n");
        var scan = DiagnoseBuildTool.LogScan.of(new java.io.BufferedReader(new java.io.StringReader(log.toString())), Long.MAX_VALUE);
        List<String> errors = scan.errors();
        assertEquals("[ERROR] cannot connect to registry.example.com", errors.get(0), "the first error, 20000 lines before the end");
        assertTrue(errors.contains(DiagnoseBuildTool.SKIPPED), "says that some were left out");
        assertEquals("ERROR: retry 99 failed", errors.get(errors.size() - 2), "and the last ones");
        assertFalse(errors.contains("ERROR: retry 50 failed"), "not those in the middle");
        assertTrue(errors.size() <= DiagnoseBuildTool.MAX_ERROR_LINES + 1);
        assertEquals("Finished: FAILURE", scan.tail.getLast());
        assertEquals(DiagnoseBuildTool.TAIL_LINES, scan.tail.size());

        var start = DiagnoseBuildTool.LogScan.of(new java.io.BufferedReader(new java.io.StringReader(log.toString())), 1000);
        assertTrue(start.stoppedEarly, "a huge log is read from the start only up to a limit");
        var end = DiagnoseBuildTool.LogScan.of(new java.io.BufferedReader(new java.io.StringReader("ERROR: at the end\nFinished: FAILURE")), Long.MAX_VALUE);
        List<String> both = start.then(end).errors();
        assertEquals("[ERROR] cannot connect to registry.example.com", both.get(0));
        assertEquals("ERROR: at the end", both.get(both.size() - 2));
        assertEquals(DiagnoseBuildTool.SKIPPED, both.get(1), "what lies between the two readings is unknown");
    }
}
