package io.jenkins.plugins.majordome.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.ProxyConfiguration;
import hudson.Util;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Text;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import jenkins.model.Jenkins;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * Claude through the Anthropic Messages API, over the JDK's HTTP client (no SDK: it weighed 40 MB in the plugin).
 * The assistant's content blocks are kept as the API returned them and sent back unchanged, as the API asks.
 */
public class AnthropicProvider extends LlmProvider {

    public static final String DEFAULT_MODEL = "claude-opus-5-5";
    static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
    static final String API_VERSION = "2023-06-01";
    static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";
    private static final Duration TIMEOUT = Duration.ofMinutes(5);

    private String credentialsId;
    private String model = DEFAULT_MODEL;
    private String baseUrl;
    private int maxTokens = 16000;
    private String effort = "medium";
    private boolean serverFallbacks = true;
    /** Boxed so configurations saved before this option existed load as "on" (XStream leaves it null). */
    private Boolean stream = Boolean.TRUE;

    @DataBoundConstructor
    public AnthropicProvider(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    public String getModel() {
        return model;
    }

    @DataBoundSetter
    public void setModel(String model) {
        this.model = Objects.requireNonNullElse(Util.fixEmptyAndTrim(model), DEFAULT_MODEL);
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    /** Optional: an AI gateway in front of the Anthropic API. */
    @DataBoundSetter
    public void setBaseUrl(String baseUrl) {
        this.baseUrl = Util.fixEmptyAndTrim(baseUrl);
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    @DataBoundSetter
    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens > 0 ? maxTokens : 16000;
    }

    public String getEffort() {
        return effort;
    }

    @DataBoundSetter
    public void setEffort(String effort) {
        this.effort = Objects.requireNonNullElse(Util.fixEmptyAndTrim(effort), "medium");
    }

    public boolean isServerFallbacks() {
        return serverFallbacks;
    }

    /** On a refusal, lets the API retry the request on a fallback model it picks. */
    @DataBoundSetter
    public void setServerFallbacks(boolean serverFallbacks) {
        this.serverFallbacks = serverFallbacks;
    }

    @Override
    public String fingerprint() {
        return "anthropic:" + model;
    }

    public boolean isStream() {
        return stream == null || stream;
    }

    /** Stream replies token by token. Turn off for gateways that do not pass server-sent events through. */
    @DataBoundSetter
    public void setStream(boolean stream) {
        this.stream = stream;
    }

    @Override
    public LlmResponse chat(LlmRequest request) throws LlmException, InterruptedException {
        HttpResponse<String> response = send(body(request, false), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw httpError(response.statusCode(), response.body());
        }
        try {
            JsonNode message = Json.parse(response.body());
            ArrayNode content = message.path("content") instanceof ArrayNode a ? a : Json.MAPPER.createArrayNode();
            return toResponse(content, message.path("stop_reason").asText(""),
                    message.path("usage").path("input_tokens").asLong(), message.path("usage").path("output_tokens").asLong());
        } catch (IOException | RuntimeException e) {
            throw new LlmException("Malformed response from the Anthropic API", e);
        }
    }

    /**
     * Streams the reply: text deltas go to {@code onTextDelta} as they arrive, and the content blocks are rebuilt
     * from the events, tool calls included. Stop is checked between events; a model that is thinking sends pings,
     * so it is noticed within seconds.
     */
    @Override
    public LlmResponse chat(LlmRequest request, Consumer<String> onTextDelta) throws LlmException, InterruptedException {
        if (!isStream()) {
            return chat(request);
        }
        HttpResponse<Stream<String>> response = send(body(request, true), HttpResponse.BodyHandlers.ofLines());
        Events events = new Events();
        try (Stream<String> lines = response.body()) {
            if (response.statusCode() / 100 != 2) {
                throw httpError(response.statusCode(), String.join("\n", lines.limit(50).toList()));
            }
            for (Iterator<String> it = lines.iterator(); it.hasNext(); ) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                String line = it.next();
                if (!line.startsWith("data:")) {
                    continue; // "event:" lines (the type is in the data too), blank separators
                }
                String data = line.substring("data:".length()).strip();
                if (data.isEmpty()) {
                    continue;
                }
                JsonNode event;
                try {
                    event = Json.parse(data);
                } catch (IOException e) {
                    throw new LlmException("Malformed event from the Anthropic API", e);
                }
                String text = events.add(event);
                if (text != null && !text.isEmpty()) {
                    onTextDelta.accept(text);
                }
                if (events.stopped) {
                    break;
                }
            }
        } catch (UncheckedIOException e) {
            throw new LlmException("Connection to the Anthropic API lost while streaming: " + e.getMessage(), e);
        }
        if (!events.stopped) {
            throw new LlmException("The Anthropic API stream ended before the reply was complete");
        }
        return toResponse(events.content(), events.stopReason, events.inputTokens, events.outputTokens);
    }

    ObjectNode body(LlmRequest request, boolean streaming) {
        ObjectNode body = Json.object();
        body.put("model", model);
        body.put("max_tokens", maxTokens);
        // The system prompt is identical for every request: cache it.
        body.putArray("system").addObject().put("type", "text").put("text", request.system())
                .putObject("cache_control").put("type", "ephemeral");
        body.putObject("output_config").put("effort", effort);
        body.set("messages", toMessages(request.messages()));
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            for (ToolSpec spec : request.tools()) {
                ObjectNode schema = Json.object().put("type", "object");
                schema.set("properties", spec.inputSchema().path("properties").isObject()
                        ? spec.inputSchema().path("properties").deepCopy() : Json.object());
                schema.set("required", spec.inputSchema().path("required").isArray()
                        ? spec.inputSchema().path("required").deepCopy() : Json.MAPPER.createArrayNode());
                schema.put("additionalProperties", false);
                ObjectNode tool = tools.addObject().put("name", spec.name()).put("description", spec.description());
                tool.set("input_schema", schema);
            }
        }
        if (serverFallbacks) {
            body.put("fallbacks", "default");
        }
        if (streaming) {
            body.put("stream", true);
        }
        return body;
    }

    private static ArrayNode toMessages(List<ChatMessage> messages) {
        ArrayNode out = Json.MAPPER.createArrayNode();
        for (ChatMessage m : messages) {
            ObjectNode msg = out.addObject();
            if (m.getRole() == ChatMessage.Role.ASSISTANT) {
                msg.put("role", "assistant");
                if (m.getNativeMessage() instanceof ArrayNode blocks) {
                    msg.set("content", blocks.deepCopy()); // as the API returned it, thinking signatures included
                } else {
                    // Text the agent wrote itself (e.g. the sentence after a proposal), or a reply whose blocks
                    // were not kept (a restart, a switch of provider): rebuilt from its text and tool calls.
                    ArrayNode blocks = msg.putArray("content");
                    String text = m.getText();
                    if (text != null && !text.isEmpty()) {
                        blocks.addObject().put("type", "text").put("text", text);
                    }
                    for (ToolCall call : m.getToolCalls()) {
                        ObjectNode use = blocks.addObject().put("type", "tool_use").put("id", call.id()).put("name", call.name());
                        use.set("input", call.input() == null ? Json.object() : call.input());
                    }
                }
                continue;
            }
            msg.put("role", "user");
            ArrayNode blocks = msg.putArray("content");
            for (ToolResult r : m.getToolResults()) {
                blocks.addObject().put("type", "tool_result").put("tool_use_id", r.toolCallId())
                        .put("content", r.content()).put("is_error", r.error());
            }
            String text = m.getText();
            if (text != null) {
                blocks.addObject().put("type", "text").put("text", text);
            }
        }
        return out;
    }

    private static LlmResponse toResponse(ArrayNode content, String stopReason, long inputTokens, long outputTokens) {
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode block : content) {
            switch (block.path("type").asText()) {
                case "text" -> {
                    if (text.length() > 0) {
                        text.append("\n\n");
                    }
                    text.append(block.path("text").asText());
                }
                case "tool_use" -> calls.add(new ToolCall(block.path("id").asText(), block.path("name").asText(),
                        block.path("input").isObject() ? block.path("input") : Json.object()));
                default -> { } // thinking and server tools: kept in the blocks, sent back as they are
            }
        }
        LlmResponse.StopReason stop = switch (stopReason) {
            case "tool_use" -> LlmResponse.StopReason.TOOL_USE;
            case "end_turn" -> LlmResponse.StopReason.END_TURN;
            case "max_tokens" -> LlmResponse.StopReason.MAX_TOKENS;
            case "refusal" -> LlmResponse.StopReason.REFUSAL;
            default -> LlmResponse.StopReason.OTHER;
        };
        ChatMessage message = ChatMessage.assistant(text.length() == 0 ? null : text.toString(), calls, content);
        return new LlmResponse(message, stop, inputTokens, outputTokens);
    }

    /** Rebuilds the content blocks of one streamed message from its events. */
    static final class Events {
        private final TreeMap<Integer, ObjectNode> blocks = new TreeMap<>();
        private final TreeMap<Integer, StringBuilder> inputs = new TreeMap<>();
        String stopReason = "";
        long inputTokens;
        long outputTokens;
        boolean stopped;

        /** Adds an event and returns the text it brought, if any. */
        @CheckForNull
        String add(JsonNode event) throws LlmException {
            int index = event.path("index").asInt();
            switch (event.path("type").asText()) {
                case "message_start" -> {
                    JsonNode usage = event.path("message").path("usage");
                    inputTokens = usage.path("input_tokens").asLong();
                    outputTokens = usage.path("output_tokens").asLong();
                }
                case "content_block_start" -> {
                    ObjectNode block = event.path("content_block").deepCopy();
                    if ("tool_use".equals(block.path("type").asText()) || "server_tool_use".equals(block.path("type").asText())) {
                        inputs.put(index, new StringBuilder());
                    }
                    blocks.put(index, block);
                }
                case "content_block_delta" -> {
                    ObjectNode block = blocks.get(index);
                    JsonNode delta = event.path("delta");
                    if (block == null) {
                        throw new LlmException("The Anthropic API sent a delta for a block it did not start");
                    }
                    switch (delta.path("type").asText()) {
                        case "text_delta" -> {
                            String t = delta.path("text").asText();
                            block.put("text", block.path("text").asText() + t);
                            return t;
                        }
                        case "input_json_delta" -> inputs.computeIfAbsent(index, k -> new StringBuilder())
                                .append(delta.path("partial_json").asText());
                        case "thinking_delta" -> block.put("thinking", block.path("thinking").asText()
                                + delta.path("thinking").asText());
                        case "signature_delta" -> block.put("signature", block.path("signature").asText()
                                + delta.path("signature").asText());
                        default -> { } // a kind of delta this version does not know: its block stays as started
                    }
                }
                case "content_block_stop" -> {
                    StringBuilder input = inputs.remove(index);
                    ObjectNode block = blocks.get(index);
                    if (input != null && block != null) {
                        try {
                            block.set("input", input.toString().isBlank() ? Json.object() : Json.parse(input.toString()));
                        } catch (IOException e) {
                            block.set("input", Json.object().put("_invalid_arguments", input.toString()));
                        }
                    }
                }
                case "message_delta" -> {
                    if (event.path("delta").path("stop_reason").isTextual()) {
                        stopReason = event.path("delta").path("stop_reason").asText();
                    }
                    outputTokens = event.path("usage").path("output_tokens").asLong(outputTokens);
                }
                case "message_stop" -> stopped = true;
                case "error" -> throw new LlmException("Anthropic API error: "
                        + Text.truncate(event.path("error").toString(), 500));
                default -> { } // ping
            }
            return null;
        }

        ArrayNode content() {
            ArrayNode out = Json.MAPPER.createArrayNode();
            blocks.values().forEach(out::add);
            return out;
        }
    }

    private <T> HttpResponse<T> send(ObjectNode body, HttpResponse.BodyHandler<T> handler)
            throws LlmException, InterruptedException {
        String apiKey = secretFor(credentialsId);
        if (apiKey == null) {
            throw new LlmException("No Anthropic API key configured (credential '" + credentialsId + "' not found)");
        }
        String url = stripSlash(Objects.requireNonNullElse(baseUrl, DEFAULT_BASE_URL)) + "/v1/messages";
        HttpRequest.Builder http = HttpRequest.newBuilder(URI.create(url))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", API_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8));
        if (serverFallbacks) {
            http.header("anthropic-beta", FALLBACK_BETA);
        }
        try {
            HttpClient client = ProxyConfiguration.newHttpClientBuilder().connectTimeout(Duration.ofSeconds(20)).build();
            return client.send(http.build(), handler);
        } catch (IOException e) {
            throw new LlmException("Cannot reach the Anthropic API: " + e.getMessage(), e);
        }
    }

    private static LlmException httpError(int status, String body) {
        String message = body;
        try {
            JsonNode error = Json.parse(body).path("error");
            if (error.path("message").isTextual()) {
                message = error.path("type").asText("error") + ": " + error.path("message").asText();
            }
        } catch (IOException | RuntimeException e) {
            // not JSON: the body as it is
        }
        return new LlmException("Anthropic API error (HTTP " + status + "): " + Text.truncate(message, 500));
    }

    private static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    @Extension
    @Symbol("anthropic")
    public static class DescriptorImpl extends LlmProviderDescriptor {

        @NonNull
        @Override
        public String getDisplayName() {
            return "Anthropic (Claude)";
        }

        @POST
        public ListBoxModel doFillCredentialsIdItems(@QueryParameter String credentialsId) {
            return credentialItems(credentialsId);
        }

        @POST
        public ListBoxModel doFillEffortItems() {
            ListBoxModel items = new ListBoxModel();
            for (String level : List.of("low", "medium", "high", "xhigh", "max")) {
                items.add(level);
            }
            return items;
        }

        @POST
        public FormValidation doCheckCredentialsId(@QueryParameter @CheckForNull String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }
            return Util.fixEmptyAndTrim(value) == null
                    ? FormValidation.error("Select a Secret text credential holding the Anthropic API key")
                    : FormValidation.ok();
        }
    }
}
