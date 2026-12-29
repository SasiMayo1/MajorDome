package io.jenkins.plugins.majordome.local;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Util;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerProxy;
import org.kohsuke.stapler.interceptor.RequirePOST;

/**
 * Manage Jenkins → MajorDome → Local model: installs llama-server with a model of the {@link LocalModelCatalog}
 * on a node and uses it ({@link ManagedLlama}), or downloads one into an Ollama installed by hand
 * ({@link LocalModels}). Shows this machine's memory. Administrators only.
 */
public class LocalModelPage implements StaplerProxy {

    @Override
    public Object getTarget() {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        return this;
    }

    /** What Ollama answered: its version and installed models, or why it could not be reached. */
    public record OllamaState(String url, @CheckForNull String version, List<String> installed, @CheckForNull String error) {
        public boolean isReachable() {
            return version != null;
        }
    }

    /** One row of a model table. */
    public record Row(LocalModelCatalog.Model model, boolean installed, boolean inUse, boolean recommended,
            boolean fits) {}

    public String ollamaUrl(@CheckForNull String url) {
        if (Util.fixEmptyAndTrim(url) != null) {
            return OllamaClient.normalize(url);
        }
        // The configured server, unless it is the engine MajorDome installed: that is no Ollama.
        return isUsingEngine() ? OllamaClient.DEFAULT_URL : LocalModels.configuredOllamaUrl();
    }

    public String getEngineVersion() {
        return ManagedLlama.VERSION;
    }

    public ManagedLlama.Status getManaged() {
        return ManagedLlama.get().status();
    }

    /** The node of the Ollama MajorDome 0.1 installed, or null. */
    @CheckForNull
    public String getLegacyOllamaNode() {
        String node = ManagedLlama.get().legacyOllamaNode();
        return node == null ? null : node.isEmpty() ? "controller (built-in)" : node;
    }

    /** A node to install on: its name ("" for the controller) and what the page shows. */
    public record NodeChoice(String name, String label) {}

    /** The online nodes, agents first: running a model on the controller slows Jenkins down. */
    public List<NodeChoice> getNodeChoices() {
        List<NodeChoice> out = new ArrayList<>();
        for (hudson.model.Node n : Jenkins.get().getNodes()) {
            hudson.model.Computer c = n.toComputer();
            if (c != null && c.isOnline()) {
                out.add(new NodeChoice(n.getNodeName(), n.getNodeName()));
            }
        }
        out.add(new NodeChoice("", "controller (built-in)"));
        return out;
    }

    public List<LocalModelCatalog.Model> getModels() {
        return LocalModelCatalog.MODELS;
    }

    /** The rows of the models of the engine MajorDome installed. */
    public List<Row> getManagedRows() {
        ManagedLlama.Status s = getManaged();
        double ram = LocalModels.totalRamGb();
        // A slower build or a measured slow machine: the smallest model that fits, whatever the memory.
        LocalModelCatalog.Model recommended = s.isCompat() || s.isAvx() || s.isSlow()
                ? LocalModelCatalog.recommendedFor(Math.min(ram, LocalModelCatalog.SMALL_RAM_GB))
                : LocalModelCatalog.recommendedFor(ram);
        String url = ManagedLlama.get().url();
        String configured = LocalModels.configuredModel();
        boolean pointsAtEngine = url != null && LocalModels.configuredOllamaUrl().equals(url);
        List<Row> rows = new ArrayList<>();
        for (LocalModelCatalog.Model m : LocalModelCatalog.MODELS) {
            boolean using = pointsAtEngine && m.servedName().equals(configured);
            rows.add(new Row(m, s.models().contains(m.id()), using, m.equals(recommended), m.minRamGb() <= ram));
        }
        return rows;
    }

    /** Whether MajorDome uses the engine MajorDome installed. */
    public boolean isUsingEngine() {
        String url = ManagedLlama.get().url();
        return url != null && LocalModels.configuredOllamaUrl().equals(url);
    }

    /** Whether MajorDome uses a model of the list in an Ollama installed by hand. */
    public boolean isUsingOllama() {
        String model = LocalModels.configuredModel();
        return !isUsingEngine() && model != null && (model.endsWith("-majordome") || model.endsWith(":majordome"));
    }

    public OllamaState ollama(@CheckForNull String url) {
        OllamaClient client = new OllamaClient(ollamaUrl(url));
        try {
            String version = client.version();
            return new OllamaState(client.getBaseUrl(), version, client.installed(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new OllamaState(client.getBaseUrl(), null, List.of(), "interrupted");
        } catch (Exception e) {
            return new OllamaState(client.getBaseUrl(), null, List.of(),
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    public String getRamGb() {
        return String.format(Locale.ROOT, "%.1f", LocalModels.totalRamGb());
    }

    public int getCpuCores() {
        return LocalModels.cpuCores();
    }

    @CheckForNull
    public LocalModelCatalog.Model getRecommended() {
        return LocalModelCatalog.recommendedFor(LocalModels.totalRamGb());
    }

    public List<Row> rows(OllamaState state) {
        double ram = LocalModels.totalRamGb();
        LocalModelCatalog.Model recommended = LocalModelCatalog.recommendedFor(ram);
        String inUse = LocalModels.configuredModel();
        List<Row> rows = new ArrayList<>();
        for (LocalModelCatalog.Model m : LocalModelCatalog.MODELS) {
            String variant = LocalModelCatalog.variantOf(m.id());
            boolean installed = state.installed().contains(m.id()) || state.installed().contains(variant);
            boolean using = m.id().equals(inUse) || variant.equals(inUse);
            rows.add(new Row(m, installed, using, m.equals(recommended), m.minRamGb() <= ram));
        }
        return rows;
    }

    @CheckForNull
    public LocalModels.Download getDownload() {
        return LocalModels.get().getDownload();
    }

    public boolean isDownloading() {
        return LocalModels.get().isDownloading();
    }

    private static HttpResponse error(Exception e) {
        return HttpResponses.redirectTo(".?error=" + Util.rawEncode(e.getMessage() == null ? e.toString() : e.getMessage()));
    }

    // The engine MajorDome installs.

    @RequirePOST
    public HttpResponse doInstallEngine(@QueryParameter String node, @QueryParameter String model) {
        try {
            ManagedLlama.get().install(Util.fixNull(node), Util.fixNull(model));
            return HttpResponses.redirectTo(".");
        } catch (IllegalArgumentException | IllegalStateException e) {
            return error(e);
        }
    }

    @RequirePOST
    public HttpResponse doStartEngine() {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        try {
            ManagedLlama m = ManagedLlama.get();
            if (m.status().isRunning()) {
                m.restartNow();
            } else {
                m.start();
            }
            return HttpResponses.redirectTo(".");
        } catch (Exception e) {
            return error(e);
        }
    }

    @RequirePOST
    public HttpResponse doRemoveEngine() {
        try {
            ManagedLlama.get().remove();
            return HttpResponses.redirectTo(".");
        } catch (Exception e) {
            return error(e);
        }
    }

    @RequirePOST
    public HttpResponse doEngineDownload(@QueryParameter String model) {
        try {
            ManagedLlama.get().download(Util.fixNull(model));
            return HttpResponses.redirectTo(".");
        } catch (IllegalArgumentException | IllegalStateException e) {
            return error(e);
        }
    }

    @RequirePOST
    public HttpResponse doEngineCancel() {
        ManagedLlama.get().cancel();
        return HttpResponses.redirectTo(".");
    }

    @RequirePOST
    public HttpResponse doEngineUse(@QueryParameter String model) {
        try {
            ManagedLlama.get().use(Util.fixNull(model));
            return HttpResponses.redirectTo(".?using=" + Util.rawEncode(model));
        } catch (Exception e) {
            return error(e);
        }
    }

    @RequirePOST
    public HttpResponse doEngineDelete(@QueryParameter String model) {
        try {
            ManagedLlama.get().delete(Util.fixNull(model));
            return HttpResponses.redirectTo(".?deleted=" + Util.rawEncode(model));
        } catch (Exception e) {
            return error(e);
        }
    }

    @RequirePOST
    public HttpResponse doRemoveLegacyOllama() {
        try {
            ManagedLlama.get().removeLegacyOllama();
            return HttpResponses.redirectTo(".");
        } catch (Exception e) {
            return error(e);
        }
    }

    // An Ollama installed by hand.

    private static HttpResponse back(String url, String key, String value) {
        return HttpResponses.redirectTo(".?url=" + Util.rawEncode(url) + "&" + key + "=" + Util.rawEncode(value)
                + "#ollama");
    }

    @RequirePOST
    public HttpResponse doDownload(@QueryParameter String url, @QueryParameter String model) {
        String u = ollamaUrl(url);
        try {
            LocalModels.get().startDownload(u, Util.fixNull(model));
            return back(u, "started", model);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return back(u, "error", e.getMessage());
        }
    }

    @RequirePOST
    public HttpResponse doCancel(@QueryParameter String url) {
        LocalModels.get().cancel();
        return back(ollamaUrl(url), "stopped", "1");
    }

    @RequirePOST
    public HttpResponse doUse(@QueryParameter String url, @QueryParameter String model) {
        String u = ollamaUrl(url);
        try {
            LocalModels.get().use(u, Util.fixNull(model));
            return back(u, "using", model);
        } catch (Exception e) {
            return back(u, "error", e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    @RequirePOST
    public HttpResponse doDelete(@QueryParameter String url, @QueryParameter String model) {
        String u = ollamaUrl(url);
        try {
            LocalModels.get().delete(u, Util.fixNull(model));
            return back(u, "deleted", model);
        } catch (Exception e) {
            return back(u, "error", e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }
}
