package io.jenkins.plugins.majordome.local;

import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.llm.LlmProvider;
import io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * Downloads models of the {@link LocalModelCatalog} into Ollama and points MajorDome at them. One download at
 * a time, on a thread of its own; the page shows its progress. The weights live in Ollama, never in Jenkins.
 */
@Extension
public class LocalModels {

    private static final Logger LOGGER = Logger.getLogger(LocalModels.class.getName());

    /** Progress of the current or last download. */
    public record Download(String model, String ollamaUrl, String startedBy, Instant startedAt, String status,
            long total, long completed, boolean done, @CheckForNull String error) {

        /** 0–100, or -1 when the size is not known yet. */
        public int getPercent() {
            return total <= 0 ? -1 : (int) Math.min(100, completed * 100 / total);
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MajorDome model download");
        t.setDaemon(true);
        return t;
    });
    private volatile Download download;
    private volatile Future<?> running;

    public static LocalModels get() {
        return ExtensionList.lookupSingleton(LocalModels.class);
    }

    @CheckForNull
    public Download getDownload() {
        return download;
    }

    public boolean isDownloading() {
        Download d = download;
        return d != null && !d.done();
    }

    /** Total memory of the machine Jenkins runs on, in GB. Ollama may run elsewhere: then it is only a hint. */
    public static double totalRamGb() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return os.getTotalMemorySize() / (1024.0 * 1024 * 1024);
        }
        return 0;
    }

    public static int cpuCores() {
        return Runtime.getRuntime().availableProcessors();
    }

    /** The Ollama URL of the configured provider, if it is an OpenAI-compatible one, else Ollama's default. */
    public static String configuredOllamaUrl() {
        LlmProvider p = MajorDomeConfiguration.get().getProvider();
        return p instanceof OpenAiCompatibleProvider o ? OllamaClient.normalize(o.getBaseUrl()) : OllamaClient.DEFAULT_URL;
    }

    /** The model MajorDome uses now, when it is a local one through Ollama. */
    @CheckForNull
    public static String configuredModel() {
        LlmProvider p = MajorDomeConfiguration.get().getProvider();
        return p instanceof OpenAiCompatibleProvider o ? o.getModel() : null;
    }

    /**
     * Starts downloading {@code model} from the catalog. When it is complete, creates the variant with
     * MajorDome's context length. Administrators only.
     */
    public synchronized void startDownload(String ollamaUrl, String model) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (LocalModelCatalog.find(model) == null) {
            throw new IllegalArgumentException("Not in MajorDome's list of local models: " + model);
        }
        if (isDownloading()) {
            throw new IllegalStateException("Another model is being downloaded");
        }
        String user = Jenkins.getAuthentication2().getName();
        OllamaClient ollama = new OllamaClient(ollamaUrl);
        download = new Download(model, ollama.getBaseUrl(), user, Instant.now(), "starting", 0, 0, false, null);
        ObjectNode detail = Json.object().put("model", model).put("ollama", ollama.getBaseUrl());
        AuditLog.get().append("local_model_download", user, detail);
        running = executor.submit(() -> run(ollama, model));
    }

    private void run(OllamaClient ollama, String model) {
        try {
            pull(ollama, model);
            update("configuring", null, false);
            ollama.createVariant(LocalModelCatalog.variantOf(model), model, LocalModelCatalog.variantParameters());
            // With it, the search in the guides also finds them by meaning: "Use" switches it on.
            if (!ollama.installed().contains(LocalModelCatalog.EMBEDDING_MODEL)) {
                pull(ollama, LocalModelCatalog.EMBEDDING_MODEL);
            }
            update("success", null, true);
        } catch (InterruptedException e) {
            update("stopped", "Stopped", true);
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Cannot download " + model + " into Ollama", e);
            update("failed", e.getMessage() == null ? e.toString() : e.getMessage(), true);
        }
    }

    private void pull(OllamaClient ollama, String name) throws IOException, InterruptedException {
        String prefix = name.equals(download.model()) ? "" : name + ": ";
        download = new Download(download.model(), download.ollamaUrl(), download.startedBy(), download.startedAt(),
                prefix + "starting", 0, 0, false, null);
        ollama.pull(name, p -> {
            Download d = download;
            download = new Download(d.model(), d.ollamaUrl(), d.startedBy(), d.startedAt(), prefix + p.status(),
                    p.total() > 0 ? p.total() : d.total(), p.total() > 0 ? p.completed() : d.completed(), false, null);
        });
    }

    private void update(String status, @CheckForNull String error, boolean done) {
        Download d = download;
        download = new Download(d.model(), d.ollamaUrl(), d.startedBy(), d.startedAt(), status, d.total(),
                done && error == null ? d.total() : d.completed(), done, error);
    }

    /** Stops the running download. Ollama keeps what it got and resumes it next time. */
    public synchronized void cancel() {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        Future<?> f = running;
        if (f != null) {
            f.cancel(true);
        }
    }

    /**
     * Points MajorDome at {@code model}'s variant in Ollama (creating the variant if needed), keeping the
     * other settings. Administrators only.
     */
    public void use(String ollamaUrl, String model) throws Exception {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (LocalModelCatalog.find(model) == null) {
            throw new IllegalArgumentException("Not in MajorDome's list of local models: " + model);
        }
        OllamaClient ollama = new OllamaClient(ollamaUrl);
        String variant = LocalModelCatalog.variantOf(model);
        var installed = ollama.installed();
        if (!installed.contains(variant)) {
            ollama.createVariant(variant, model, LocalModelCatalog.variantParameters());
        }
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider(ollama.getBaseUrl() + "/v1", variant);
        provider.setTimeoutSeconds(600); // CPU: a long answer can take minutes
        provider.setMaxTokens(LocalModelCatalog.MAX_REPLY_TOKENS); // the request's limit wins over the variant's
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        config.setProvider(provider);
        // An embedding model chosen by hand is kept; none chosen (or llama-server's), the one downloaded with
        // the model is used.
        String embedding = config.getEmbeddingModel();
        if ((embedding.isEmpty() || embedding.equals(LocalModelCatalog.EMBEDDING_SERVED))
                && installed.contains(LocalModelCatalog.EMBEDDING_MODEL)) {
            config.setEmbeddingModel(LocalModelCatalog.EMBEDDING_MODEL);
        }
        AuditLog.get().append("local_model_selected", Jenkins.getAuthentication2().getName(),
                Json.object().put("model", variant).put("ollama", ollama.getBaseUrl()));
        keepLoaded();
    }

    /**
     * Points MajorDome at {@code model} in the llama-server MajorDome installed, keeping the other settings, and
     * at its embedding model unless another one was chosen by hand. Its callers check the permission.
     */
    void useManaged(LocalModelCatalog.Model model) {
        String url = ManagedLlama.get().url();
        if (url == null) {
            throw new IllegalStateException("The local model engine is not installed");
        }
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider(url + "/v1", model.servedName());
        provider.setTimeoutSeconds(600); // CPU: a long answer can take minutes
        provider.setMaxTokens(LocalModelCatalog.MAX_REPLY_TOKENS);
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        config.setProvider(provider);
        String embedding = config.getEmbeddingModel();
        if (embedding.isEmpty() || embedding.equals(LocalModelCatalog.EMBEDDING_MODEL)) {
            config.setEmbeddingModel(LocalModelCatalog.EMBEDDING_SERVED);
        }
        AuditLog.get().append("local_model_selected", Jenkins.getAuthentication2().getName(),
                Json.object().put("model", model.servedName()).put("engine", url));
    }

    /**
     * MajorDome stops using the engine at {@code engineUrl}, which was removed: without a provider it says it is not
     * configured, instead of failing to reach a server that is gone. Another provider is left alone.
     */
    void forgetEngine(String engineUrl) {
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        if (config.getProvider() instanceof OpenAiCompatibleProvider p && p.getBaseUrl().startsWith(engineUrl)) {
            config.setProvider(null);
            AuditLog.get().append("local_model_selected", Jenkins.getAuthentication2().getName(),
                    Json.object().putNull("model").put("engine", engineUrl).put("reason", "engine removed"));
        }
        if (config.getEmbeddingModel().equals(LocalModelCatalog.EMBEDDING_SERVED)) {
            config.setEmbeddingModel("");
        }
    }

    /**
     * Asks Ollama, in the background, to load the configured model and keep it loaded. Only for MajorDome's own
     * variants: another OpenAI-compatible server is not Ollama. Failures are only logged.
     */
    public void keepLoaded() {
        String model = configuredModel();
        if (model == null || !(model.endsWith("-majordome") || model.endsWith(":majordome"))) {
            return;
        }
        String url = configuredOllamaUrl();
        executor.submit(() -> {
            try {
                new OllamaClient(url).keepLoaded(model);
            } catch (Exception e) {
                LOGGER.log(Level.INFO, "Could not preload " + model + " in Ollama at " + url, e);
            }
        });
    }

    /** At startup, so that the first question does not wait for the model to load. */
    @hudson.init.Initializer(after = hudson.init.InitMilestone.JOB_CONFIG_ADAPTED)
    public static void preloadAtStartup() {
        get().keepLoaded();
    }

    /** Removes {@code model} and MajorDome's variant of it from Ollama. Administrators only. */
    public void delete(String ollamaUrl, String model) throws Exception {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (LocalModelCatalog.find(model) == null) {
            throw new IllegalArgumentException("Not in MajorDome's list of local models: " + model);
        }
        OllamaClient ollama = new OllamaClient(ollamaUrl);
        var installed = ollama.installed();
        String variant = LocalModelCatalog.variantOf(model);
        if (installed.contains(variant)) {
            ollama.delete(variant);
        }
        if (installed.contains(model)) {
            ollama.delete(model);
        }
        AuditLog.get().append("local_model_deleted", Jenkins.getAuthentication2().getName(),
                Json.object().put("model", model).put("ollama", ollama.getBaseUrl()));
    }
}
