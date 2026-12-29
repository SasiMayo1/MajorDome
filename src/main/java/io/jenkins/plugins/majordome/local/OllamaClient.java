package io.jenkins.plugins.majordome.local;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.jenkins.plugins.majordome.util.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The parts of Ollama's native API that MajorDome uses to manage local models: version, installed models,
 * pull (with progress), create (a variant with a larger context) and delete. Chat goes through the
 * OpenAI-compatible endpoint, see {@link io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider}.
 */
public final class OllamaClient {

    public static final String DEFAULT_URL = "http://localhost:11434";

    private final String baseUrl;
    private final HttpClient http;

    public OllamaClient(String baseUrl) {
        this.baseUrl = normalize(baseUrl);
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    /** {@code http://host:11434}, without a trailing slash or the {@code /v1} of the OpenAI-compatible API. */
    public static String normalize(String url) {
        String u = url == null || url.isBlank() ? DEFAULT_URL : url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.endsWith("/v1")) {
            u = u.substring(0, u.length() - 3);
        }
        return u;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    /** The server version, e.g. {@code 0.5.7}. Throws when Ollama does not answer. */
    public String version() throws IOException, InterruptedException {
        return get("/api/version").path("version").asText();
    }

    /** Names of the installed models, e.g. {@code qwen2.5:3b}. */
    public List<String> installed() throws IOException, InterruptedException {
        List<String> names = new ArrayList<>();
        for (JsonNode m : get("/api/tags").path("models")) {
            names.add(m.path("name").asText());
        }
        return names;
    }

    /** One line of pull progress. {@code total} and {@code completed} are bytes, 0 when unknown. */
    public record Progress(String status, long total, long completed) {}

    /**
     * Downloads {@code model}, reporting progress, and returns when it is complete. Interrupting the thread
     * stops waiting; Ollama keeps what it downloaded and resumes on the next pull.
     */
    public void pull(String model, Consumer<Progress> onProgress) throws IOException, InterruptedException {
        ObjectNode body = Json.object().put("model", model).put("stream", true);
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/api/pull"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body)))
                .build();
        HttpResponse<InputStream> rsp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        try (BufferedReader in = new BufferedReader(new InputStreamReader(rsp.body(), StandardCharsets.UTF_8))) {
            if (rsp.statusCode() != 200) {
                throw new IOException("Ollama answered HTTP " + rsp.statusCode() + ": " + error(in));
            }
            String line;
            while ((line = in.readLine()) != null) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                if (line.isBlank()) {
                    continue;
                }
                JsonNode event = Json.parse(line);
                if (event.hasNonNull("error")) {
                    throw new IOException(event.path("error").asText());
                }
                onProgress.accept(new Progress(
                        event.path("status").asText(""), event.path("total").asLong(), event.path("completed").asLong()));
            }
        }
    }

    /**
     * Loads {@code model} into memory and keeps it there until Ollama stops: the first question then does not
     * wait for the load (about 20 s for a 3B on CPU), nor does one after a quiet hour.
     */
    public void keepLoaded(String model) throws IOException, InterruptedException {
        send("POST", "/api/generate", Json.object().put("model", model).put("keep_alive", -1));
    }

    /** Creates (or replaces) model {@code name}: {@code from} with these Ollama parameters. */
    public void createVariant(String name, String from, java.util.Map<String, Number> parameters)
            throws IOException, InterruptedException {
        ObjectNode body = Json.object().put("model", name).put("from", from).put("stream", false);
        ObjectNode params = body.putObject("parameters");
        parameters.forEach((k, v) -> {
            if (v instanceof Integer i) {
                params.put(k, i);
            } else {
                params.put(k, v.doubleValue());
            }
        });
        JsonNode rsp = send("POST", "/api/create", body);
        if (!"success".equals(rsp.path("status").asText())) {
            throw new IOException("Ollama could not create " + name + ": " + Json.write(rsp));
        }
    }

    public void delete(String model) throws IOException, InterruptedException {
        send("DELETE", "/api/delete", Json.object().put("model", model));
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(10)).GET().build();
        return parse(http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
    }

    private JsonNode send(String method, String path, JsonNode body) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofMinutes(5))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(Json.write(body)))
                .build();
        return parse(http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
    }

    private static JsonNode parse(HttpResponse<String> rsp) throws IOException {
        String text = rsp.body() == null ? "" : rsp.body();
        if (rsp.statusCode() != 200) {
            String message = text;
            try {
                message = Json.parse(text).path("error").asText(text);
            } catch (IOException e) {
                // not JSON: keep the text
            }
            throw new IOException("Ollama answered HTTP " + rsp.statusCode() + ": " + message);
        }
        return text.isBlank() ? Json.object() : Json.parse(text);
    }

    private static String error(BufferedReader in) throws IOException {
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = in.readLine()) != null && sb.length() < 500) {
            sb.append(line);
        }
        try {
            return Json.parse(sb.toString()).path("error").asText(sb.toString());
        } catch (IOException e) {
            return sb.toString();
        }
    }
}
