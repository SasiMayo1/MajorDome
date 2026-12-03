package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.jenkins.plugins.majordome.knowledge.JenkinsDocs;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class SearchJenkinsDocsToolTest {

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule rule) {
        j = rule;
    }

    private static JsonNode search(String query) throws Exception {
        return Json.parse(new SearchJenkinsDocsTool().execute(Json.object().put("query", query)));
    }

    private static List<String> titles(JsonNode result) {
        return java.util.stream.StreamSupport.stream(result.path("results").spliterator(), false)
                .map(r -> r.path("title").asText()).toList();
    }

    @Test
    void findsTheBundledGuide() throws Exception {
        JsonNode r = search("withCredentials username password");
        assertTrue(titles(r).contains("Using credentials in a Pipeline"), titles(r).toString());
        assertTrue(r.toString().contains("usernamePassword("));
    }

    @Test
    void italianQuestionsFindTheGuidesToo() throws Exception {
        assertTrue(titles(search("come uso le credenziali nella pipeline")).get(0).contains("credentials"), titles(search("come uso le credenziali nella pipeline")).toString());
        assertTrue(titles(search("pianificare una build ogni notte")).get(0).toLowerCase().contains("triggers"), titles(search("pianificare una build ogni notte")).toString());
        assertTrue(titles(search("come faccio il backup")).get(0).contains("Administration"), titles(search("come faccio il backup")).toString());
    }

    @Test
    void errorMessagesFindTheirExplanation() throws Exception {
        JsonNode r = search("No such DSL method sshagent");
        assertTrue(titles(r).stream().anyMatch(t -> t.contains("Common error")), titles(r).toString());
    }

    @Test
    void installedPipelineStepsAreSearchedWithTheirParameters() throws Exception {
        JsonNode r = search("echo step message");
        JsonNode echo = null;
        for (JsonNode d : r.path("results")) {
            if (d.path("title").asText().startsWith("echo:")) {
                echo = d;
            }
        }
        assertTrue(echo != null, r.toString());
        assertEquals("Pipeline step installed on this Jenkins", echo.path("source").asText());
        assertTrue(echo.path("text").asText().contains("- message (String, required)"), echo.path("text").asText());
        assertTrue(echo.path("text").asText().contains("plugin workflow-basic-steps"), echo.path("text").asText());
    }

    @Test
    void aMissingStepIsExplainedWithItsPlugin() throws Exception {
        JsonNode r = search("No such DSL method sshagent");
        JsonNode first = r.path("results").get(0);
        assertEquals("Step 'sshagent' is not installed on this Jenkins", first.path("title").asText());
        assertTrue(first.path("text").asText().contains("plugin `ssh-agent`"), first.toString());

        JsonNode installed = search("echo step");
        assertFalse(installed.toString().contains("is not installed"), "echo is installed in the test Jenkins");
        assertFalse(search("slackSend to a channel").toString().contains("is not installed"),
                "only for questions about a step or the DSL error");
    }

    @Test
    void emptyQueriesAreRefused() {
        assertThrows(ToolException.class, () -> search("come il la"));
    }

    @Test
    void unknownTopicsSaySoInsteadOfFailing() throws Exception {
        JsonNode r = search("zxqv frobnicate");
        assertEquals(0, r.path("results").size());
        assertFalse(r.path("note").asText().isEmpty());
    }

    @Test
    void queryDropsCommonWordsAndMatchesPrefixes() {
        JenkinsDocs.Query q = JenkinsDocs.Query.of("How do I use the credentials in a Jenkinsfile?");
        assertEquals(Set.of("credentials", "jenkinsfile"), q.terms());
        assertTrue(JenkinsDocs.Query.of("credential").score("Credentials", "", "") >= 3, "prefix match");
    }
}
