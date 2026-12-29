package io.jenkins.plugins.majordome.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.Item;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import io.jenkins.plugins.majordome.util.Json;
import java.net.URL;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class MajorDomeRootActionTest {

    private JenkinsRule j;
    private ScriptedProvider model;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, MajorDomePermissions.USE).everywhere().to("dev")
                .grant(Jenkins.READ, Item.READ).everywhere().to("outsider"));
        model = new ScriptedProvider();
        MajorDomeConfiguration.get().setProvider(model);
    }

    private Page post(JenkinsRule.WebClient wc, String path, String json, boolean crumb) throws Exception {
        WebRequest req = new WebRequest(new URL(j.getURL(), path), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setRequestBody(json);
        if (crumb) {
            // Same as the browser UI: crumb as a header, since the body is JSON.
            JsonNode issuer = Json.parse(wc.goTo("crumbIssuer/api/json", "application/json")
                    .getWebResponse().getContentAsString());
            req.setAdditionalHeader(issuer.path("crumbRequestField").asText(), issuer.path("crumb").asText());
        }
        return wc.getPage(req);
    }

    @Test
    void chatEndpointReturnsReply() throws Exception {
        model.text("Hello from the model");
        JenkinsRule.WebClient wc = j.createWebClient().login("dev");
        JsonNode empty = Json.parse(wc.goTo("majordome/history?page=/", "application/json").getWebResponse().getContentAsString());
        assertEquals(3, empty.path("suggestions").size(), "an empty chat offers questions to start from");

        Page page = post(wc, "majordome/chat", "{\"message\":\"hi\",\"page\":\"/\"}", true);

        assertEquals(200, page.getWebResponse().getStatusCode());
        JsonNode body = Json.parse(page.getWebResponse().getContentAsString());
        assertEquals("Hello from the model", body.path("reply").asText());

        JsonNode history = Json.parse(wc.goTo("majordome/history", "application/json").getWebResponse().getContentAsString());
        assertEquals(2, history.path("entries").size());
        assertTrue(history.path("suggestions").isMissingNode(), "not once the conversation started");
    }

    @Test
    void aFailedBuildLinksToTheChatWithItsQuestionWritten() throws Exception {
        hudson.model.FreeStyleProject app = j.createFreeStyleProject("app");
        j.buildAndAssertSuccess(app);
        app.getBuildersList().add(new org.jvnet.hudson.test.FailureBuilder());
        j.buildAndAssertStatus(hudson.model.Result.FAILURE, app);

        String failed = j.createWebClient().login("dev").goTo("job/app/2/").getWebResponse().getContentAsString();
        assertTrue(failed.contains("/majordome/?ask=Why+did+build+%232+of+app+fail%3F"), "the side panel links to the chat");
        String ok = j.createWebClient().login("dev").goTo("job/app/1/").getWebResponse().getContentAsString();
        assertTrue(!ok.contains("/majordome/?ask="), "not on a build that succeeded");
        String outsider = j.createWebClient().login("outsider").goTo("job/app/2/").getWebResponse().getContentAsString();
        assertTrue(!outsider.contains("/majordome/?ask="), "not for who cannot use MajorDome");
    }

    @Test
    void aWrongAnswerIsKeptWithItsConversationForTheAdministrators() throws Exception {
        model.text("The build failed because of password=hunter2 in the log.").text("Second reply.");
        JenkinsRule.WebClient wc = j.createWebClient().login("dev");
        post(wc, "majordome/chat", "{\"message\":\"hello there\",\"page\":\"/\"}", true);
        post(wc, "majordome/chat", "{\"message\":\"and then?\",\"page\":\"/\"}", true);

        Page page = post(wc, "majordome/feedback", "{\"ordinal\":0,\"note\":\"it is not the password\"}", true);
        assertEquals(200, page.getWebResponse().getStatusCode());
        String id = Json.parse(page.getWebResponse().getContentAsString()).path("id").asText();

        var store = io.jenkins.plugins.majordome.feedback.FeedbackStore.get();
        var reports = store.list(10);
        assertEquals(1, reports.size());
        assertEquals("dev", reports.get(0).user());
        assertEquals("hello there", reports.get(0).question());
        assertTrue(reports.get(0).reply().contains("password=[REDACTED]"), "secrets redacted: " + reports.get(0).reply());
        JsonNode saved = Json.parse(store.read(id));
        assertEquals(2, saved.path("conversation").size(), "up to the reported reply, not after it");
        assertEquals("it is not the password", saved.path("note").asText());

        wc.setThrowExceptionOnFailingStatusCode(false);
        assertEquals(400, post(wc, "majordome/feedback", "{\"ordinal\":5}", true).getWebResponse().getStatusCode());
        assertEquals(null, store.read("../../secrets/master"), "ids are checked");
        assertTrue(store.delete(id));
        assertEquals(0, store.count());
    }

    @Test
    void aModelThatDoesNotAnswerIsExplainedInWords() throws Exception {
        int port;
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            port = free.getLocalPort(); // closed: nothing listens there
        }
        MajorDomeConfiguration.get().setProvider(
                new io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider("http://127.0.0.1:" + port + "/v1", "qwen2.5:3b"));
        JenkinsRule.WebClient wc = j.createWebClient().login("dev");
        wc.setThrowExceptionOnFailingStatusCode(false);
        String body = post(wc, "majordome/chatStream", "{\"message\":\"hi\",\"page\":\"/\"}", true)
                .getWebResponse().getContentAsString();
        assertTrue(body.contains("The model does not answer: http://127.0.0.1:" + port + "/v1 cannot be reached"), body);
        assertTrue(body.contains("Tell an administrator."), body);
        assertTrue(!body.contains("ConnectException"), "no Java in the user's message: " + body);
    }

    @Test
    void chatStreamSendsEventsThenDone() throws Exception {
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.BUILD, MajorDomePermissions.USE).everywhere().to("dev"));
        j.createFreeStyleProject("app");
        model.streaming()
                .toolCall("trigger_build", "{\"job\":\"app\"}")
                .text("Proposed a build.\nConfirm it below.");
        JenkinsRule.WebClient wc = j.createWebClient().login("dev");

        Page page = post(wc, "majordome/chatStream", "{\"message\":\"build app\",\"page\":\"/\"}", true);

        assertEquals(200, page.getWebResponse().getStatusCode());
        assertTrue(page.getWebResponse().getContentType().startsWith("text/event-stream"));
        String body = page.getWebResponse().getContentAsString();
        int tool = body.indexOf("event: tool\ndata: {\"name\":\"trigger_build\"}");
        int proposal = body.indexOf("event: proposal\n");
        int text = body.indexOf("event: text\ndata: {\"delta\":\"I prepared this change");
        int done = body.indexOf("event: done\n");
        assertTrue(tool >= 0 && proposal > tool && text > proposal && done > text, body);
        // Every data line is a single line of JSON, even when the text contains newlines.
        for (String line : body.split("\n")) {
            if (line.startsWith("data: ")) {
                Json.parse(line.substring("data: ".length()));
            }
        }
        JsonNode result = Json.parse(body.substring(body.indexOf("data: ", done) + 6).split("\n")[0]);
        assertEquals("I prepared this change for you: «Start a build of 'app'». You can confirm or reject it below.",
                result.path("reply").asText());
        assertEquals(1, result.path("proposals").size());
        assertTrue(j.jenkins.getItemByFullName("app", hudson.model.FreeStyleProject.class).getBuilds().isEmpty());
    }

    @Test
    void chatStreamRejectsBadRequestsBeforeStreaming() throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().login("dev").withThrowExceptionOnFailingStatusCode(false);

        Page empty = post(wc, "majordome/chatStream", "{\"message\":\"  \"}", true);
        assertEquals(400, empty.getWebResponse().getStatusCode());
        assertTrue(empty.getWebResponse().getContentType().startsWith("application/json"));

        Page noCrumb = post(wc, "majordome/chatStream", "{\"message\":\"hi\"}", false);
        assertEquals(403, noCrumb.getWebResponse().getStatusCode());
        assertTrue(model.requests().isEmpty());
    }

    @Test
    void requiresUsePermission() throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().login("outsider").withThrowExceptionOnFailingStatusCode(false);
        Page page = wc.getPage(new URL(j.getURL(), "majordome/history"));
        assertEquals(403, page.getWebResponse().getStatusCode());
    }

    @Test
    void postWithoutCrumbIsRejected() throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().login("dev").withThrowExceptionOnFailingStatusCode(false);
        Page page = post(wc, "majordome/chat", "{\"message\":\"hi\"}", false);
        assertEquals(403, page.getWebResponse().getStatusCode());
        assertTrue(model.requests().isEmpty());
    }
}
