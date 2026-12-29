package io.jenkins.plugins.majordome.web;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.model.Computer;
import hudson.model.Node;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.Messages;
import io.jenkins.plugins.majordome.llm.LlmException;
import io.jenkins.plugins.majordome.llm.LlmProvider;
import io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider;
import io.jenkins.plugins.majordome.local.ManagedLlama;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;
import org.jvnet.localizer.Localizable;

/**
 * What a user reads when the model cannot answer: what happened and what to do, in their language, instead
 * of "Cannot reach http://127.0.0.1:11436/v1: java.net.ConnectException". Administrators also get the detail
 * and where to fix it; other users are asked to tell one.
 */
final class ProviderErrors {

    private ProviderErrors() {}

    private static final Pattern HTTP_STATUS = Pattern.compile("HTTP (\\d{3})");

    static String explain(LlmException e, Locale locale, boolean administrator) {
        String detail = e.getMessage() == null ? e.toString() : e.getMessage();
        Localizable what = classify(e, detail);
        if (what == null) {
            return detail;
        }
        Localizable next = administrator ? Messages._ProviderError_AdminFix(detail) : Messages._ProviderError_AskAdmin();
        return what.toString(locale) + " " + next.toString(locale);
    }

    @CheckForNull
    static Localizable classify(Throwable e, String detail) {
        LlmProvider provider = MajorDomeConfiguration.get().getProvider();
        String url = provider instanceof OpenAiCompatibleProvider o ? o.getBaseUrl() : "";
        String model = provider instanceof OpenAiCompatibleProvider o ? o.getModel() : "";
        if (has(e, HttpTimeoutException.class)) {
            return Messages._ProviderError_Timeout();
        }
        String agent = managedAgentOffline(url);
        if (agent != null || detail.contains("agent that runs the local model is offline")) {
            return Messages._ProviderError_AgentOffline(agent == null ? "" : agent);
        }
        if (has(e, ConnectException.class) || detail.startsWith("Cannot reach")) {
            return Messages._ProviderError_Unreachable(url.isEmpty() ? "the model server" : url);
        }
        Matcher status = HTTP_STATUS.matcher(detail);
        int code = status.find() ? Integer.parseInt(status.group(1)) : 0;
        if ((code == 404 || code == 400) && detail.contains("not found") && !model.isEmpty()) { // 400: llama-server
            return Messages._ProviderError_ModelMissing(model);
        }
        if (code == 401 || code == 403) {
            return Messages._ProviderError_Auth(code);
        }
        if (code == 429) {
            return Messages._ProviderError_RateLimit();
        }
        return null;
    }

    /** The agent that runs the local model engine MajorDome installed, when MajorDome uses it and the agent is offline. */
    @CheckForNull
    private static String managedAgentOffline(String providerUrl) {
        ManagedLlama managed = ManagedLlama.get();
        String managedUrl = managed.url();
        String node = managed.status().node();
        if (managedUrl == null || node == null || node.isEmpty() || !providerUrl.startsWith(managedUrl)) {
            return null;
        }
        Node n = Jenkins.get().getNode(node);
        Computer c = n == null ? null : n.toComputer();
        return c == null || c.isOffline() ? node : null;
    }

    private static boolean has(Throwable e, Class<? extends Throwable> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }
}
