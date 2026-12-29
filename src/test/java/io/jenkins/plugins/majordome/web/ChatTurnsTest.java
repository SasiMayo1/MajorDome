package io.jenkins.plugins.majordome.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.agent.ChatService;
import io.jenkins.plugins.majordome.agent.ConversationStore;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import io.jenkins.plugins.majordome.llm.LlmException;
import io.jenkins.plugins.majordome.llm.LlmProvider;
import io.jenkins.plugins.majordome.llm.LlmRequest;
import io.jenkins.plugins.majordome.llm.LlmResponse;
import io.jenkins.plugins.majordome.util.Json;
import java.net.URL;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Turns run in the background: busy users, attaching again, stopping, confirming during a turn. */
@WithJenkins
class ChatTurnsTest {

    private JenkinsRule j;
    private ScriptedProvider script;
    private GatedProvider model;

    /** Waits at a gate before each model call, so a test can look at a turn while it runs. */
    static final class GatedProvider extends LlmProvider {
        final transient ScriptedProvider delegate;
        transient volatile CountDownLatch entered = new CountDownLatch(1);
        transient volatile CountDownLatch gate = new CountDownLatch(1);

        GatedProvider(ScriptedProvider delegate) {
            this.delegate = delegate;
        }

        @Override
        public LlmResponse chat(LlmRequest request) throws LlmException, InterruptedException {
            return chat(request, d -> {});
        }

        @Override
        public LlmResponse chat(LlmRequest request, Consumer<String> onTextDelta) throws InterruptedException {
            entered.countDown();
            gate.await();
            return delegate.chat(request, onTextDelta);
        }

        @Override
        public String fingerprint() {
            return "gated";
        }
    }

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.BUILD, MajorDomePermissions.USE).everywhere().to("dev"));
        script = new ScriptedProvider();
        model = new GatedProvider(script);
        MajorDomeConfiguration.get().setProvider(model);
    }

    private ChatTurn startAsDev(String message) throws Exception {
        return ChatTurns.get().start(
                User.getById("dev", true).impersonate2(),
                new ChatService(model, 10, Duration.ofMinutes(10)),
                ConversationStore.get().forUser("dev"),
                message,
                null);
    }

    private static void awaitFinished(ChatTurn turn) throws InterruptedException {
        for (int i = 0; i < 200 && !turn.isFinished(); i++) {
            Thread.sleep(50);
        }
        assertTrue(turn.isFinished(), "turn did not finish");
    }

    /**
     * A client for the chat API, signed in as dev, without JavaScript. With JavaScript the page shown
     * after login runs the chat script, which follows the running turn's event stream, and HtmlUnit
     * waits about 20 s for it to finish.
     */
    private JenkinsRule.WebClient apiClient() throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        return wc.login("dev");
    }

    private Page post(JenkinsRule.WebClient wc, String path, String json) throws Exception {
        WebRequest req = new WebRequest(new URL(j.getURL(), path), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setRequestBody(json);
        JsonNode issuer = Json.parse(wc.goTo("crumbIssuer/api/json", "application/json").getWebResponse().getContentAsString());
        req.setAdditionalHeader(issuer.path("crumbRequestField").asText(), issuer.path("crumb").asText());
        return wc.getPage(req);
    }

    @Test
    void aSecondMessageWhileAReplyIsBeingWrittenIsRefused() throws Exception {
        script.text("first");
        ChatTurn turn = startAsDev("hi");
        assertTrue(model.entered.await(10, TimeUnit.SECONDS));

        assertThrows(ChatTurns.BusyException.class, () -> startAsDev("again"));
        JenkinsRule.WebClient wc = apiClient().withThrowExceptionOnFailingStatusCode(false);
        Page page = post(wc, "majordome/chatStream", "{\"message\":\"again\"}");
        assertEquals(409, page.getWebResponse().getStatusCode());

        model.gate.countDown();
        awaitFinished(turn);
    }

    @Test
    void aReloadedPageAttachesAgainAndGetsWhatItMissed() throws Exception {
        script.streaming().text("Hello there");
        ChatTurn turn = startAsDev("hi");
        assertTrue(model.entered.await(10, TimeUnit.SECONDS));

        JenkinsRule.WebClient wc = apiClient();
        JsonNode history = Json.parse(wc.goTo("majordome/history", "application/json").getWebResponse().getContentAsString());
        assertEquals(turn.getId(), history.path("turn").asText(), "the history names the running turn");
        assertEquals("USER", history.path("entries").path(0).path("kind").asText(), "read without waiting for the turn");

        model.gate.countDown();
        awaitFinished(turn);

        String all = wc.goTo("majordome/turnEvents?id=" + turn.getId() + "&after=-1", "text/event-stream").getWebResponse().getContentAsString();
        assertTrue(all.startsWith("id: 0\nevent: turn\n"), all);
        assertTrue(all.contains("event: text\ndata: {\"delta\":\"Hell\"}"), all);
        assertTrue(all.contains("event: done\n"), all);

        String rest = wc.goTo("majordome/turnEvents?id=" + turn.getId() + "&after=2", "text/event-stream").getWebResponse().getContentAsString();
        assertFalse(rest.contains("event: turn"), rest);
        assertTrue(rest.startsWith("id: 3\n"), rest);

        JsonNode after = Json.parse(wc.goTo("majordome/history", "application/json").getWebResponse().getContentAsString());
        assertTrue(after.path("turn").isMissingNode(), "no running turn any more");

        JenkinsRule.WebClient other = apiClient().withThrowExceptionOnFailingStatusCode(false);
        assertEquals(404, other.goTo("majordome/turnEvents?id=nope&after=-1", "application/json").getWebResponse().getStatusCode());
    }

    @Test
    void stopEndsTheTurnAndKeepsTheHistoryUsable() throws Exception {
        script.text("never shown").text("second answer");
        ChatTurn turn = startAsDev("hi");
        assertTrue(model.entered.await(10, TimeUnit.SECONDS));

        JenkinsRule.WebClient wc = apiClient();
        post(wc, "majordome/cancel", "{}");
        awaitFinished(turn);
        String events = wc.goTo("majordome/turnEvents?id=" + turn.getId() + "&after=-1", "text/event-stream").getWebResponse().getContentAsString();
        assertTrue(events.contains("event: error\ndata: {\"error\":\"Stopped.\"}"), events);

        // The next message works: the stopped turn left nothing half-done in the model history.
        model.gate = new CountDownLatch(0);
        Page page = post(wc, "majordome/chat", "{\"message\":\"again\"}");
        assertEquals(200, page.getWebResponse().getStatusCode());
        JsonNode reply = Json.parse(page.getWebResponse().getContentAsString());
        assertNotNull(reply.path("reply").asText(null));
    }

    @Test
    void aProposalCanBeConfirmedWhileAnotherReplyIsBeingWritten() throws Exception {
        FreeStyleProject app = j.createFreeStyleProject("app");
        model.gate = new CountDownLatch(0);
        script.toolCall("trigger_build", "{\"job\":\"app\"}").text("Proposed.").text("Later answer");
        JenkinsRule.WebClient wc = apiClient();
        JsonNode first = Json.parse(post(wc, "majordome/chat", "{\"message\":\"build app\"}").getWebResponse().getContentAsString());
        String actionId = first.path("proposals").path(0).path("id").asText();

        model.gate = new CountDownLatch(1);
        model.entered = new CountDownLatch(1);
        ChatTurn turn = startAsDev("something slow");
        assertTrue(model.entered.await(10, TimeUnit.SECONDS), "the turn holds the conversation");

        long t0 = System.nanoTime();
        JsonNode decision = Json.parse(post(wc, "majordome/confirm", "{\"id\":\"" + actionId + "\"}").getWebResponse().getContentAsString());
        assertEquals("EXECUTED", decision.path("status").asText(), decision.toString());
        assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(20), "did not wait for the running turn");

        model.gate.countDown();
        awaitFinished(turn);
        j.waitUntilNoActivity();
        assertEquals(1, app.getBuilds().size());
    }

    @Test
    void theChatPageScriptLoadsWithoutErrors() throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().login("dev");
        wc.getOptions().setJavaScriptEnabled(true);
        wc.getOptions().setThrowExceptionOnScriptError(true);
        wc.goTo("majordome/");
        wc.waitForBackgroundJavaScript(2_000);
    }
}
