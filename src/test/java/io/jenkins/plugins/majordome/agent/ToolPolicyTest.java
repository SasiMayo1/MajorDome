package io.jenkins.plugins.majordome.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.Cause;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.actions.ActionException;
import io.jenkins.plugins.majordome.actions.ApprovalStore;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.policy.ToolPolicy;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.springframework.security.access.AccessDeniedException;

@WithJenkins
class ToolPolicyTest {

    private JenkinsRule j;
    private FreeStyleProject app;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin", "root")
                .grant(Jenkins.READ, Item.READ, Item.BUILD, MajorDomePermissions.USE).everywhere().to("dev"));
        app = j.createFreeStyleProject("app");
        app.setQuietPeriod(0);
    }

    private static <T> T as(String user, Callable<T> body) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return body.call();
        }
    }

    private static void policy(String tool, ToolPolicy.Mode mode) {
        MajorDomeConfiguration.get().setToolPolicies(List.of(new ToolPolicy(tool, mode)));
    }

    /** {@code user} asks for a build of app and confirms the proposal; returns its id. */
    private static String proposeAndConfirm(String user, TranscriptEntry.Status expected) throws Exception {
        ScriptedProvider model = new ScriptedProvider().toolCall("trigger_build", "{\"job\":\"app\"}").text("proposed");
        TurnResult turn = as(user, () -> new ChatService(model, 10, Duration.ofMinutes(10))
                .chat(ConversationStore.get().forUser(user), "build app", null));
        String id = turn.proposals().get(0).id();
        ChatService.Decision decision = as(user, () -> ChatService.confirm(ConversationStore.get().forUser(user), id));
        assertEquals(expected, decision.status(), decision.message());
        return id;
    }

    private static TranscriptEntry proposalOf(String user, String id) {
        return ConversationStore.get().forUser(user).getTranscript().stream()
                .filter(e -> id.equals(e.getActionId())).findFirst().orElseThrow();
    }

    private static List<String> events() throws Exception {
        return AuditLog.get().tail(50).stream().map(e -> e.path("event").asText()).toList();
    }

    @Test
    void disabledToolIsNeverOffered() throws Exception {
        policy("trigger_build", ToolPolicy.Mode.DISABLED);
        ScriptedProvider model = new ScriptedProvider().text("hi");
        as("admin", () -> new ChatService(model, 10, Duration.ofMinutes(10))
                .chat(ConversationStore.get().forUser("admin"), "hello", null));
        assertFalse(model.offeredTools().contains("trigger_build"), "disabled even for administrators");
        assertTrue(model.offeredTools().contains("abort_build"));
    }

    @Test
    void disablingAToolStopsProposalsMadeBefore() throws Exception {
        ScriptedProvider model = new ScriptedProvider().toolCall("trigger_build", "{\"job\":\"app\"}").text("proposed");
        String id = as("dev", () -> new ChatService(model, 10, Duration.ofMinutes(10))
                .chat(ConversationStore.get().forUser("dev"), "build app", null)).proposals().get(0).id();

        policy("trigger_build", ToolPolicy.Mode.DISABLED);
        ChatService.Decision decision = as("dev", () -> ChatService.confirm(ConversationStore.get().forUser("dev"), id));

        assertEquals(TranscriptEntry.Status.FAILED, decision.status());
        assertTrue(app.getBuilds().isEmpty());
    }

    @Test
    void fourEyesWaitsForASecondAdministratorAndRunsAsThem() throws Exception {
        policy("trigger_build", ToolPolicy.Mode.FOUR_EYES);
        String id = proposeAndConfirm("dev", TranscriptEntry.Status.AWAITING_APPROVAL);

        assertTrue(j.jenkins.getQueue().isEmpty(), "nothing runs before the approval");
        assertTrue(app.getBuilds().isEmpty());
        assertEquals(TranscriptEntry.Status.AWAITING_APPROVAL, proposalOf("dev", id).getStatus());
        assertEquals(1, ApprovalStore.get().waiting().size());

        assertThrows(AccessDeniedException.class, () -> as("dev", () -> ChatService.approve(id)),
                "users who are not administrators cannot approve");

        ChatService.Decision decision = as("admin", () -> ChatService.approve(id));
        assertTrue(decision.executed(), decision.message());
        j.waitUntilNoActivity();
        assertEquals(1, app.getBuilds().size());
        assertEquals("admin", app.getLastBuild().getCause(Cause.UserIdCause.class).getUserId(),
                "the change runs as the approving administrator");

        assertEquals(TranscriptEntry.Status.EXECUTED, proposalOf("dev", id).getStatus());
        assertTrue(ApprovalStore.get().waiting().isEmpty());
        List<String> events = events();
        assertTrue(events.contains("approval_requested"), events.toString());
        JsonNode executed = AuditLog.get().tail(1).get(0);
        assertEquals("action_executed", executed.path("event").asText());
        assertEquals("admin", executed.path("actor").asText());
        assertEquals("dev", executed.path("detail").path("requestedBy").asText());
        assertEquals(-1, AuditLog.get().verify());

        // The model hears about it on the next turn.
        ScriptedProvider next = new ScriptedProvider().text("ok");
        as("dev", () -> new ChatService(next, 10, Duration.ofMinutes(10))
                .chat(ConversationStore.get().forUser("dev"), "and now?", null));
        String sent = next.requests().get(0).messages().get(next.requests().get(0).messages().size() - 1).getText();
        assertTrue(sent.contains("The administrator admin approved the change"), sent);

        ActionException again = assertThrows(ActionException.class, () -> as("root", () -> ChatService.approve(id)));
        assertEquals(ActionException.Reason.NOT_FOUND, again.getReason(), "a request is decided once");
    }

    /**
     * After the model read a log, every proposal carries the warning, and with the option on a risky change
     * waits for a second administrator while starting a build does not.
     */
    @Test
    void changesProposedAfterReadingALogAreFlaggedAndRiskyOnesWaitWhenAsked() throws Exception {
        j.buildAndAssertSuccess(app);
        MajorDomeConfiguration.get().setFourEyesAfterUntrusted(true);
        ScriptedProvider model = new ScriptedProvider()
                .toolCall("get_build_log", "{\"job\":\"app\"}")
                .toolCall("trigger_build", "{\"job\":\"app\"}")
                .toolCall("quiet_down", "{\"quiet\":true}")
                .text("proposed");
        ChatService chat = new ChatService(model, 10, Duration.ofMinutes(10));
        Conversation conv = ConversationStore.get().forUser("admin");
        var build = as("admin", () -> chat.chat(conv, "read the log of app, then build app", null)).proposals().get(0);
        assertTrue(build.preview().startsWith("⚠️ WARNING: this conversation read text written by others"), build.preview());
        assertTrue(as("admin", () -> ChatService.confirm(conv, build.id())).executed(),
                "starting a build is not risky: it runs at once");
        j.waitUntilNoActivity();

        var quietTurn = as("admin", () -> chat.chat(conv, "now put Jenkins in quiet down", null));
        var lastSent = model.requests().get(model.requests().size() - 1).messages();
        assertEquals(1, quietTurn.proposals().size(), lastSent.get(lastSent.size() - 1).getText());
        var quiet = quietTurn.proposals().get(0);
        assertEquals(TranscriptEntry.Status.AWAITING_APPROVAL, as("admin", () -> ChatService.confirm(conv, quiet.id())).status());
        assertFalse(j.jenkins.isQuietingDown(), "nothing changes before a second administrator approves");
        assertTrue(as("root", () -> ChatService.approve(quiet.id())).executed());
        assertTrue(j.jenkins.isQuietingDown());
        j.jenkins.doCancelQuietDown();
    }

    @Test
    void anAdministratorCannotApproveTheirOwnRequest() throws Exception {
        policy("trigger_build", ToolPolicy.Mode.FOUR_EYES);
        String id = proposeAndConfirm("admin", TranscriptEntry.Status.AWAITING_APPROVAL);

        ActionException own = assertThrows(ActionException.class, () -> as("admin", () -> ChatService.approve(id)));
        assertEquals(ActionException.Reason.NOT_YOURS, own.getReason());
        assertEquals(1, ApprovalStore.get().waiting().size(), "still waiting for someone else");

        assertTrue(as("root", () -> ChatService.approve(id)).executed());
    }

    @Test
    void deniedChangeIsNotExecuted() throws Exception {
        policy("trigger_build", ToolPolicy.Mode.FOUR_EYES);
        String id = proposeAndConfirm("dev", TranscriptEntry.Status.AWAITING_APPROVAL);

        as("root", () -> {
            ChatService.deny(id);
            return null;
        });

        assertTrue(app.getBuilds().isEmpty());
        TranscriptEntry entry = proposalOf("dev", id);
        assertEquals(TranscriptEntry.Status.REJECTED, entry.getStatus());
        assertNotNull(entry.getResult());
        assertTrue(entry.getResult().contains("root"), entry.getResult());
        assertTrue(events().contains("approval_denied"));
    }

    @Test
    void fourEyesOnAReadToolChangesNothing() throws Exception {
        policy("list_jobs", ToolPolicy.Mode.FOUR_EYES);
        ScriptedProvider model = new ScriptedProvider().toolCall("list_jobs", "{}").text("done");
        TurnResult turn = as("dev", () -> new ChatService(model, 10, Duration.ofMinutes(10))
                .chat(ConversationStore.get().forUser("dev"), "jobs?", null));
        assertTrue(turn.proposals().isEmpty());
        assertTrue(model.lastToolResults().get(0).content().contains("app"));
    }

    @Test
    void waitingRequestsComeBackExpiredAfterARestart() throws Exception {
        TranscriptEntry entry = TranscriptEntry.proposal("x", "trigger_build", "Build app");
        entry.resolve(TranscriptEntry.Status.AWAITING_APPROVAL, null);
        TranscriptEntry restored = TranscriptEntry.fromJson(entry.toJson());
        assertEquals(TranscriptEntry.Status.EXPIRED, restored.getStatus());
    }
}
