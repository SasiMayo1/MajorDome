package io.jenkins.plugins.majordome.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Util;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.local.LocalModels;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Semantic search: an embedding model in Ollama (e.g. {@code nomic-embed-text}, ~300 MB) turns the question
 * and each guide into vectors, and a guide close in meaning gets points even when it shares no word with the
 * question ("dove metto la password?" and the guide on credentials). Off until an administrator names the
 * model. Guides are embedded in the background the first time they are searched, so the first questions
 * are ranked by words only; a model that does not answer leaves word search as it is.
 */
public final class Semantic {

    private static final Logger LOGGER = Logger.getLogger(Semantic.class.getName());

    /** Below this similarity a guide gets no points: unrelated texts are not at 0 with these models. */
    static final double FLOOR = 0.55;
    static final double POINTS = 40;
    static final int BATCH = 16;

    private static volatile Semantic instance;

    private final String baseUrl;
    private final String model;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Map<String, float[]> documents = new ConcurrentHashMap<>();
    private final Set<String> queued = ConcurrentHashMap.newKeySet();
    private final Map<String, float[]> questions = java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, float[]> eldest) {
            return size() > 64;
        }
    });
    private final ExecutorService indexer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MajorDome semantic index");
        t.setDaemon(true);
        return t;
    });
    private volatile long quietUntil;

    Semantic(String baseUrl, String model) {
        this.baseUrl = baseUrl;
        this.model = model;
    }

    /** The semantic search configured now, or null when it is off. */
    @CheckForNull
    public static Semantic get() {
        String model = Util.fixEmptyAndTrim(MajorDomeConfiguration.get().getEmbeddingModel());
        if (model == null) {
            return null;
        }
        String url = LocalModels.configuredOllamaUrl();
        Semantic s = instance;
        if (s == null || !s.model.equals(model) || !s.baseUrl.equals(url)) {
            synchronized (Semantic.class) {
                s = instance;
                if (s == null || !s.model.equals(model) || !s.baseUrl.equals(url)) {
                    if (s != null) {
                        s.indexer.shutdownNow();
                    }
                    s = new Semantic(url, model);
                    instance = s;
                }
            }
        }
        return s;
    }

    public String model() {
        return model;
    }

    /** How many guides have their vector. */
    public int indexed() {
        return documents.size();
    }

    /** The vector of a question, or null when the model does not answer (then only words count). */
    @CheckForNull
    float[] question(String text) {
        float[] v = questions.get(text);
        if (v != null || System.currentTimeMillis() < quietUntil) {
            return v;
        }
        try {
            v = embed(List.of("search_query: " + text), Duration.ofSeconds(5)).get(0);
            questions.put(text, v);
            return v;
        } catch (IOException | RuntimeException e) {
            fail(e);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Points for a guide close in meaning to the question; 0 until the guide is embedded. */
    double boost(float[] question, String guide) {
        String key = Util.getDigestOf(guide);
        float[] v = documents.get(key);
        if (v == null) {
            index(key, guide);
            return 0;
        }
        return points(cosine(question, v));
    }

    static double points(double cosine) {
        return cosine <= FLOOR ? 0 : (cosine - FLOOR) * POINTS;
    }

    static double cosine(float[] a, float[] b) {
        if (a.length != b.length || a.length == 0) {
            return 0;
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
    }

    private final Map<String, String> waiting = new ConcurrentHashMap<>();

    private void index(String key, String guide) {
        if (!queued.add(key)) {
            return;
        }
        waiting.put(key, guide);
        indexer.submit(this::drain);
    }

    /** Embeds the waiting guides, a batch at a time. */
    private void drain() {
        while (!waiting.isEmpty() && System.currentTimeMillis() >= quietUntil) {
            List<String> keys = new ArrayList<>(waiting.keySet()).subList(0, Math.min(BATCH, waiting.size()));
            List<String> texts = new ArrayList<>();
            for (String k : keys) {
                texts.add("search_document: " + waiting.get(k));
            }
            try {
                List<float[]> vectors = embed(texts, Duration.ofMinutes(2));
                for (int i = 0; i < keys.size(); i++) {
                    documents.put(keys.get(i), vectors.get(i));
                    waiting.remove(keys.get(i));
                }
            } catch (IOException | RuntimeException e) {
                fail(e);
                keys.forEach(k -> {
                    waiting.remove(k);
                    queued.remove(k); // tried again at a later search
                });
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void fail(Exception e) {
        // A minute of words only, instead of a timeout at every question.
        quietUntil = System.currentTimeMillis() + 60_000;
        LOGGER.log(Level.INFO, "MajorDome semantic search: " + model + " at " + baseUrl + " does not answer", e);
    }

    /** Ollama's /api/embed: one vector per text. */
    List<float[]> embed(List<String> texts, Duration timeout) throws IOException, InterruptedException {
        ObjectNode body = Json.object().put("model", model);
        ArrayNode input = body.putArray("input");
        texts.forEach(input::add);
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/api/embed")).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8)).build();
        HttpResponse<String> rsp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (rsp.statusCode() != 200) {
            throw new IOException("HTTP " + rsp.statusCode() + " from Ollama: " + rsp.body());
        }
        JsonNode embeddings = Json.parse(rsp.body()).path("embeddings");
        if (!embeddings.isArray() || embeddings.size() != texts.size()) {
            throw new IOException("Ollama returned no embeddings for " + model);
        }
        List<float[]> out = new ArrayList<>();
        for (JsonNode e : embeddings) {
            float[] v = new float[e.size()];
            for (int i = 0; i < v.length; i++) {
                v[i] = (float) e.get(i).asDouble();
            }
            out.add(v);
        }
        return out;
    }

    /** Waits until no guide waits for its vector: for tests. */
    void awaitIndexed() throws InterruptedException {
        for (int i = 0; i < 200 && !waiting.isEmpty(); i++) {
            Thread.sleep(50);
        }
    }
}
