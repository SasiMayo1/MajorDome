package io.jenkins.plugins.majordome.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import hudson.model.Item;
import hudson.util.Secret;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.util.Json;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Runs the real {@link AnthropicProvider} (official SDK, inside the Jenkins classloader) against a local
 * server that speaks the Messages API, so the wire format is checked without an API key.
 */
@WithJenkins
class AnthropicProviderTest {

    private static final String API_KEY = "sk-ant-test-0000000000000000";

    private record Recorded(Headers headers, JsonNode body) {}

    private record Canned(int status, String json) {}

    private JenkinsRule j;
    private AnthropicProvider provider;
    private HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private final Deque<Canned> responses = new ArrayDeque<>();

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, MajorDomePermissions.USE).everywhere().to("dev"));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            // Copy: the exchange's header map is not guaranteed to outlive the exchange.
            Headers headers = new Headers();
            exchange.getRequestHeaders().forEach(headers::put);
            requests.add(new Recorded(headers, Json.parse(body)));
            Canned next;
            synchronized (responses) {
                next = responses.isEmpty() ? new Canned(500, "{}") : responses.poll();
            }
            boolean sse = next.status() == 200 && Json.parse(body).path("stream").asBoolean(false);
            byte[] out = (sse ? toEvents(next.json()) : next.json()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", sse ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(next.status(), out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();

        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(
                CredentialsScope.GLOBAL, "anthropic-test", "test key", Secret.fromString(API_KEY)));
        SystemCredentialsProvider.getInstance().save();

        provider = new AnthropicProvider("anthropic-test");
        provider.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        MajorDomeConfiguration.get().setProvider(provider);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void respond(int status, String json) {
        synchronized (responses) {
            responses.add(new Canned(status, json));
        }
    }

    private static String message(String id, String stopReason, String content) {
        return "{\"id\":\"" + id + "\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\","
                + "\"content\":" + content + ",\"stop_reason\":\"" + stopReason + "\",\"stop_sequence\":null,"
                + "\"usage\":{\"input_tokens\":120,\"output_tokens\":30}}";
    }

    /**
     * The same message as the Messages API streams it: a ping, then each content block in pieces (text
     * split in two deltas, tool input as one JSON delta), then the stop reason and final usage.
     */
    private static String toEvents(String messageJson) {
        try {
            JsonNode m = Json.parse(messageJson);
            StringBuilder out = new StringBuilder();
            event(out, Json.object().put("type", "ping"));
            ObjectNode start = ((ObjectNode) m.deepCopy());
            start.putArray("content");
            start.putNull("stop_reason");
            start.putObject("usage").put("input_tokens", m.path("usage").path("input_tokens").asInt()).put("output_tokens", 1);
            ObjectNode messageStart = Json.object().put("type", "message_start");
            messageStart.set("message", start);
            event(out, messageStart);
            int index = 0;
            for (JsonNode block : m.path("content")) {
                ObjectNode blockStart = Json.object().put("type", "content_block_start").put("index", index);
                if ("text".equals(block.path("type").asText())) {
                    blockStart.putObject("content_block").put("type", "text").put("text", "");
                    event(out, blockStart);
                    String text = block.path("text").asText();
                    int half = text.length() / 2;
                    for (String part : List.of(text.substring(0, half), text.substring(half))) {
                        ObjectNode delta = Json.object().put("type", "content_block_delta").put("index", index);
                        delta.putObject("delta").put("type", "text_delta").put("text", part);
                        event(out, delta);
                    }
                } else {
                    ObjectNode toolUse = blockStart.putObject("content_block");
                    toolUse.put("type", "tool_use").put("id", block.path("id").asText()).put("name", block.path("name").asText());
                    toolUse.putObject("input");
                    event(out, blockStart);
                    ObjectNode delta = Json.object().put("type", "content_block_delta").put("index", index);
                    delta.putObject("delta").put("type", "input_json_delta").put("partial_json", block.path("input").toString());
                    event(out, delta);
                }
                event(out, Json.object().put("type", "content_block_stop").put("index", index));
                index++;
            }
            ObjectNode messageDelta = Json.object().put("type", "message_delta");
            messageDelta.putObject("delta").put("stop_reason", m.path("stop_reason").asText()).putNull("stop_sequence");
            messageDelta.putObject("usage").put("output_tokens", m.path("usage").path("output_tokens").asInt());
            event(out, messageDelta);
            event(out, Json.object().put("type", "message_stop"));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void event(StringBuilder out, ObjectNode data) {
        out.append("event: ").append(data.path("type").asText()).append('\n')
                .append("data: ").append(data).append("\n\n");
    }

    private Page chat(String text) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().login("dev").withThrowExceptionOnFailingStatusCode(false);
        JsonNode issuer = Json.parse(wc.goTo("crumbIssuer/api/json", "application/json")
                .getWebResponse().getContentAsString());
        WebRequest req = new WebRequest(new URL(j.getURL(), "majordome/chat"), HttpMethod.POST);
        req.setAdditionalHeader("Content-Type", "application/json");
        req.setAdditionalHeader(issuer.path("crumbRequestField").asText(), issuer.path("crumb").asText());
        req.setRequestBody(Json.object().put("message", text).toString());
        return wc.getPage(req);
    }

    @Test
    void toolLoopOverTheWire() throws Exception {
        j.createFreeStyleProject("demo");
        respond(200, message("msg_1", "tool_use",
                "[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_job\",\"input\":{\"job\":\"demo\"}}]"));
        respond(200, message("msg_2", "end_turn",
                "[{\"type\":\"text\",\"text\":\"The job demo has never been built.\"}]"));

        Page page = chat("Tell me about the job demo");

        assertEquals(200, page.getWebResponse().getStatusCode(), page.getWebResponse().getContentAsString());
        JsonNode reply = Json.parse(page.getWebResponse().getContentAsString());
        assertEquals("The job demo has never been built.", reply.path("reply").asText());
        assertEquals(2, requests.size());

        // First request: auth header, beta header, cached system prompt, effort, tool schema.
        Recorded first = requests.get(0);
        // The SDK picks the auth header (x-api-key, or Authorization: Bearer in 3.x); either carries the key.
        String auth = first.headers().getFirst("Authorization");
        assertTrue(API_KEY.equals(first.headers().getFirst("x-api-key")) || ("Bearer " + API_KEY).equals(auth),
                "API key sent in an auth header");
        assertTrue(first.headers().containsKey("Anthropic-version"));
        assertTrue(first.headers().getFirst("anthropic-beta").contains(AnthropicProvider.FALLBACK_BETA));
        JsonNode body = first.body();
        assertTrue(body.path("stream").asBoolean(), "streams by default");
        assertEquals("claude-opus-5-5", body.path("model").asText());
        assertEquals("ephemeral", body.path("system").path(0).path("cache_control").path("type").asText());
        assertEquals("medium", body.path("output_config").path("effort").asText());
        assertEquals("default", body.path("fallbacks").asText());
        JsonNode getJob = null;
        for (JsonNode tool : body.path("tools")) {
            if ("get_job".equals(tool.path("name").asText())) {
                getJob = tool;
            }
        }
        assertTrue(getJob != null, "get_job offered to the model");
        assertEquals("job", getJob.path("input_schema").path("required").path(0).asText());
        assertFalse(getJob.path("input_schema").path("additionalProperties").asBoolean(true));
        assertFalse(body.toString().contains(API_KEY), "API key only in the header");

        // Second request: the assistant tool_use is echoed back, followed by the tool_result.
        JsonNode messages = requests.get(1).body().path("messages");
        assertEquals(3, messages.size());
        assertEquals("assistant", messages.path(1).path("role").asText());
        assertEquals("toolu_1", messages.path(1).path("content").path(0).path("id").asText());
        JsonNode result = messages.path(2).path("content").path(0);
        assertEquals("tool_result", result.path("type").asText());
        assertEquals("toolu_1", result.path("tool_use_id").asText());
        assertTrue(result.path("content").toString().contains("demo"));
    }

    @Test
    void streamsTextAsItArrives() throws Exception {
        respond(200, message("msg_1", "end_turn", "[{\"type\":\"text\",\"text\":\"Hello from a stream!\"}]"));
        List<String> deltas = new ArrayList<>();

        LlmResponse response = provider.chat(
                new LlmRequest("system", List.of(ChatMessage.user("hi")), List.of()), deltas::add);

        assertEquals(List.of("Hello from", " a stream!"), deltas);
        assertEquals("Hello from a stream!", response.message().getText());
        assertEquals(LlmResponse.StopReason.END_TURN, response.stopReason());
        assertEquals(120, response.inputTokens());
        assertEquals(30, response.outputTokens());
    }

    @Test
    void streamingCanBeTurnedOff() throws Exception {
        provider.setStream(false);
        respond(200, message("msg_1", "end_turn", "[{\"type\":\"text\",\"text\":\"All at once\"}]"));
        List<String> deltas = new ArrayList<>();

        LlmResponse response = provider.chat(
                new LlmRequest("system", List.of(ChatMessage.user("hi")), List.of()), deltas::add);

        assertTrue(deltas.isEmpty());
        assertEquals("All at once", response.message().getText());
        assertFalse(requests.get(0).body().path("stream").asBoolean(false));
    }

    @Test
    void writeToolIsOnlyProposed() throws Exception {
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.BUILD, MajorDomePermissions.USE).everywhere().to("dev"));
        var job = j.createFreeStyleProject("demo");
        respond(200, message("msg_1", "tool_use",
                "[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"trigger_build\",\"input\":{\"job\":\"demo\"}}]"));
        respond(200, message("msg_2", "end_turn",
                "[{\"type\":\"text\",\"text\":\"I proposed a build; please confirm.\"}]"));

        Page page = chat("Build demo");

        assertEquals(200, page.getWebResponse().getStatusCode(), page.getWebResponse().getContentAsString());
        JsonNode reply = Json.parse(page.getWebResponse().getContentAsString());
        assertEquals(1, reply.path("proposals").size());
        assertEquals("trigger_build", reply.path("proposals").path(0).path("tool").asText());
        j.waitUntilNoActivity();
        assertEquals(0, job.getBuilds().size(), "nothing runs before the user confirms");
    }

    @Test
    void authenticationErrorIsReported() throws Exception {
        respond(401, "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}}");

        Page page = chat("hi");

        assertEquals(502, page.getWebResponse().getStatusCode());
        String body = page.getWebResponse().getContentAsString();
        assertTrue(body.contains("401"), body);
        assertFalse(body.contains(API_KEY), "the key never appears in the error");
    }
}
