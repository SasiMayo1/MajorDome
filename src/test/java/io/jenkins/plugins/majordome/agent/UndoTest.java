package io.jenkins.plugins.majordome.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.tasks.BuildTrigger;
import io.jenkins.plugins.majordome.actions.ActionException;
import io.jenkins.plugins.majordome.actions.PendingAction;
import io.jenkins.plugins.majordome.actions.UndoStore;
import io.jenkins.plugins.majordome.audit.AuditLog;
import java.time.Duration;
import java.util.concurrent.Callable;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** "Undo" under a change: a new proposal, refused once someone changed the same thing again. */
@WithJenkins
class UndoTest {

    private JenkinsRule j;
    private FreeStyleProject app;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin", "other"));
        app = j.createFreeStyleProject("app");
        app.setDescription("old text");
    }

    private static <T> T asAdmin(Callable<T> body) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById("admin", true).impersonate2())) {
            return body.call();
        }
    }

    /** The model proposes {@code tool} with {@code args}; the admin confirms it. Returns the proposal. */
    private PendingAction proposeAndConfirm(String tool, String args, String request) throws Exception {
        ScriptedProvider model = new ScriptedProvider().toolCall(tool, args).text("proposed");
        Conversation conv = ConversationStore.get().forUser("admin");
        PendingAction p = asAdmin(() -> new ChatService(model, 10, Duration.ofMinutes(10)).chat(conv, request, null))
                .proposals().get(0);
        ChatService.Decision d = asAdmin(() -> ChatService.confirm(conv, p.id()));
        assertTrue(d.executed(), d.message());
        return p;
    }

    private static final String CHANGE = "{\"job\":\"app\",\"find\":\"<description>old text</description>\","
            + "\"replace\":\"<description>new text</description>\"}";

    @Test
    void aConfigurationChangeIsUndoneByANewProposal() throws Exception {
        PendingAction change = proposeAndConfirm("update_job_config", CHANGE, "change the description of app");
        assertEquals("new text", app.getDescription());
        assertTrue(UndoStore.get().canUndo(change.id(), "admin"));
        assertFalse(UndoStore.get().canUndo(change.id(), "other"), "only who made it");

        Conversation conv = ConversationStore.get().forUser("admin");
        PendingAction undo = asAdmin(() -> ChatService.proposeUndo(conv, change.id()));
        assertTrue(undo.preview().startsWith("Undo: Change the configuration of 'app'"), undo.preview());
        assertTrue(undo.preview().contains("+ <description>old text</description>"), undo.preview());
        assertEquals("new text", app.getDescription(), "nothing changes before the confirmation");

        assertTrue(asAdmin(() -> ChatService.confirm(conv, undo.id())).executed());
        assertEquals("old text", app.getDescription());
        assertFalse(UndoStore.get().canUndo(change.id(), "admin"), "undone once");
        assertTrue(UndoStore.get().canUndo(undo.id(), "admin"), "the undo can be undone in its turn");
        assertTrue(AuditLog.get().tail(10).stream().anyMatch(e -> e.path("event").asText().equals("undo_proposed")));
    }

    @Test
    void anUndoIsRefusedOnceTheSameThingWasChangedAgain() throws Exception {
        PendingAction change = proposeAndConfirm("update_job_config", CHANGE, "change the description of app");
        app.setDescription("changed by hand");
        Conversation conv = ConversationStore.get().forUser("admin");
        ActionException e = assertThrows(ActionException.class, () -> asAdmin(() -> ChatService.proposeUndo(conv, change.id())));
        assertEquals(ActionException.Reason.CONFLICT, e.getReason());
        assertEquals("changed by hand", app.getDescription());

        // Changed between the undo proposal and its confirmation: refused at the confirmation.
        app.setDescription("new text");
        PendingAction again = proposeAndConfirm("update_job_config",
                "{\"job\":\"app\",\"find\":\"new text\",\"replace\":\"newer text\"}", "change the description of app");
        PendingAction undo = asAdmin(() -> ChatService.proposeUndo(conv, again.id()));
        app.setDescription("someone else");
        ChatService.Decision d = asAdmin(() -> ChatService.confirm(conv, undo.id()));
        assertFalse(d.executed());
        assertEquals(ChatService.CHANGED_SINCE, d.message());
        assertEquals("someone else", app.getDescription());
    }

    @Test
    void disablingAJobNamesTheJobsDownstreamAndCanBeUndone() throws Exception {
        FreeStyleProject deploy = j.createFreeStyleProject("deploy");
        app.getPublishersList().add(new BuildTrigger("deploy", Result.SUCCESS));
        j.jenkins.rebuildDependencyGraph();

        PendingAction off = proposeAndConfirm("set_job_enabled", "{\"job\":\"app\",\"enabled\":false}", "disable app");
        assertTrue(off.preview().contains("Jobs started after it: deploy"), off.preview());
        assertTrue(app.isDisabled());

        Conversation conv = ConversationStore.get().forUser("admin");
        PendingAction undo = asAdmin(() -> ChatService.proposeUndo(conv, off.id()));
        assertEquals("Undo: Enable job 'app'", undo.preview());
        assertTrue(asAdmin(() -> ChatService.confirm(conv, undo.id())).executed());
        assertFalse(app.isDisabled());
        assertFalse(deploy.isDisabled());
    }
}
