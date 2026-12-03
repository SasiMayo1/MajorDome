package io.jenkins.plugins.majordome;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.ExtensionList;
import io.jenkins.plugins.majordome.llm.LlmProvider;
import io.jenkins.plugins.majordome.policy.ToolPolicy;
import java.util.ArrayList;
import java.util.List;
import jenkins.model.GlobalConfiguration;
import net.sf.json.JSONObject;
import org.kohsuke.stapler.StaplerRequest2;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundSetter;

/** Manage Jenkins → System → MajorDome. Also configurable with Configuration as Code under {@code majordome:}. */
@Extension
@Symbol("majordome")
public class MajorDomeConfiguration extends GlobalConfiguration {

    private boolean enabled = true;
    private LlmProvider provider;
    private int maxToolIterations = 10;
    private int proposalTtlMinutes = 10;
    private boolean allowBuildLogs = true;
    private String embeddingModel = "";
    private boolean showFloatingWidget = true;
    private long monthlyTokenBudget;
    private double inputCostPerMillionTokens;
    private double outputCostPerMillionTokens;
    private List<ToolPolicy> toolPolicies = new ArrayList<>();

    public MajorDomeConfiguration() {
        load();
    }

    public static MajorDomeConfiguration get() {
        return ExtensionList.lookupSingleton(MajorDomeConfiguration.class);
    }

    @NonNull
    @Override
    public String getDisplayName() {
        return "MajorDome";
    }

    public boolean isEnabled() {
        return enabled;
    }

    @DataBoundSetter
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        save();
    }

    @CheckForNull
    public LlmProvider getProvider() {
        return provider;
    }

    @DataBoundSetter
    public void setProvider(LlmProvider provider) {
        this.provider = provider;
        save();
    }

    public int getMaxToolIterations() {
        return maxToolIterations;
    }

    /** Upper bound on model ↔ tool round trips per user message. */
    @DataBoundSetter
    public void setMaxToolIterations(int maxToolIterations) {
        this.maxToolIterations = Math.max(1, Math.min(50, maxToolIterations));
        save();
    }

    public int getProposalTtlMinutes() {
        return proposalTtlMinutes;
    }

    @DataBoundSetter
    public void setProposalTtlMinutes(int proposalTtlMinutes) {
        this.proposalTtlMinutes = Math.max(1, Math.min(120, proposalTtlMinutes));
        save();
    }

    /** The Ollama embedding model of semantic search (e.g. granite-embedding:278m); empty: words only. */
    public String getEmbeddingModel() {
        return embeddingModel == null ? "" : embeddingModel;
    }

    @DataBoundSetter
    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel == null ? "" : embeddingModel.trim();
        save();
    }

    public boolean isAllowBuildLogs() {
        return allowBuildLogs;
    }

    /** Whether console logs (redacted) may be sent to the model provider. */
    @DataBoundSetter
    public void setAllowBuildLogs(boolean allowBuildLogs) {
        this.allowBuildLogs = allowBuildLogs;
        save();
    }

    public boolean isShowFloatingWidget() {
        return showFloatingWidget;
    }

    @DataBoundSetter
    public void setShowFloatingWidget(boolean showFloatingWidget) {
        this.showFloatingWidget = showFloatingWidget;
        save();
    }

    public long getMonthlyTokenBudget() {
        return monthlyTokenBudget;
    }

    /**
     * Input plus output tokens each user may use per calendar month (UTC); 0 means no limit. Checked when a
     * message is sent: a reply already being written is never cut off.
     */
    @DataBoundSetter
    public void setMonthlyTokenBudget(long monthlyTokenBudget) {
        this.monthlyTokenBudget = Math.max(0, monthlyTokenBudget);
        save();
    }

    public double getInputCostPerMillionTokens() {
        return inputCostPerMillionTokens;
    }

    /** Price of a million input tokens, to estimate costs; 0 means "do not show costs". */
    @DataBoundSetter
    public void setInputCostPerMillionTokens(double inputCostPerMillionTokens) {
        this.inputCostPerMillionTokens = Math.max(0, inputCostPerMillionTokens);
        save();
    }

    public double getOutputCostPerMillionTokens() {
        return outputCostPerMillionTokens;
    }

    @DataBoundSetter
    public void setOutputCostPerMillionTokens(double outputCostPerMillionTokens) {
        this.outputCostPerMillionTokens = Math.max(0, outputCostPerMillionTokens);
        save();
    }

    @Override
    public boolean configure(StaplerRequest2 req, JSONObject json) throws FormException {
        // A form with no policy rows sends no "toolPolicies" at all, and the setter would not be called.
        toolPolicies = new ArrayList<>();
        return super.configure(req, json);
    }

    @NonNull
    public List<ToolPolicy> getToolPolicies() {
        List<ToolPolicy> policies = toolPolicies;
        return policies == null ? List.of() : policies;
    }

    /** Per-tool settings: disabled, or approved by a second administrator. Tools not listed are enabled. */
    @DataBoundSetter
    public void setToolPolicies(List<ToolPolicy> toolPolicies) {
        this.toolPolicies = toolPolicies == null
                ? new ArrayList<>()
                : new ArrayList<>(toolPolicies.stream().filter(p -> !p.getTool().isEmpty()).toList());
        save();
    }

    public boolean isReady() {
        return enabled && provider != null;
    }
}
