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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * Semantic search: an embedding model in Ollama (e.g. {@code granite-embedding:278m}, ~560 MB, English and Italian) turns the question
 * and each guide into vectors, and a guide close in meaning gets points even when it shares no word with the
 * question ("dove metto la password?" and the guide on credentials). Off until an administrator names the
 * model. Guides are embedded in the background the first time they are searched, so the first questions
 * are ranked by words only; a model that does not answer leaves word search as it is. The vectors are kept in
 * {@code $JENKINS_HOME/majordome/embeddings/<model>.json}, so that a restart does not embed every guide again.
 */
public final class Semantic {

    private static final Logger LOGGER = Logger.getLogger(Semantic.class.getName());

    /**
     * Below this similarity a guide gets no points. Similarities are measured after subtracting the guides' mean
     * vector: every text about Jenkins shares a direction, which made one guide (on triggering other jobs) the
     * closest to almost any question. Centered, unrelated texts are near 0 whatever the model. Calibrated with
     * {@code SemanticSearchBenchmark} on nomic-embed-text, granite-embedding:278m and bge-m3 (docs/BENCHMARK.md).
     */
    static final double FLOOR = 0.1;
    static final double POINTS = 40;
    /** Fewer guides than this with their vector: no points, their mean is not yet the guides' mean. */
    static final int MIN_DOCUMENTS = 5;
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
    private volatile float[] mean = new float[0];
    private volatile int meanOf = -1;
    /** Where the vectors are kept, or null to keep them in memory only. */
    @CheckForNull
    private final Path store;
    /** Guides searched since start: only their vectors are saved, so the file does not keep old guides. */
    private final Set<String> touched = ConcurrentHashMap.newKeySet();

    Semantic(String baseUrl, String model) {
        this(baseUrl, model, null);
    }

    Semantic(String baseUrl, String model, @CheckForNull Path store) {
        this.baseUrl = baseUrl;
        this.model = model;
        this.store = store;
        if (store != null) {
            indexer.submit(this::load);
        }
    }

    static Path storeFor(Path root, String model) {
        return root.resolve("majordome").resolve("embeddings").resolve(model.replaceAll("[^A-Za-z0-9._-]+", "_") + ".json");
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
                    s = new Semantic(url, model, storeFor(Jenkins.get().getRootDir().toPath(), model));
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
        touched.add(key);
        float[] v = documents.get(key);
        if (v == null) {
            index(key, guide);
            return 0;
        }
        if (documents.size() < MIN_DOCUMENTS) {
            return 0;
        }
        float[] m = mean();
        return points(cosine(minus(question, m), minus(v, m)));
    }

    /** The mean of the guides' vectors, computed again when a guide gets its vector. */
    private float[] mean() {
        int n = documents.size();
        if (n != meanOf) {
            mean = mean(List.copyOf(documents.values()));
            meanOf = n;
        }
        return mean;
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

    /** The mean of {@code vectors} (of one length); empty when there are none. */
    static float[] mean(java.util.Collection<float[]> vectors) {
        float[] m = null;
        for (float[] v : vectors) {
            if (m == null) {
                m = new float[v.length];
            }
            if (v.length != m.length) {
                continue;
            }
            for (int i = 0; i < v.length; i++) {
                m[i] += v[i] / vectors.size();
            }
        }
        return m == null ? new float[0] : m;
    }

    /** {@code a - b}, or {@code a} when the lengths differ. */
    static float[] minus(float[] a, float[] b) {
        if (a.length != b.length) {
            return a;
        }
        float[] out = new float[a.length];
        for (int i = 0; i < a.length; i++) {
            out[i] = a[i] - b[i];
        }
        return out;
    }

    private final Map<String, String> waiting = new ConcurrentHashMap<>();

    private void index(String key, String guide) {
        if (!queued.add(key)) {
            return;
        }
        waiting.put(key, guide);
        indexer.submit(this::drain);
    }

    /** Embeds the waiting guides, a batch at a time, then saves the vectors. */
    private void drain() {
        boolean added = false;
        try {
            added = embedWaiting();
        } finally {
            if (added) {
                save();
            }
        }
    }

    private boolean embedWaiting() {
        boolean added = false;
        waiting.keySet().removeIf(documents::containsKey); // searched before the saved vectors were read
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
                added = true;
            } catch (IOException | RuntimeException e) {
                fail(e);
                keys.forEach(k -> {
                    waiting.remove(k);
                    queued.remove(k); // tried again at a later search
                });
                return added;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return added;
            }
        }
        return added;
    }

    /** Reads the saved vectors; a missing or damaged file means the guides are embedded again. */
    private void load() {
        if (store == null || !Files.isRegularFile(store)) {
            return;
        }
        try {
            JsonNode saved = Json.parse(Files.readString(store, StandardCharsets.UTF_8));
            if (!model.equals(saved.path("model").asText())) {
                return;
            }
            saved.path("vectors").fields().forEachRemaining(e -> {
                byte[] bytes = Base64.getDecoder().decode(e.getValue().asText());
                float[] v = new float[bytes.length / Float.BYTES];
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(v);
                documents.putIfAbsent(e.getKey(), v);
                queued.add(e.getKey());
            });
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.INFO, "MajorDome semantic search: cannot read " + store + "; the guides are embedded again", e);
        }
    }

    /** Writes the vectors of the guides searched since start, replacing the file at once. */
    private void save() {
        if (store == null) {
            return;
        }
        ObjectNode out = Json.object().put("model", model);
        ObjectNode vectors = out.putObject("vectors");
        documents.forEach((key, v) -> {
            if (touched.contains(key)) {
                ByteBuffer b = ByteBuffer.allocate(v.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
                b.asFloatBuffer().put(v);
                vectors.put(key, Base64.getEncoder().encodeToString(b.array()));
            }
        });
        Path dir = store.toAbsolutePath().getParent();
        if (dir == null) {
            return;
        }
        try {
            Files.createDirectories(dir);
            Path tmp = store.resolveSibling(store.getFileName() + ".tmp");
            Files.writeString(tmp, Json.write(out), StandardCharsets.UTF_8);
            Files.move(tmp, store, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.INFO, "MajorDome semantic search: cannot save " + store, e);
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
    void awaitIndexed() throws Exception {
        for (int i = 0; i < 200 && !waiting.isEmpty(); i++) {
            Thread.sleep(50);
        }
        indexer.submit(() -> {}).get(); // and until the vectors are saved
    }
}
