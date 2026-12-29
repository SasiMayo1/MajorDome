package io.jenkins.plugins.majordome.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.tools.builtin.DiagnoseBuildTool;
import io.jenkins.plugins.majordome.util.Json;
import java.util.List;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.FakeChangeLogSCM;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class FailureMemoryTest {

    /** Fails at its first build with {@code error}, then succeeds. */
    private static FreeStyleProject job(JenkinsRule j, String name, String error) throws Exception {
        FreeStyleProject p = j.createFreeStyleProject(name);
        p.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
                if (build.getNumber() == 1) {
                    listener.getLogger().println(error);
                    listener.getLogger().println("ERROR: script returned exit code 1");
                    return false;
                }
                return true;
            }
        });
        return p;
    }

    private static JsonNode diagnose(String user, String job) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return Json.parse(new DiagnoseBuildTool().execute(Json.parse("{\"job\":\"" + job + "\",\"number\":1}")));
        }
    }

    @Test
    void aFailureSeenBeforeIsNamedWithTheCommitsThatFixedIt(JenkinsRule j) throws Exception {
        FreeStyleProject b = job(j, "b", "curl: (6) Could not resolve host: registry-9.example.com");
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ, MajorDomePermissions.USE).everywhere().to("dev")
                .grant(Item.READ).onItems(b).to("dev"));

        FreeStyleProject a = job(j, "a", "curl: (6) Could not resolve host: registry-7.example.com");
        FakeChangeLogSCM scm = new FakeChangeLogSCM();
        a.setScm(scm);
        j.buildAndAssertStatus(Result.FAILURE, a);
        scm.addChange().withAuthor("alice").withMsg("Point the build to the new registry");
        j.buildAndAssertSuccess(a);
        j.buildAndAssertStatus(Result.FAILURE, b);
        FailureMemory.get().awaitRecorded();

        JsonNode same = diagnose("admin", "b").path("sameErrorBefore");
        assertEquals("curl: (6) Could not resolve host: registry-9.example.com", same.path("errorLine").asText(),
                "the telling line, not the exit code: " + same);
        assertEquals(1, same.path("times").asInt(), same.toString());
        assertEquals("a", same.path("jobs").path(0).asText());
        assertEquals("a #2, today", same.path("lastFixed").path("fixedBy").asText(), same.toString());
        assertTrue(same.path("lastFixed").path("commitsInBetween").path(0).asText().contains("Point the build to the new registry"),
                same.toString());

        assertTrue(diagnose("dev", "b").path("sameErrorBefore").isMissingNode(), "dev may not read a: nothing about it");

        // Kept across restarts.
        FailureMemory.get().save();
        List<FailureMemory.Occurrence> read = new FailureMemory().others(
                FailureMemory.fingerprint(List.of("curl: (6) Could not resolve host: registry-1.example.com")), "x", 0, x -> true);
        assertEquals(2, read.size(), read.toString());
        assertEquals(2, read.stream().filter(o -> o.job().equals("a")).findFirst().orElseThrow().fix().build());
    }

    /** Three jobs failing with the same error at once: an incident, on the build page, the health page and in the diagnosis. */
    @Test
    void theSameErrorInSeveralJobsAtOnceIsAnIncident(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy().grant(Jenkins.ADMINISTER).everywhere().to("admin"));
        for (String name : List.of("api", "web", "worker")) {
            j.buildAndAssertStatus(Result.FAILURE, job(j, name, "PKIX path building failed: unable to find valid certification path"));
        }
        FailureMemory.get().awaitRecorded();

        var incidents = FailureMemory.get().incidents(0, 3, 30 * 60_000L, x -> true);
        assertEquals(1, incidents.size(), incidents.toString());
        assertEquals("api, web, worker", incidents.get(0).getJobs());
        assertEquals(null, FailureMemory.get().incidentOf("api", 1, 4, 30 * 60_000L, x -> true), "4 jobs asked: none");

        JsonNode incident = diagnose("admin", "web").path("incident");
        assertTrue(incident.path("note").asText().contains("3 jobs"), incident.toString());

        try (JenkinsRule.WebClient wc = j.createWebClient().login("admin")) {
            assertTrue(wc.goTo("job/worker/1/").getElementById("majordome-incident").getTextContent()
                    .contains("api, web, worker"));
            assertTrue(wc.goTo("majordome/health").getElementById("majordome-health-incidents").getTextContent()
                    .contains("PKIX path building failed"));
        }
    }

    @Test
    void failuresFarApartInTimeAreNoIncident() {
        long h = 3_600_000L;
        var o = List.of(
                new FailureMemory.Occurrence("f", "e", "a", 1, 0, null),
                new FailureMemory.Occurrence("f", "e", "b", 1, h, null),
                new FailureMemory.Occurrence("f", "e", "c", 1, 2 * h, null),
                new FailureMemory.Occurrence("f", "e", "a", 2, 10 * h, null),
                new FailureMemory.Occurrence("f", "e", "b", 2, 10 * h + 60_000, null),
                new FailureMemory.Occurrence("f", "e", "a", 3, 10 * h + 120_000, null));
        assertTrue(FailureMemory.clusters(o, 3, 30 * 60_000L).isEmpty(), "an hour apart, or two jobs only");
        assertEquals(1, FailureMemory.clusters(o, 2, 30 * 60_000L).size());
        assertEquals(List.of("a", "b"), FailureMemory.clusters(o, 2, 30 * 60_000L).get(0).jobs());
    }

    @Test
    void theFingerprintSkipsLinesThatOnlySaySomethingFailed() {
        assertEquals("error: could not find artifact com.acme:core:jar:<name>",
                FailureMemory.fingerprint(List.of("ERROR: script returned exit code 2",
                        "[INFO] BUILD FAILURE", "Failures: 0", "ERROR: Could not find artifact com.acme:core:jar:'1.4.2'")));
        assertEquals("error: script returned exit code #",
                FailureMemory.fingerprint(List.of("ERROR: script returned exit code 2")), "nothing better: the generic one");
        assertEquals(null, FailureMemory.fingerprint(List.of("Failures: 0, Errors: 0")));
    }
}
