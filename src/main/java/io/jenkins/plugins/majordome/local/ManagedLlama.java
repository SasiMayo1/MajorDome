package io.jenkins.plugins.majordome.local;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.FilePath;
import hudson.ProxyConfiguration;
import hudson.XmlFile;
import hudson.init.InitMilestone;
import hudson.init.Initializer;
import hudson.model.Computer;
import hudson.model.Node;
import hudson.model.TaskListener;
import hudson.remoting.VirtualChannel;
import hudson.slaves.ComputerListener;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider;
import io.jenkins.plugins.majordome.util.Json;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;

/**
 * The local model engine that MajorDome installs and runs on a node of its choice: llama.cpp's llama-server, a
 * static program that runs on any Linux (Alpine included), on an agent (recommended: a model on a CPU takes
 * every core while it answers) or on the controller. It serves, as a router, the model in use and the embedding
 * model of the search in the guides, each with the settings the benchmark measured. Installed with one click
 * on the Local model page, never on its own: downloading and running a program is the administrator's decision.
 *
 * <p>llama-server listens on the node's 127.0.0.1 only; on an agent the controller reaches it through the
 * agent's channel with a {@link NodeProxy} on the controller's 127.0.0.1. The program and the models are the
 * ones MajorDome was tested with, checked against their SHA-256; system properties replace the program's for an
 * internal mirror.
 */
@Extension
public class ManagedLlama {

    private static final Logger LOGGER = Logger.getLogger(ManagedLlama.class.getName());

    /** The llama.cpp release whose llama-server MajorDome installs: the one the benchmark ran on. */
    public static final String VERSION = "b13656";

    /** The GitHub release of MajorDome's repository that holds the builds of {@link #VERSION}. */
    static final String RELEASE = "llama-server-" + VERSION;

    /**
     * Of the archives the llama-server workflow published in {@link #RELEASE}: for each architecture a fast build
     * and a "-compat" one for CPUs without its instructions ({@link LlamaOnNode#variant}).
     */
    static final Map<String, String> SHA256 = Map.of(
            "amd64", "925c79264537c409218438f340bf69d4b752ddb0ac45b377fd777535a449e149",
            "amd64-avx", "2b8c4d11a14e39571b9baad25ebaea0f739de23a049736ed4483978fc9395bd9",
            "amd64-compat", "c9073a0d9974290df1a950994c3b39a75045138e096fc2cecfb181a6cf4a447a",
            "arm64", "e92e5393c941030059b85fbce2e79f13a407982cb3b3906a87375b797cba726c",
            "arm64-compat", "028f4455737ed19a4323770c48c525a90d24e168a4aa41ff61aa65f40f2e70c7");

    /** Where it goes, under the node's root directory: a cache, which backups can leave out. */
    static final String DIR = "caches/majordome-llama";

    /** Clear of Ollama's 11434 and of the 11435–11436 of the Ollama earlier versions of MajorDome installed. */
    static final int DEFAULT_NODE_PORT = 11437;
    static final int DEFAULT_PROXY_PORT = 11438;

    /** What is saved: where it is installed, on which ports, and its models. */
    public static final class Settings {
        /** The node's name, "" for the controller; null when MajorDome has installed nothing. */
        @CheckForNull
        String node;
        int nodePort = DEFAULT_NODE_PORT;
        int proxyPort = DEFAULT_PROXY_PORT;
        @CheckForNull
        String version;
        /** The build installed: "amd64", "amd64-avx", "amd64-compat", "arm64" or "arm64-compat". */
        @CheckForNull
        String build;
        /** Ids of the downloaded models of the {@link LocalModelCatalog}. */
        List<String> models = new ArrayList<>();
        /** The one llama-server serves; null for none. */
        @CheckForNull
        String active;
        boolean embedding;

        private Object readResolve() {
            if (models == null) {
                models = new ArrayList<>();
            }
            return this;
        }
    }

    /**
     * What the page shows.
     *
     * @param downloading what is being downloaded: "llama-server", a model's id or the embedding model's
     */
    public record Status(@CheckForNull String node, @CheckForNull String version, String phase,
            @CheckForNull String error, @CheckForNull String downloading, long downloaded, long total,
            List<String> models, @CheckForNull String active, @CheckForNull String build, boolean warming,
            double warmSeconds, long warmTokens) {

        /** Whether the model read MajorDome's instructions after the last start, and how fast. */
        public boolean isWarmed() {
            return warmSeconds > 0;
        }

        public long getWarmSecondsRounded() {
            return Math.round(warmSeconds);
        }

        public long getPromptTokensPerSecond() {
            return warmSeconds > 0 ? Math.round(warmTokens / warmSeconds) : 0;
        }

        /** Too slow to chat with: the first answer of every conversation would wait more than a minute. */
        public boolean isSlow() {
            return warmSeconds > SLOW_SECONDS;
        }

        /** Whether it is the avx build (AVX without AVX2): slower than the fast one. */
        public boolean isAvx() {
            return build != null && build.endsWith("-avx");
        }

        public boolean isRunning() {
            return phase.equals("running");
        }

        public boolean isInstalled() {
            return version != null;
        }

        /** Whether it is the build for any CPU of the architecture: several times slower. */
        public boolean isCompat() {
            return build != null && build.endsWith("-compat");
        }

        public boolean isBusy() {
            return phase.equals("downloading") || phase.equals("starting");
        }

        public String getNodeLabel() {
            return node == null ? "" : node.isEmpty() ? "controller (built-in)" : node;
        }

        /** 0–100, or -1 when the size is not known. */
        public int getPercent() {
            return total <= 0 ? -1 : (int) Math.min(100, downloaded * 100 / total);
        }

        public long getDownloadedMb() {
            return downloaded >> 20;
        }

        public long getTotalMb() {
            return total >> 20;
        }
    }

    private Settings settings = new Settings();
    private volatile String phase = "idle";
    @CheckForNull
    private volatile String error;
    @CheckForNull
    private volatile String installingOn;
    @CheckForNull
    private volatile String downloading;
    @CheckForNull
    private volatile Future<?> running;
    private final NodeProxy proxy = new NodeProxy();
    /** Seconds of reading MajorDome's instructions above which the page says the machine is too slow to chat. */
    static final int SLOW_SECONDS = 60;

    /** From Install until MajorDome uses the engine, or the install failed. */
    private volatile boolean installing;

    private volatile boolean warming;
    private volatile double warmSeconds;
    private volatile long warmTokens;

    /** Its own thread: on a slow CPU the warm-up takes minutes, and installs and downloads must not wait. */
    private final ExecutorService warmer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MajorDome llama-server warm-up");
        t.setDaemon(true);
        return t;
    });

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MajorDome llama-server");
        t.setDaemon(true);
        return t;
    });

    public ManagedLlama() {
        load();
    }

    public static ManagedLlama get() {
        return ExtensionList.lookupSingleton(ManagedLlama.class);
    }

    private XmlFile file() {
        return new XmlFile(Jenkins.XSTREAM2, new File(Jenkins.get().getRootDir(), getClass().getName() + ".xml"));
    }

    private synchronized void load() {
        try {
            XmlFile f = file();
            if (f.exists()) {
                Object o = f.read();
                if (o instanceof Settings s) {
                    settings = s;
                }
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Cannot read the settings of the llama-server MajorDome installed", e);
        }
    }

    private synchronized void save() throws IOException {
        file().write(settings);
    }

    /** The address MajorDome's clients use, on the controller; null when MajorDome has installed nothing. */
    @CheckForNull
    public synchronized String url() {
        if (settings.node == null || settings.version == null) {
            return null;
        }
        return "http://127.0.0.1:" + (settings.node.isEmpty() ? settings.nodePort : settings.proxyPort);
    }

    public synchronized Status status() {
        long downloaded = 0;
        long total = -1;
        // Running, but MajorDome not yet switched to it: still starting, as the page shows it.
        String phase = installing && "running".equals(this.phase) ? "starting" : this.phase;
        boolean busy = "downloading".equals(phase) || "starting".equals(phase);
        String nodeName = busy && installingOn != null ? installingOn : settings.node;
        if ("downloading".equals(phase)) {
            try {
                FilePath dir = dir(nodeName);
                if (dir != null) {
                    FilePath part = dir.child(LlamaOnNode.PART);
                    downloaded = part.exists() ? part.length() : 0;
                    FilePath t = dir.child(LlamaOnNode.TOTAL);
                    total = t.exists() ? Long.parseLong(t.readToString().strip()) : -1;
                }
            } catch (IOException | InterruptedException | NumberFormatException e) {
                LOGGER.log(Level.FINE, "Cannot read the download progress", e);
            }
        }
        return new Status(nodeName, settings.version, phase, error, busy ? downloading : null, downloaded, total,
                List.copyOf(settings.models), settings.active, settings.build, warming, warmSeconds, warmTokens);
    }

    /** The download URL for {@code arch}: the release of MajorDome's repository, or the system property for a mirror. */
    static String downloadUrl(String arch) {
        return System.getProperty(ManagedLlama.class.getName() + ".url",
                        "https://github.com/SasiMayo1/MajorDome/releases/download/" + RELEASE
                                + "/llama-server-" + VERSION + "-linux-{arch}.tar.gz")
                .replace("{arch}", arch);
    }

    /**
     * Where a model's file is downloaded from: Hugging Face, or the mirror the system property names (e.g. an
     * Artifactory remote repository of Hugging Face) with the same paths. The SHA-256 is checked either way.
     */
    static String modelUrl(String url) {
        String mirror = System.getProperty(ManagedLlama.class.getName() + ".modelMirror");
        String hf = "https://huggingface.co/";
        if (mirror == null || mirror.isBlank() || !url.startsWith(hf)) {
            return url;
        }
        return (mirror.endsWith("/") ? mirror : mirror + "/") + url.substring(hf.length());
    }

    static String sha256(String arch) {
        String own = System.getProperty(ManagedLlama.class.getName() + ".sha256." + arch);
        return own != null ? own : SHA256.getOrDefault(arch, "");
    }

    @CheckForNull
    static Node node(@CheckForNull String name) {
        if (name == null) {
            return null;
        }
        return name.isEmpty() ? Jenkins.get() : Jenkins.get().getNode(name);
    }

    @CheckForNull
    static FilePath dir(@CheckForNull String nodeName) {
        Node n = node(nodeName);
        FilePath root = n == null ? null : n.getRootPath();
        return root == null ? null : root.child(DIR);
    }

    /**
     * Installs llama-server on {@code nodeName} ("" for the controller) with {@code modelId} of the catalog and the
     * embedding model, starts it, and switches MajorDome to it, in the background. Administrators only.
     */
    public synchronized void install(String nodeName, String modelId) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        LocalModelCatalog.Model model = LocalModelCatalog.find(modelId);
        if (model == null) {
            throw new IllegalArgumentException("Not in MajorDome's list of local models: " + modelId);
        }
        if (status().isBusy()) {
            throw new IllegalStateException("The local model engine is busy: wait until it finishes");
        }
        Node n = node(nodeName);
        Computer computer = n == null ? null : n.toComputer();
        if (computer == null || computer.isOffline()) {
            throw new IllegalArgumentException("The node '" + nodeName + "' is not online");
        }
        String user = Jenkins.getAuthentication2().getName();
        begin(nodeName, "llama-server");
        installing = true;
        running = executor.submit(() -> {
            try {
                doInstall(nodeName, model, user);
            } catch (Exception e) {
                failed("Installing llama-server on '" + nodeName + "'", e, user);
            } finally {
                installing = false;
            }
        });
    }

    /** The phase before a download began: what it goes back to when the download is over. */
    private volatile String before = "idle";

    private void begin(String nodeName, String what) {
        before = phase;
        installingOn = nodeName;
        downloading = what;
        phase = "downloading";
        error = null;
    }

    private void failed(String what, Exception e, String user) {
        boolean stopped = e instanceof InterruptedException || e.getCause() instanceof InterruptedException;
        LOGGER.log(stopped ? Level.INFO : Level.WARNING, what + (stopped ? " was stopped" : " failed"), e);
        error = stopped ? "Stopped." : e.getMessage() == null ? e.toString() : e.getMessage();
        phase = "failed";
        installingOn = null;
        downloading = null;
        AuditLog.get().append("local_engine_failed", user, Json.object().put("what", what).put("error", error));
    }

    private void doInstall(String nodeName, LocalModelCatalog.Model model, String user) throws Exception {
        VirtualChannel channel = channel(nodeName);
        FilePath dir = dir(nodeName);
        if (channel == null || dir == null) {
            throw new IOException("The node '" + nodeName + "' went offline");
        }
        String arch = channel.call(new LlamaOnNode.Platform());
        String url = downloadUrl(arch);
        String sha = sha256(arch);
        if (sha.isEmpty()) {
            throw new IOException("This MajorDome has no SHA-256 for llama-server on " + arch);
        }
        AuditLog.get().append("local_engine_install", user, Json.object().put("node", nodeName).put("version", VERSION)
                .put("url", url).put("sha256", sha).put("model", model.id()).put("started", Instant.now().toString()));
        String previous;
        synchronized (this) {
            previous = settings.node;
        }
        if (previous != null && !previous.equals(nodeName)) {
            stopQuietly(previous); // MajorDome runs one engine: the one on the old node goes
        }
        ProxyConfiguration p = Jenkins.get().getProxy();
        dir.act(new LlamaOnNode.InstallEngine(url, sha, p == null ? null : p.getName(), p == null ? 0 : p.getPort()));
        synchronized (this) {
            if (previous != null && !previous.equals(nodeName)) {
                settings = new Settings(); // the models stayed on the old node
            }
            if (settings.version == null) {
                // System properties for a machine where the default ports are taken: read at each new install.
                settings.nodePort = Integer.getInteger(ManagedLlama.class.getName() + ".nodePort", DEFAULT_NODE_PORT);
                settings.proxyPort = Integer.getInteger(ManagedLlama.class.getName() + ".proxyPort", DEFAULT_PROXY_PORT);
            }
            settings.node = nodeName;
            settings.version = VERSION;
            settings.build = arch;
            save();
        }
        downloadModels(dir, model);
        synchronized (this) {
            settings.active = model.id();
            save();
        }
        restart();
        LocalModels.get().useManaged(model);
        AuditLog.get().append("local_engine_installed", user, Json.object().put("node", nodeName)
                .put("version", VERSION).put("model", model.id()));
    }

    /** Downloads {@code model}'s file, and the embedding model's if it is not there yet. */
    private void downloadModels(FilePath dir, LocalModelCatalog.Model model) throws IOException, InterruptedException {
        ProxyConfiguration p = Jenkins.get().getProxy();
        String host = p == null ? null : p.getName();
        int port = p == null ? 0 : p.getPort();
        downloading = model.id();
        LocalModelCatalog.Gguf g = model.gguf();
        dir.act(new LlamaOnNode.Download(modelUrl(g.url()), g.sha256(), g.bytes(), LlamaOnNode.MODELS + "/" + g.fileName(),
                host, port));
        synchronized (this) {
            if (!settings.models.contains(model.id())) {
                settings.models.add(model.id());
            }
            save();
        }
        downloading = LocalModelCatalog.EMBEDDING_MODEL;
        LocalModelCatalog.Gguf e = LocalModelCatalog.EMBEDDING_GGUF;
        dir.act(new LlamaOnNode.Download(modelUrl(e.url()), e.sha256(), e.bytes(), LlamaOnNode.MODELS + "/" + e.fileName(),
                host, port));
        synchronized (this) {
            settings.embedding = true;
            save();
        }
    }

    /** Downloads another model of the catalog, in the background. Administrators only. */
    public synchronized void download(String modelId) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        LocalModelCatalog.Model model = LocalModelCatalog.find(modelId);
        if (model == null) {
            throw new IllegalArgumentException("Not in MajorDome's list of local models: " + modelId);
        }
        if (settings.node == null || settings.version == null) {
            throw new IllegalStateException("Install the local model engine first");
        }
        if (status().isBusy()) {
            throw new IllegalStateException("The local model engine is busy: wait until it finishes");
        }
        String nodeName = settings.node;
        String user = Jenkins.getAuthentication2().getName();
        begin(nodeName, model.id());
        AuditLog.get().append("local_model_download", user, Json.object().put("model", model.id())
                .put("url", model.gguf().url()).put("node", nodeName));
        running = executor.submit(() -> {
            try {
                FilePath dir = dir(nodeName);
                if (dir == null) {
                    throw new IOException("The node '" + nodeName + "' is offline");
                }
                downloadModels(dir, model);
                installingOn = null;
                downloading = null;
                phase = "failed".equals(before) || "downloading".equals(before) ? "idle" : before;
            } catch (Exception e) {
                failed("Downloading " + model.id(), e, user);
            }
        });
    }

    /** Stops the running download. Administrators only. */
    public void cancel() {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        Future<?> f = running;
        if (f != null && "downloading".equals(phase)) {
            f.cancel(true);
        }
    }

    /**
     * Serves {@code modelId}, which must be downloaded, instead of the model served now, and switches MajorDome to
     * it. Restarts llama-server: a few seconds, then the model loads (about 10 s for a 3B). Administrators only.
     */
    public void use(String modelId) throws IOException, InterruptedException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        LocalModelCatalog.Model model = LocalModelCatalog.find(modelId);
        synchronized (this) {
            if (model == null || !settings.models.contains(modelId)) {
                throw new IllegalArgumentException("Not downloaded: " + modelId);
            }
            if (status().isBusy()) {
                throw new IllegalStateException("The local model engine is busy: wait until it finishes");
            }
            settings.active = modelId;
            save();
        }
        restart();
        LocalModels.get().useManaged(model);
    }

    /** Deletes the file of {@code modelId}, which must not be the one in use. Administrators only. */
    public void delete(String modelId) throws IOException, InterruptedException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        LocalModelCatalog.Model model = LocalModelCatalog.find(modelId);
        FilePath dir;
        synchronized (this) {
            if (model == null || !settings.models.contains(modelId)) {
                throw new IllegalArgumentException("Not downloaded: " + modelId);
            }
            if (modelId.equals(settings.active)) {
                throw new IllegalStateException(modelId + " is in use: use another model first");
            }
            dir = dir(settings.node);
        }
        if (dir == null) {
            throw new IOException("The node that runs the local model engine is offline");
        }
        dir.child(LlamaOnNode.MODELS).child(model.gguf().fileName()).delete();
        synchronized (this) {
            settings.models.remove(modelId);
            save();
        }
        AuditLog.get().append("local_model_deleted", Jenkins.getAuthentication2().getName(),
                Json.object().put("model", modelId));
    }

    /**
     * llama-server's presets: the model in use and the embedding model, each with the settings the benchmark
     * measured. Paths are the node's.
     */
    static String presets(String dir, @CheckForNull LocalModelCatalog.Model active, boolean embedding) {
        StringBuilder sb = new StringBuilder("; Written by MajorDome, again at every start: edit nothing here.\n");
        String models = dir + "/" + LlamaOnNode.MODELS + "/";
        if (active != null) {
            String template = active.gguf().template();
            section(sb, active.servedName(), LocalModelCatalog.presetOptions(models + active.gguf().fileName(),
                    template == null ? null : dir + "/" + LlamaOnNode.TEMPLATES + "/" + template));
        }
        if (embedding) {
            section(sb, LocalModelCatalog.EMBEDDING_SERVED,
                    LocalModelCatalog.embeddingPresetOptions(models + LocalModelCatalog.EMBEDDING_GGUF.fileName()));
        }
        return sb.toString();
    }

    private static void section(StringBuilder sb, String name, Map<String, String> options) {
        sb.append('\n').append('[').append(name).append("]\n");
        options.forEach((k, v) -> sb.append(k).append(" = ").append(v).append('\n'));
    }

    /** Writes the presets and the chat templates on the node, for the model in use. */
    private void writePresets(FilePath dir) throws IOException, InterruptedException {
        LocalModelCatalog.Model active;
        boolean embedding;
        synchronized (this) {
            active = LocalModelCatalog.find(settings.active);
            embedding = settings.embedding;
        }
        String template = active == null ? null : active.gguf().template();
        if (template != null) {
            try (InputStream in = ManagedLlama.class.getResourceAsStream(template)) {
                if (in == null) {
                    throw new IOException("MajorDome has no chat template " + template);
                }
                dir.child(LlamaOnNode.TEMPLATES).child(template).write(new String(in.readAllBytes(),
                        StandardCharsets.UTF_8), "UTF-8");
            }
        }
        dir.child(LlamaOnNode.PRESETS).write(presets(dir.getRemote(), active, embedding), "UTF-8");
    }

    /** Stops llama-server, if it runs, and starts it again with the presets of now. */
    private void restart() throws IOException, InterruptedException {
        String nodeName;
        synchronized (this) {
            nodeName = settings.node;
        }
        FilePath dir = dir(nodeName);
        if (dir == null) {
            throw new IOException("The node '" + nodeName + "' is offline");
        }
        phase = "starting";
        try {
            dir.act(new LlamaOnNode.Stop());
        } catch (IOException | InterruptedException | RuntimeException e) {
            startFailed(e);
            throw e;
        }
        start();
    }

    private void startFailed(Exception e) {
        error = e.getMessage() == null ? e.toString() : e.getMessage();
        phase = "failed";
    }

    /** Starts the installed llama-server, and on an agent the proxy to it. Waits until it answers. */
    public void start() throws IOException, InterruptedException {
        String nodeName;
        int nodePort;
        int proxyPort;
        synchronized (this) {
            if (settings.node == null || settings.version == null) {
                return;
            }
            nodeName = settings.node;
            nodePort = settings.nodePort;
            proxyPort = settings.proxyPort;
        }
        FilePath dir = dir(nodeName);
        if (dir == null) {
            throw new IOException("The node '" + nodeName + "' is offline");
        }
        try {
            writePresets(dir);
            dir.act(new LlamaOnNode.Start(nodePort, 60));
            if (!nodeName.isEmpty() && !proxy.isRunning()) {
                proxy.start(proxyPort, () -> channel(nodeName), nodePort);
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            startFailed(e);
            throw e;
        }
        phase = "running";
        error = null;
        installingOn = null;
        downloading = null;
        warmUpInBackground();
    }

    /**
     * Has the model read MajorDome's instructions and tools, which start every request, so that the first
     * question does not wait for them; the time it takes is what the page shows as the machine's speed.
     */
    private void warmUpInBackground() {
        String base = url();
        String active;
        synchronized (this) {
            active = settings.active;
        }
        LocalModelCatalog.Model model = active == null ? null : LocalModelCatalog.find(active);
        if (base == null || model == null) {
            return;
        }
        warming = true;
        warmSeconds = 0;
        warmer.submit(() -> {
            try {
                OpenAiCompatibleProvider p = new OpenAiCompatibleProvider(base + "/v1", model.servedName());
                p.setMaxTokens(1);
                p.setTimeoutSeconds(1800);
                long started = System.nanoTime();
                long tokens = io.jenkins.plugins.majordome.agent.ChatService.warmUp(p);
                warmTokens = tokens;
                warmSeconds = Math.max(0.001, (System.nanoTime() - started) / 1e9);
                LOGGER.log(Level.INFO, "MajorDome''s instructions read by {0} in {1} s ({2} tokens)",
                        new Object[] {model.servedName(), Math.round(warmSeconds), tokens});
            } catch (Exception e) {
                LOGGER.log(Level.INFO, "Could not warm up the local model", e);
            } finally {
                warming = false;
            }
        });
    }

    /** Stops it and starts it again: the page's Restart. Administrators only. */
    public void restartNow() throws IOException, InterruptedException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (status().isBusy()) {
            throw new IllegalStateException("The local model engine is busy: wait until it finishes");
        }
        restart();
    }

    @CheckForNull
    private static VirtualChannel channel(String nodeName) {
        Node n = node(nodeName);
        Computer c = n == null ? null : n.toComputer();
        return c == null ? null : c.getChannel();
    }

    /** Starts it in the background, logging a failure: at startup, and when its agent comes online. */
    void startInBackground() {
        executor.submit(() -> {
            try {
                start();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Cannot start the llama-server MajorDome installed", e);
            }
        });
    }

    private void stopQuietly(@CheckForNull String nodeName) {
        try {
            FilePath dir = dir(nodeName);
            if (dir != null) {
                dir.act(new LlamaOnNode.Stop());
            }
        } catch (IOException | InterruptedException e) {
            LOGGER.log(Level.INFO, "Cannot stop the llama-server MajorDome installed", e);
        }
        proxy.stop();
    }

    /** Stops it and deletes it, models included. Administrators only. */
    public synchronized void remove() throws IOException, InterruptedException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (status().isBusy()) {
            throw new IllegalStateException("The local model engine is busy: wait until it finishes");
        }
        String nodeName = settings.node;
        if (nodeName == null) {
            return;
        }
        String engineUrl = url();
        stopQuietly(nodeName);
        FilePath dir = dir(nodeName);
        if (dir != null) {
            dir.deleteRecursive();
        }
        settings = new Settings();
        save();
        warmSeconds = 0;
        if (engineUrl != null) {
            LocalModels.get().forgetEngine(engineUrl);
        }
        phase = "idle";
        error = null;
        AuditLog.get().append("local_engine_removed", Jenkins.getAuthentication2().getName(),
                Json.object().put("node", nodeName));
    }

    // The Ollama that MajorDome 0.1 installed: found, so that it can be stopped and deleted.

    static final String LEGACY_FILE = "io.jenkins.plugins.majordome.local.ManagedOllama.xml";
    static final String LEGACY_DIR = "caches/majordome-ollama";
    private static final Pattern LEGACY_NODE = Pattern.compile("<node>([^<]*)</node>|<node/>");

    /** The node of the Ollama an earlier MajorDome installed ("" for the controller), or null when there is none. */
    @CheckForNull
    public String legacyOllamaNode() {
        File f = new File(Jenkins.get().getRootDir(), LEGACY_FILE);
        if (!f.exists()) {
            return null;
        }
        try {
            Matcher m = LEGACY_NODE.matcher(Files.readString(f.toPath(), StandardCharsets.UTF_8));
            if (!m.find()) {
                return null;
            }
            return m.group(1) == null ? ""
                    : m.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        } catch (IOException e) {
            return null;
        }
    }

    /** Stops the Ollama an earlier MajorDome installed and deletes it, models included. Administrators only. */
    public void removeLegacyOllama() throws IOException, InterruptedException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        String nodeName = legacyOllamaNode();
        if (nodeName == null) {
            return;
        }
        Node n = node(nodeName);
        FilePath root = n == null ? null : n.getRootPath();
        if (root == null) {
            throw new IOException("The node '" + nodeName + "' is offline: bring it online to remove its Ollama");
        }
        FilePath dir = root.child(LEGACY_DIR);
        dir.act(new LlamaOnNode.Stop("ollama.pid"));
        dir.deleteRecursive();
        Files.delete(new File(Jenkins.get().getRootDir(), LEGACY_FILE).toPath());
        AuditLog.get().append("ollama_removed", Jenkins.getAuthentication2().getName(),
                Json.object().put("node", nodeName));
    }

    /** At startup: the llama-server of the controller, or the proxy to the agent's (the agent may connect later). */
    @Initializer(after = InitMilestone.JOB_CONFIG_ADAPTED)
    public static void startAtStartup() {
        ManagedLlama m = get();
        if (m.url() != null) {
            m.startInBackground();
        }
    }

    /** Restarts it when its agent connects again: the process may have gone with the agent's machine. */
    @Extension
    public static class Reconnect extends ComputerListener {
        @Override
        public void onOnline(Computer c, TaskListener listener) {
            ManagedLlama m = get();
            String nodeName;
            synchronized (m) {
                nodeName = m.settings.node;
            }
            if (nodeName != null && !nodeName.isEmpty() && nodeName.equals(c.getName())) {
                m.startInBackground();
            }
        }
    }
}
