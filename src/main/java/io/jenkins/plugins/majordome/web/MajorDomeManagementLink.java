package io.jenkins.plugins.majordome.web;

import com.fasterxml.jackson.databind.JsonNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.Util;
import hudson.model.ManagementLink;
import hudson.security.Permission;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.Messages;
import io.jenkins.plugins.majordome.actions.ActionException;
import io.jenkins.plugins.majordome.actions.ApprovalStore;
import io.jenkins.plugins.majordome.agent.ChatService;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.local.LocalModelPage;
import io.jenkins.plugins.majordome.usage.UsageStore;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import jenkins.management.Badge;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.interceptor.RequirePOST;

/**
 * Manage Jenkins → MajorDome: changes waiting for a second administrator, token usage per user, and the
 * audit log with its hash chain check. Readable with Overall/SystemRead; approving needs Overall/Administer.
 */
@Extension
public class MajorDomeManagementLink extends ManagementLink {

    static final int AUDIT_ROWS = 200;

    @Override
    public String getIconFileName() {
        return "symbol-chatbubbles-outline plugin-ionicons-api";
    }

    @Override
    public String getDisplayName() {
        return Messages.AdminPage_DisplayName();
    }

    @Override
    public String getDescription() {
        return Messages.AdminPage_Description();
    }

    @Override
    public String getUrlName() {
        return "majordome-admin";
    }

    @NonNull
    @Override
    public Permission getRequiredPermission() {
        return Jenkins.SYSTEM_READ;
    }

    @NonNull
    @Override
    public Category getCategory() {
        return Category.SECURITY;
    }

    /** The number of changes waiting for approval, shown on the Manage Jenkins tile. */
    @CheckForNull
    @Override
    public Badge getBadge() {
        int waiting = ApprovalStore.get().waiting().size();
        return waiting == 0 ? null : new Badge(String.valueOf(waiting),
                waiting + " change(s) waiting for approval", Badge.Severity.WARNING);
    }

    /** {@code /manage/majordome-admin/local}: download and choose a local model. Administrators only. */
    public LocalModelPage getLocal() {
        return new LocalModelPage();
    }

    private static void checkRead() {
        Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);
    }

    public List<ApprovalStore.Request> getWaiting() {
        checkRead();
        return ApprovalStore.get().waiting();
    }

    public boolean isAdministrator() {
        return Jenkins.get().hasPermission(Jenkins.ADMINISTER);
    }

    public String getCurrentUser() {
        return Jenkins.getAuthentication2().getName();
    }

    /** One row of the usage table. */
    public record UsageRow(String user, long inputTokens, long outputTokens, long tokens, long requests,
            @CheckForNull String cost) {}

    public String getMonth() {
        return UsageStore.currentMonth().toString();
    }

    public long getBudget() {
        return MajorDomeConfiguration.get().getMonthlyTokenBudget();
    }

    /** The budget of one user, with the lines for single users and groups. */
    public long budgetOf(String userId) {
        return MajorDomeConfiguration.get().budgetFor(userId);
    }

    public List<UsageRow> usage(@CheckForNull String month) {
        checkRead();
        YearMonth wanted = UsageStore.currentMonth();
        if (Util.fixEmptyAndTrim(month) != null) {
            try {
                wanted = YearMonth.parse(month.trim());
            } catch (DateTimeParseException e) {
                // keep the current month
            }
        }
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        List<UsageRow> rows = new ArrayList<>();
        for (UsageStore.Usage u : UsageStore.get().all(wanted)) {
            Double cost = u.cost(config);
            rows.add(new UsageRow(u.userId(), u.inputTokens(), u.outputTokens(), u.totalTokens(), u.requests(),
                    cost == null ? null : String.format(Locale.ROOT, "%.2f", cost)));
        }
        return rows;
    }

    /** One row of the audit table. */
    public record AuditRow(String time, String event, String actor, String tool, String detail) {}

    /** The most recent audit entries, newest first, optionally only those of {@code user}. */
    public List<AuditRow> audit(@CheckForNull String user) throws IOException {
        checkRead();
        String only = Util.fixEmptyAndTrim(user);
        List<AuditRow> rows = new ArrayList<>();
        for (JsonNode e : AuditLog.get().tail(only == null ? AUDIT_ROWS : AUDIT_ROWS * 10)) {
            JsonNode d = e.path("detail");
            if (only != null && !only.equals(e.path("actor").asText()) && !only.equals(d.path("requestedBy").asText())) {
                continue;
            }
            rows.add(new AuditRow(e.path("ts").asText(), e.path("event").asText(), e.path("actor").asText(),
                    d.path("tool").asText(""), summary(d)));
            if (rows.size() >= AUDIT_ROWS) {
                break;
            }
        }
        return rows;
    }

    private static String summary(JsonNode d) {
        StringBuilder sb = new StringBuilder();
        if (d.hasNonNull("requestedBy")) {
            sb.append("requested by ").append(d.path("requestedBy").asText()).append(". ");
        }
        if (d.hasNonNull("preview")) {
            sb.append(d.path("preview").asText());
        } else if (d.hasNonNull("result")) {
            sb.append(d.path("result").asText());
        } else if (d.has("args")) {
            sb.append(Json.write(d.path("args")));
        } else if (d.has("tools")) {
            String tools = d.path("tools").asText();
            sb.append(tools.isEmpty() ? "no tools" : "tools: " + tools)
                    .append(" · ").append(d.path("inputTokens").asLong() + d.path("outputTokens").asLong())
                    .append(" tokens");
        }
        return sb.toString().strip();
    }

    /** Null when the hash chain is intact, otherwise the first line that breaks it. */
    @CheckForNull
    public Integer getBrokenAuditLine() throws IOException {
        checkRead();
        int line = AuditLog.get().verify();
        return line < 0 ? null : line;
    }

    /**
     * What the status tiles at the top of the page show: the model MajorDome uses, the local engine, and the
     * totals of the sections below.
     */
    public record Status(boolean ready, boolean enabled, @CheckForNull String provider, @CheckForNull String model,
            boolean local, @CheckForNull String engineNode, @CheckForNull String enginePhase, long monthTokens,
            int monthUsers) {

        public boolean isEngineInstalled() {
            return engineNode != null;
        }

        public boolean isEngineRunning() {
            return "running".equals(enginePhase);
        }
    }

    public Status getStatus() {
        checkRead();
        MajorDomeConfiguration config = MajorDomeConfiguration.get();
        io.jenkins.plugins.majordome.llm.LlmProvider p = config.getProvider();
        String model = null;
        boolean local = false;
        io.jenkins.plugins.majordome.local.ManagedLlama managed = io.jenkins.plugins.majordome.local.ManagedLlama.get();
        String engineUrl = managed.url();
        if (p instanceof io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider o) {
            model = o.getModel();
            local = engineUrl != null && o.getBaseUrl().startsWith(engineUrl);
        } else if (p instanceof io.jenkins.plugins.majordome.llm.AnthropicProvider a) {
            model = a.getModel();
        }
        var engine = managed.status();
        long tokens = 0;
        int users = 0;
        for (UsageStore.Usage u : UsageStore.get().all(UsageStore.currentMonth())) {
            tokens += u.totalTokens();
            users++;
        }
        return new Status(config.isReady(), config.isEnabled(), p == null ? null : p.getDescriptor().getDisplayName(),
                model, local, engine.isInstalled() ? engine.getNodeLabel() : null,
                engine.isInstalled() ? engine.phase() : null, tokens, users);
    }

    /** "READ_ONLY", "FOUR_EYES", "ENABLED" or "MIXED": what the write tools do, all together. */
    public String getChangesMode() {
        var writes = io.jenkins.plugins.majordome.policy.ToolPolicies.writeTools();
        var modes = writes.stream().map(io.jenkins.plugins.majordome.policy.ToolPolicies::modeOf).distinct().toList();
        if (modes.size() != 1) {
            return "MIXED";
        }
        return switch (modes.get(0)) {
            case DISABLED -> "READ_ONLY";
            case FOUR_EYES -> "FOUR_EYES";
            case ENABLED -> "ENABLED";
        };
    }

    /** One click for all the tools that change something: read only, four eyes, or enabled. */
    @RequirePOST
    public HttpResponse doChangesMode(@QueryParameter String mode) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        io.jenkins.plugins.majordome.policy.ToolPolicy.Mode m = switch (Util.fixNull(mode)) {
            case "READ_ONLY" -> io.jenkins.plugins.majordome.policy.ToolPolicy.Mode.DISABLED;
            case "FOUR_EYES" -> io.jenkins.plugins.majordome.policy.ToolPolicy.Mode.FOUR_EYES;
            case "ENABLED" -> io.jenkins.plugins.majordome.policy.ToolPolicy.Mode.ENABLED;
            default -> null;
        };
        if (m == null) {
            return HttpResponses.redirectTo(".");
        }
        io.jenkins.plugins.majordome.policy.ToolPolicies.setAllWriteTools(m);
        io.jenkins.plugins.majordome.audit.AuditLog.get().append("changes_mode", Jenkins.getAuthentication2().getName(),
                io.jenkins.plugins.majordome.util.Json.object().put("mode", mode));
        return HttpResponses.redirectTo(".#changes");
    }

    /** Replies users marked as wrong, newest first. They hold conversations: administrators only. */
    public List<io.jenkins.plugins.majordome.feedback.FeedbackStore.Report> getFeedback() {
        if (!isAdministrator()) {
            return List.of();
        }
        return io.jenkins.plugins.majordome.feedback.FeedbackStore.get().list(50);
    }

    /** One report as JSON, to turn it into a benchmark case (with the names made up). */
    public void doFeedbackJson(@QueryParameter String id, org.kohsuke.stapler.StaplerResponse2 rsp) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        String json = io.jenkins.plugins.majordome.feedback.FeedbackStore.get().read(Util.fixNull(id));
        if (json == null) {
            rsp.sendError(404);
            return;
        }
        rsp.setContentType("application/json;charset=UTF-8");
        rsp.setHeader("Content-Disposition", "attachment; filename=\"majordome-feedback-" + id + ".json\"");
        rsp.getWriter().write(json);
    }

    @RequirePOST
    public HttpResponse doDeleteFeedback(@QueryParameter String id) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        io.jenkins.plugins.majordome.feedback.FeedbackStore.get().delete(Util.fixNull(id));
        return HttpResponses.redirectTo(".#feedback");
    }

    /** Guides the assistant proposed, waiting for an administrator. */
    public List<io.jenkins.plugins.majordome.knowledge.GuideProposals.Proposal> getGuideProposals() {
        return isAdministrator() ? io.jenkins.plugins.majordome.knowledge.GuideProposals.get().list() : List.of();
    }

    public List<io.jenkins.plugins.majordome.knowledge.KnowledgePacks.Pack> getKnowledgePacks() {
        return isAdministrator() ? io.jenkins.plugins.majordome.knowledge.KnowledgePacks.get().list() : List.of();
    }

    /** A pack of the catalog, and the version of it installed here ("" when it is not installed). */
    public record CatalogPack(io.jenkins.plugins.majordome.knowledge.KnowledgeCatalog.Entry entry, String installed) {
        public boolean isCurrent() {
            return installed.equals(entry.version());
        }
    }

    /** The packs written for MajorDome, to install with a click. */
    public List<CatalogPack> getCatalogPacks() {
        if (!isAdministrator()) {
            return List.of();
        }
        java.util.Map<String, String> installed = new java.util.HashMap<>();
        for (var p : io.jenkins.plugins.majordome.knowledge.KnowledgePacks.get().list()) {
            installed.put(p.id(), p.version());
        }
        return io.jenkins.plugins.majordome.knowledge.KnowledgeCatalog.entries().stream()
                .map(e -> new CatalogPack(e, installed.getOrDefault(e.id(), "")))
                .toList();
    }

    @RequirePOST
    public HttpResponse doApproveGuide(@QueryParameter String id) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        io.jenkins.plugins.majordome.knowledge.GuideProposals.get().approve(Util.fixNull(id));
        return HttpResponses.redirectTo(".#knowledge");
    }

    @RequirePOST
    public HttpResponse doRejectGuide(@QueryParameter String id) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        io.jenkins.plugins.majordome.knowledge.GuideProposals.get().reject(Util.fixNull(id));
        return HttpResponses.redirectTo(".#knowledge");
    }

    @RequirePOST
    public HttpResponse doInstallPack(@QueryParameter String url, @QueryParameter String sha256) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        try {
            io.jenkins.plugins.majordome.knowledge.KnowledgePacks.get().install(Util.fixNull(url), Util.fixNull(sha256));
            return HttpResponses.redirectTo(".#knowledge");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return HttpResponses.redirectTo(".?knowledgeError=interrupted#knowledge");
        } catch (IOException | IllegalArgumentException e) {
            return HttpResponses.redirectTo(".?knowledgeError=" + Util.rawEncode(String.valueOf(e.getMessage())) + "#knowledge");
        }
    }

    @RequirePOST
    public HttpResponse doRemovePack(@QueryParameter String id) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        io.jenkins.plugins.majordome.knowledge.KnowledgePacks.get().remove(Util.fixNull(id));
        return HttpResponses.redirectTo(".#knowledge");
    }

    @RequirePOST
    public HttpResponse doApprove(@QueryParameter String id) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        try {
            ChatService.Decision decision = ChatService.approve(Util.fixNull(id));
            return HttpResponses.redirectTo(".?done=" + decision.status().name());
        } catch (ActionException e) {
            return HttpResponses.redirectTo(".?error=" + e.getReason().name());
        }
    }

    @RequirePOST
    public HttpResponse doDeny(@QueryParameter String id) {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        try {
            ChatService.deny(Util.fixNull(id));
            return HttpResponses.redirectTo(".?done=REJECTED");
        } catch (ActionException e) {
            return HttpResponses.redirectTo(".?error=" + e.getReason().name());
        }
    }
}
