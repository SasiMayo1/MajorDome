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
import io.jenkins.plugins.majordome.util.Json;
import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * An Ollama that MajorDome installs and runs on a node of its choice: an agent (recommended: a model on a CPU
 * takes every core while it answers) or the controller. Installed with one click on the Local model page, never
 * on its own: downloading and running a program is the administrator's decision.
 *
 * <p>On an agent, Ollama listens on the agent's 127.0.0.1 only, and the controller reaches it through the
 * agent's channel with an {@link OllamaProxy} on the controller's 127.0.0.1. The release is the one MajorDome was
 * tested with, checked against the SHA-256 below; system properties replace both for an internal mirror.
 */
@Extension
public class ManagedOllama {

    private static final Logger LOGGER = Logger.getLogger(ManagedOllama.class.getName());

    /** The Ollama release MajorDome installs: the one the benchmark ran on. */
    public static final String VERSION = "0.40.19";

    /** From the release's sha256sum.txt. */
    static final Map<String, String> SHA256 = Map.of(
            "amd64", "8eb99f9dd91c82f4c51a2c891415bfbdf07bd43f627d82514c47dfd613d2070f",
            "arm64", "29e1dd8826628d73c49655b497c70cb3f3c40f7d0d43ca8f8a150a4e6e4dbc72");

    /** Where Ollama goes, under the node's root directory: a cache, which backups can leave out. */
    static final String DIR = "caches/majordome-ollama";

    /** Ollama's own port is 11434: these leave an Ollama installed by hand alone. */
    static final int DEFAULT_NODE_PORT = 11435;
    static final int DEFAULT_PROXY_PORT = 11436;

    /** What is saved: where Ollama is installed, and on which ports. */
    public static final class Settings {
        /** The node's name, "" for the controller; null when MajorDome has installed no Ollama. */
        @CheckForNull
        String node;
        int nodePort = DEFAULT_NODE_PORT;
        int proxyPort = DEFAULT_PROXY_PORT;
        @CheckForNull
        String version;
    }

    /** What the page shows. */
    public record Status(@CheckForNull String node, @CheckForNull String version, String phase,
            @CheckForNull String error, long downloaded, long total) {

        public boolean isInstalled() {
            return version != null;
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
    private final OllamaProxy proxy = new OllamaProxy();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MajorDome Ollama");
        t.setDaemon(true);
        return t;
    });

    public ManagedOllama() {
        load();
    }

    public static ManagedOllama get() {
        return ExtensionList.lookupSingleton(ManagedOllama.class);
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
            LOGGER.log(Level.WARNING, "Cannot read the settings of the Ollama MajorDome installed", e);
        }
    }

    private synchronized void save() throws IOException {
        file().write(settings);
    }

    /** The address MajorDome's clients use, on the controller; null when MajorDome has installed no Ollama. */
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
        if ("downloading".equals(phase)) {
            try {
                FilePath dir = dir(installingOn);
                if (dir != null) {
                    FilePath part = dir.child(OllamaOnNode.PART);
                    downloaded = part.exists() ? part.length() : 0;
                    FilePath t = dir.child(OllamaOnNode.TOTAL);
                    total = t.exists() ? Long.parseLong(t.readToString().strip()) : -1;
                }
            } catch (IOException | InterruptedException | NumberFormatException e) {
                LOGGER.log(Level.FINE, "Cannot read the download progress", e);
            }
        }
        String node = "downloading".equals(phase) || "starting".equals(phase) ? installingOn : settings.node;
        return new Status(node, settings.version, phase, error, downloaded, total);
    }

    /** The download URL for {@code arch}: the GitHub release, or the system property for a mirror. */
    static String downloadUrl(String arch) {
        return System.getProperty(ManagedOllama.class.getName() + ".url",
                        "https://github.com/ollama/ollama/releases/download/v" + VERSION + "/ollama-linux-{arch}.tar.zst")
                .replace("{arch}", arch);
    }

    static String sha256(String arch) {
        String own = System.getProperty(ManagedOllama.class.getName() + ".sha256." + arch);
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
    private static FilePath dir(@CheckForNull String nodeName) {
        Node n = node(nodeName);
        FilePath root = n == null ? null : n.getRootPath();
        return root == null ? null : root.child(DIR);
    }

    /** Settings for {@code ollama serve}, measured on a CPU (see the speed section of the roadmap). */
    static Map<String, String> environment() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("OLLAMA_FLASH_ATTENTION", "1"); // +10% reading the prompt; an 8-bit KV cache was 25% slower
        env.put("OLLAMA_KEEP_ALIVE", "-1"); // no reload, ~20 s, after a quiet hour
        env.put("OLLAMA_CONTEXT_LENGTH", Integer.toString(LocalModelCatalog.CONTEXT_LENGTH));
        return env;
    }

    /** Installs Ollama on {@code nodeName} ("" for the controller) and starts it, in the background. Administrators only. */
    public synchronized void install(String nodeName) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (status().isBusy()) {
            throw new IllegalStateException("Ollama is already being installed");
        }
        Node n = node(nodeName);
        Computer computer = n == null ? null : n.toComputer();
        if (computer == null || computer.isOffline()) {
            throw new IllegalArgumentException("The node '" + nodeName + "' is not online");
        }
        String user = Jenkins.getAuthentication2().getName();
        installingOn = nodeName;
        phase = "downloading";
        error = null;
        executor.submit(() -> {
            try {
                doInstall(nodeName, user);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Installing Ollama on '" + nodeName + "' failed", e);
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                phase = "failed";
                AuditLog.get().append("ollama_install_failed", user,
                        Json.object().put("node", nodeName).put("error", error));
            }
        });
    }

    private void doInstall(String nodeName, String user) throws Exception {
        Node n = node(nodeName);
        Computer c = n == null ? null : n.toComputer();
        VirtualChannel channel = c == null ? null : c.getChannel();
        FilePath dir = dir(nodeName);
        if (channel == null || dir == null) {
            throw new IOException("The node '" + nodeName + "' went offline");
        }
        String arch = channel.call(new OllamaOnNode.Platform());
        String url = downloadUrl(arch);
        AuditLog.get().append("ollama_install", user, Json.object().put("node", nodeName).put("version", VERSION)
                .put("url", url).put("sha256", sha256(arch)).put("started", Instant.now().toString()));
        ProxyConfiguration p = Jenkins.get().getProxy();
        String previous;
        synchronized (this) {
            previous = settings.node;
        }
        if (previous != null && !previous.equals(nodeName)) {
            stopQuietly(previous); // MajorDome runs one Ollama: the one on the old node goes
        }
        dir.act(new OllamaOnNode.Install(url, sha256(arch), p == null ? null : p.getName(), p == null ? 0 : p.getPort()));
        synchronized (this) {
            settings.node = nodeName;
            settings.version = VERSION;
            save();
        }
        phase = "starting";
        start();
        phase = "running";
        installingOn = null;
        AuditLog.get().append("ollama_installed", user, Json.object().put("node", nodeName).put("version", VERSION));
    }

    /** Starts the installed Ollama, and on an agent the proxy to it. Waits until Ollama answers. */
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
        dir.act(new OllamaOnNode.Start(nodePort, environment(), 60));
        if (!nodeName.isEmpty() && !proxy.isRunning()) {
            proxy.start(proxyPort, () -> channel(nodeName), nodePort);
        }
        phase = "running";
        error = null;
        LocalModels.get().keepLoaded();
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
                error = e.getMessage();
                phase = "failed";
                LOGGER.log(Level.WARNING, "Cannot start the Ollama MajorDome installed", e);
            }
        });
    }

    private void stopQuietly(@CheckForNull String nodeName) {
        try {
            FilePath dir = dir(nodeName);
            if (dir != null) {
                dir.act(new OllamaOnNode.Stop());
            }
        } catch (IOException | InterruptedException e) {
            LOGGER.log(Level.INFO, "Cannot stop the Ollama MajorDome installed", e);
        }
        proxy.stop();
    }

    /** Stops it and deletes it, models included. Administrators only. */
    public synchronized void remove() throws IOException, InterruptedException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (status().isBusy()) {
            throw new IllegalStateException("Ollama is being installed");
        }
        String nodeName = settings.node;
        if (nodeName == null) {
            return;
        }
        stopQuietly(nodeName);
        FilePath dir = dir(nodeName);
        if (dir != null) {
            dir.deleteRecursive();
        }
        settings = new Settings();
        save();
        phase = "idle";
        error = null;
        AuditLog.get().append("ollama_removed", Jenkins.getAuthentication2().getName(),
                Json.object().put("node", nodeName));
    }

    /** At startup: the Ollama of the controller, or the proxy to the agent's (the agent may connect later). */
    @Initializer(after = InitMilestone.JOB_CONFIG_ADAPTED)
    public static void startAtStartup() {
        ManagedOllama m = get();
        if (m.url() != null) {
            m.startInBackground();
        }
    }

    /** Restarts it when its agent connects again: the Ollama process may have gone with the agent's machine. */
    @Extension
    public static class Reconnect extends ComputerListener {
        @Override
        public void onOnline(Computer c, TaskListener listener) {
            ManagedOllama m = get();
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
