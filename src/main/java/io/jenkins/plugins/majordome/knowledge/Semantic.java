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

    /**
     * Points for a guide close in meaning to the question: those of its closest block, 0 until a block is
     * embedded. A long guide is cut into blocks because the embedding models stop at 512 tokens: the end of the
     * guide would otherwise never count.
     */
    double boost(float[] question, String guide) {
        double best = 0;
        float[] m = null;
        for (String block : blocks(guide)) {
            String key = Util.getDigestOf(block);
            touched.add(key);
            float[] v = documents.get(key);
            if (v == null) {
                index(key, block);
                continue;
            }
            if (documents.size() < MIN_DOCUMENTS) {
                continue;
            }
            if (m == null) {
                m = mean();
            }
            best = Math.max(best, points(cosine(minus(question, m), minus(v, m))));
        }
        return best;
    }

    /** A block's length, in characters: about 300 to 400 tokens, below the 512 of the embedding models. */
    static final int BLOCK_CHARS = 1200;
    /** Blocks of one guide: a guide of a pack may be 512 KB, which would take the embedding model minutes. */
    static final int MAX_BLOCKS = 20;

    /**
     * The guide itself when it is short (so its vector is the one kept before blocks existed), otherwise its
     * paragraphs gathered into blocks of at most {@link #BLOCK_CHARS}, each but the first opened by the guide's
     * first line, so that a block on its own still says what it is about.
     */
    static List<String> blocks(String guide) {
        if (guide.length() <= BLOCK_CHARS) {
            return List.of(guide);
        }
        int nl = guide.indexOf('\n');
        String title = (nl < 0 ? guide : guide.substring(0, nl)).strip();
        if (title.length() > 120) {
            title = title.substring(0, 120);
        }
        List<String> out = new ArrayList<>();
        StringBuilder block = new StringBuilder();
        for (String paragraph : guide.split("\\n\\s*\\n")) {
            String p = paragraph.strip();
            while (!p.isEmpty() && out.size() < MAX_BLOCKS) {
                int room = BLOCK_CHARS - block.length() - (block.length() == 0 ? 0 : 2);
                if (p.length() <= room) {
                    block.append(block.length() == 0 ? "" : "\n\n").append(p);
                    p = "";
                } else if (block.length() > 0 && p.length() <= BLOCK_CHARS - title.length() - 2) {
                    out.add(block.toString());
                    block.setLength(0);
                    block.append(title);
                } else if (block.length() > title.length() && room < BLOCK_CHARS / 4) {
                    out.add(block.toString()); // little room left: the long paragraph starts a block
                    block.setLength(0);
                    block.append(title);
                } else {
                    // A paragraph longer than a block: cut at a space before the end of the room.
                    int cut = Math.max(1, room);
                    int space = p.lastIndexOf(' ', cut);
                    if (space > cut / 2) {
                        cut = space;
                    }
                    cut = Math.min(cut, p.length());
                    block.append(block.length() == 0 ? "" : "\n\n").append(p, 0, cut);
                    p = p.substring(cut).strip();
                    out.add(block.toString());
                    block.setLength(0);
                    block.append(title);
                }
            }
        }
        if (block.length() > title.length() && out.size() < MAX_BLOCKS) {
            out.add(block.toString());
        }
        return out;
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

    /**
     * The OpenAI-compatible {@code /v1/embeddings}, which Ollama and llama-server both serve: one vector per
     * text, normalized by both, in the order of the texts.
     */
    List<float[]> embed(List<String> texts, Duration timeout) throws IOException, InterruptedException {
        HttpResponse<String> rsp = post(texts, timeout);
        if (rsp.statusCode() == 400 && TOO_LONG.matcher(rsp.body()).find()) {
            // llama-server refuses a text longer than the model's context (512 tokens for granite), where
            // Ollama cuts it: each text on its own, cut until it fits, as Ollama does.
            List<float[]> out = new ArrayList<>();
            for (String t : texts) {
                out.add(embedCut(t, timeout));
            }
            return out;
        }
        return vectors(rsp, texts.size());
    }

    /** "input (902 tokens) is too large to process": llama-server's answer to a text longer than its context. */
    private static final java.util.regex.Pattern TOO_LONG =
            java.util.regex.Pattern.compile("input \\((\\d+) tokens\\) is too large");

    /** The model's context, in tokens: what a text is cut to when the server refuses it. */
    static final int CONTEXT_TOKENS = 512;

    private float[] embedCut(String text, Duration timeout) throws IOException, InterruptedException {
        String t = text;
        for (int attempt = 0; attempt < 5; attempt++) {
            HttpResponse<String> rsp = post(List.of(t), timeout);
            java.util.regex.Matcher m = TOO_LONG.matcher(rsp.statusCode() == 400 ? rsp.body() : "");
            if (!m.find()) {
                return vectors(rsp, 1).get(0);
            }
            t = cut(t, Integer.parseInt(m.group(1)));
        }
        throw new IOException("The embedding model refuses a guide even when cut to " + t.length() + " characters");
    }

    /** {@code text}, which is {@code tokens} long, cut to a little less than {@link #CONTEXT_TOKENS}. */
    static String cut(String text, int tokens) {
        int keep = (int) ((long) text.length() * (CONTEXT_TOKENS - 16) / Math.max(tokens, CONTEXT_TOKENS + 1));
        return text.substring(0, Math.max(1, Math.min(keep, text.length() - 1)));
    }

    private HttpResponse<String> post(List<String> texts, Duration timeout) throws IOException, InterruptedException {
        ObjectNode body = Json.object().put("model", model);
        ArrayNode input = body.putArray("input");
        texts.forEach(input::add);
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/embeddings")).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8)).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private List<float[]> vectors(HttpResponse<String> rsp, int count) throws IOException {
        if (rsp.statusCode() != 200) {
            throw new IOException("HTTP " + rsp.statusCode() + " from the embedding model: " + rsp.body());
        }
        JsonNode data = Json.parse(rsp.body()).path("data");
        if (!data.isArray() || data.size() != count) {
            throw new IOException("No embeddings returned for " + model);
        }
        float[][] out = new float[count][];
        for (JsonNode d : data) {
            int index = d.path("index").asInt(-1);
            JsonNode e = d.path("embedding");
            if (index < 0 || index >= out.length || !e.isArray()) {
                throw new IOException("Malformed embeddings returned for " + model);
            }
            float[] v = new float[e.size()];
            for (int i = 0; i < v.length; i++) {
                v[i] = (float) e.get(i).asDouble();
            }
            out[index] = v;
        }
        for (float[] v : out) {
            if (v == null) {
                throw new IOException("Missing embeddings returned for " + model);
            }
        }
        return List.of(out);
    }

    /** Waits until no guide waits for its vector: for tests. */
    void awaitIndexed() throws Exception {
        for (int i = 0; i < 200 && !waiting.isEmpty(); i++) {
            Thread.sleep(50);
        }
        indexer.submit(() -> {}).get(); // and until the vectors are saved
    }
}
