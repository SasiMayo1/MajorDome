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
    private boolean prepareDiagnoses;
    private boolean fourEyesAfterUntrusted;
    private long monthlyTokenBudget;
    private int conversationRetentionDays;
    private String budgetOverrides = "";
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

    /** The embedding model of semantic search, in Ollama or llama-server (e.g. granite-embedding:278m); empty: words only. */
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

    public boolean isPrepareDiagnoses() {
        return prepareDiagnoses;
    }

    /**
     * Whether a build that did not succeed gets its explanation written in the background, before anyone
     * asks. Off by default: it uses the model (CPU, or tokens of a cloud provider) even when nobody reads it.
     */
    @DataBoundSetter
    public void setPrepareDiagnoses(boolean prepareDiagnoses) {
        this.prepareDiagnoses = prepareDiagnoses;
        save();
    }

    public boolean isFourEyesAfterUntrusted() {
        return fourEyesAfterUntrusted;
    }

    /**
     * Whether risky changes (scripts, job and Pipeline definitions, plugins, quiet down, nodes offline) proposed
     * after reading text written by others (logs, tests, commits) wait for a second administrator. Off by
     * default: an instance with one administrator could not approve them.
     */
    @DataBoundSetter
    public void setFourEyesAfterUntrusted(boolean fourEyesAfterUntrusted) {
        this.fourEyesAfterUntrusted = fourEyesAfterUntrusted;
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

    public int getConversationRetentionDays() {
        return conversationRetentionDays;
    }

    /** Saved conversations untouched for longer than this are deleted; 0 keeps them. */
    @DataBoundSetter
    public void setConversationRetentionDays(int conversationRetentionDays) {
        this.conversationRetentionDays = Math.max(0, conversationRetentionDays);
        save();
    }

    /** Boxed: missing in a configuration saved before they existed, then the defaults apply. */
    private Integer incidentJobs;
    private Integer incidentMinutes;

    /** Jobs failing with the same error within {@link #getIncidentMinutes()} that make an incident; 0 for none. */
    public int getIncidentJobs() {
        return incidentJobs == null ? 3 : incidentJobs;
    }

    @DataBoundSetter
    public void setIncidentJobs(int incidentJobs) {
        this.incidentJobs = incidentJobs <= 0 ? 0 : Math.max(2, incidentJobs);
        save();
    }

    public int getIncidentMinutes() {
        return incidentMinutes == null ? 30 : incidentMinutes;
    }

    @DataBoundSetter
    public void setIncidentMinutes(int incidentMinutes) {
        this.incidentMinutes = Math.max(1, incidentMinutes);
        save();
    }

    public String getBudgetOverrides() {
        return budgetOverrides == null ? "" : budgetOverrides;
    }

    /** Lines {@code name = tokens}, a user id or a group, 0 for no limit: they replace the monthly budget. */
    @DataBoundSetter
    public void setBudgetOverrides(String budgetOverrides) {
        this.budgetOverrides = budgetOverrides == null ? "" : budgetOverrides.strip();
        save();
    }

    /**
     * The monthly budget of {@code userId}: its own line if there is one, otherwise the most generous line among
     * its groups, otherwise {@link #getMonthlyTokenBudget()}. 0 means no limit.
     */
    public long budgetFor(String userId) {
        java.util.Map<String, Long> lines = new java.util.LinkedHashMap<>();
        for (String line : getBudgetOverrides().split("\\R")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            try {
                lines.put(line.substring(0, eq).strip().toLowerCase(java.util.Locale.ROOT),
                        Math.max(0, Long.parseLong(line.substring(eq + 1).strip().replace("_", ""))));
            } catch (NumberFormatException e) {
                // a line that is not a number is ignored, as if it were not there
            }
        }
        if (lines.isEmpty()) {
            return monthlyTokenBudget;
        }
        Long own = lines.get(userId.toLowerCase(java.util.Locale.ROOT));
        if (own != null) {
            return own;
        }
        Long best = null;
        hudson.model.User user = hudson.model.User.getById(userId, false);
        if (user != null) {
            java.util.List<String> groups;
            try {
                groups = user.getAuthorities();
            } catch (RuntimeException e) {
                groups = java.util.List.of(); // the security realm cannot tell now: the general budget applies
            }
            for (String group : groups) {
                Long b = lines.get(group.toLowerCase(java.util.Locale.ROOT));
                if (b != null && (best == null || b == 0 || (best != 0 && b > best))) {
                    best = b;
                }
            }
        }
        return best != null ? best : monthlyTokenBudget;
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
