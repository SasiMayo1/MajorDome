package io.jenkins.plugins.majordome.knowledge;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Which questions get reference text from the agent: general Jenkins questions, not questions about jobs. */
@WithJenkins
class ReferenceTest {

    /** Questions about this Jenkins' jobs and builds (from the benchmark): no reference needed. */
    static final List<String> ABOUT_THIS_JENKINS = List.of(
            "Perché è fallita questa build?",
            "Why is demo-fail failing?",
            "Which tests are failing in demo-fail, and since which build?",
            "Quali commit sono entrati nell'ultima build di demo-fail?",
            "In quale stage si è rotta l'ultima build di pipe-deploy?",
            "Which jobs are currently failing?",
            "Com'è andata l'ultima build di backend?",
            "Which artifacts did the last build of demo-ok produce?",
            "Fai partire una build di demo-ok",
            "Please start a build of demo-okk",
            "Riassumi il log di questa build",
            "mi controlli l'ultima build?",
            "demo-fail è fallita, perchè?",
            "la build #2 di demo-fail");

    /** General Jenkins questions: the reference must be there. */
    static final List<String> GENERAL = List.of(
            "Come scrivo un Jenkinsfile dichiarativo con due stage, build e test?",
            "How do I use a username and password credential in a Pipeline?",
            "Come faccio a far partire un job tutte le notti alle 2?",
            "Cosa significa l'errore \"No such DSL method 'sshagent' found among steps\"?",
            "What is the right way to back up Jenkins?",
            "Come configuro un agent Docker?",
            "How do I send an email when the build fails?",
            "mi spieghi questo errore? ERROR: Error cloning remote repo origin\n"
                    + "stderr: fatal: detected dubious ownership in repository at /home/jenkins/agent/workspace/x");

    @org.junit.jupiter.api.BeforeEach
    void jobs(JenkinsRule j) throws Exception {
        for (String name : List.of("demo-ok", "demo-fail", "pipe-deploy", "injected")) {
            j.createFreeStyleProject(name);
        }
    }

    /** Prints the best guide of each question, to choose {@link Reference#AUTO_THRESHOLD}. */
    @Test
    void calibration() {
        for (String q : ABOUT_THIS_JENKINS) {
            print("about-this", q);
        }
        for (String q : GENERAL) {
            print("general   ", q);
        }
    }

    private static void print(String kind, String q) {
        List<JenkinsDocs.Doc> docs = Reference.search(q, 6).stream()
                .filter(d -> d.exact() || !d.source().startsWith("Pipeline step")).toList();
        System.out.printf("[calibration] %s %5.1f %s -> %s%n", kind,
                docs.isEmpty() ? 0 : docs.get(0).score(), q, docs.isEmpty() ? "-" : docs.get(0).title());
    }

    @Test
    void knownErrorsComeFromTheBasicsSheet() {
        List<Reference.KnownError> catalog = Reference.knownErrorCatalog();
        assertTrue(catalog.size() >= 7, catalog.toString());
        String ref = Reference.forQuestion("My Jenkinsfile fails with \"Required context class hudson.FilePath is"
                + " missing\". Why?", 2, 2500);
        assertNotNull(ref);
        assertTrue(ref.startsWith("## Known Jenkins error"), ref);
        assertTrue(ref.contains("outside node { }"), ref);
        assertTrue(Reference.forQuestion("Scripts not permitted to use method groovy.json.JsonSlurper parseText", 2, 2500)
                .contains("In-process Script Approval"));
    }

    @Test
    void secretsInterpolatedByGroovyAreFlagged() {
        String ref = Reference.forQuestion("Nella pipeline uso sh \"curl -u ${USER}:${PASS} https://repo.example.com\""
                + " dentro withCredentials. Va bene così?", 2, 2500);
        assertNotNull(ref);
        assertTrue(ref.contains("is NOT safe"), ref);
        assertNull(Reference.codeChecks("sh 'curl -u \"$USER:$PASS\" https://repo.example.com' in withCredentials")
                .stream().findFirst().orElse(null), "single quotes are fine");
    }

    @Test
    void generalQuestionsGetTheReferenceAndJobQuestionsDoNot() {
        for (String q : ABOUT_THIS_JENKINS) {
            assertNull(Reference.forQuestion(q, 2, 2500), q);
        }
        for (String q : GENERAL) {
            assertNotNull(Reference.forQuestion(q, 2, 2500), q);
        }
        String dsl = Reference.forQuestion(GENERAL.get(3), 2, 2500);
        assertTrue(dsl.startsWith("## Step 'sshagent' is not installed on this Jenkins"), dsl);
    }
}
