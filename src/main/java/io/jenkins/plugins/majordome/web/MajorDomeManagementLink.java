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
