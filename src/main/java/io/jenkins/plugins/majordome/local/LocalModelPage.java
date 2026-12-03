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
 * Manage Jenkins → MajorDome → Local model: checks Ollama, shows this machine's memory, and lets an
 * administrator download a model of the {@link LocalModelCatalog} and use it. Administrators only.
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

    /** One row of the model table. */
    public record Row(LocalModelCatalog.Model model, boolean installed, boolean inUse, boolean recommended,
            boolean fits) {}

    public String ollamaUrl(@CheckForNull String url) {
        if (Util.fixEmptyAndTrim(url) != null) {
            return OllamaClient.normalize(url);
        }
        String managed = ManagedOllama.get().url();
        return managed != null ? managed : LocalModels.configuredOllamaUrl();
    }

    public String getOllamaVersion() {
        return ManagedOllama.VERSION;
    }

    public ManagedOllama.Status getManaged() {
        return ManagedOllama.get().status();
    }

    /** A node to install Ollama on: its name ("" for the controller) and what the page shows. */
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

    @RequirePOST
    public HttpResponse doInstallOllama(@QueryParameter String node) {
        try {
            ManagedOllama.get().install(Util.fixNull(node));
            return HttpResponses.redirectTo(".?installing=1");
        } catch (IllegalArgumentException | IllegalStateException e) {
            return HttpResponses.redirectTo(".?error=" + Util.rawEncode(e.getMessage()));
        }
    }

    @RequirePOST
    public HttpResponse doStartOllama() {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        try {
            ManagedOllama.get().start();
            return HttpResponses.redirectTo(".");
        } catch (Exception e) {
            return HttpResponses.redirectTo(".?error=" + Util.rawEncode(String.valueOf(e.getMessage())));
        }
    }

    @RequirePOST
    public HttpResponse doRemoveOllama() {
        try {
            ManagedOllama.get().remove();
            return HttpResponses.redirectTo(".?removed=1");
        } catch (Exception e) {
            return HttpResponses.redirectTo(".?error=" + Util.rawEncode(String.valueOf(e.getMessage())));
        }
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

    private static HttpResponse back(String url, String key, String value) {
        return HttpResponses.redirectTo(".?url=" + Util.rawEncode(url) + "&" + key + "=" + Util.rawEncode(value));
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
