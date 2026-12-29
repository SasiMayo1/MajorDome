package io.jenkins.plugins.majordome.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** A new {@link ConversationStore} stands for Jenkins after a restart: nothing in memory, only the files. */
@WithJenkins
class ConversationStoreTest {

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.BUILD, MajorDomePermissions.USE).everywhere().to("dev"));
        j.createFreeStyleProject("app");
    }

    private static <T> T as(String user, Callable<T> body) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return body.call();
        }
    }

    private static TurnResult chat(ScriptedProvider model, String message) throws Exception {
        return as("dev", () -> new ChatService(model, 10, Duration.ofMinutes(10))
                .chat(ConversationStore.get().forUser("dev"), message, null));
    }

    @Test
    void transcriptSurvivesARestartButPendingProposalsExpire() throws Exception {
        TurnResult first = chat(new ScriptedProvider().toolCall("trigger_build", "{\"job\":\"app\"}").text("Proposed."), "build app");
        as("dev", () -> ChatService.confirm(ConversationStore.get().forUser("dev"), first.proposals().get(0).id()));
        chat(new ScriptedProvider().toolCall("trigger_build", "{\"job\":\"app\"}").text("Proposed again."), "once more");
        j.waitUntilNoActivity();

        Conversation restored = new ConversationStore().forUser("dev");
        List<TranscriptEntry> t = restored.getTranscript();
        assertEquals(6, t.size(), t.toString());
        assertEquals(TranscriptEntry.Kind.USER, t.get(0).getKind());
        assertEquals("build app", t.get(0).getText());
        assertTrue(t.get(1).getText().startsWith("I prepared this change for you"), t.get(1).getText());
        assertEquals(TranscriptEntry.Kind.PROPOSAL, t.get(2).getKind());
        assertEquals("trigger_build", t.get(2).getToolName());
        assertEquals(TranscriptEntry.Status.EXECUTED, t.get(2).getStatus());
        assertNotNull(t.get(2).getResult());
        assertEquals("once more", t.get(3).getText());
        assertEquals(TranscriptEntry.Status.EXPIRED, t.get(5).getStatus(), "pending actions do not survive a restart");

        assertTrue(restored.messages().isEmpty(), "the model starts a fresh context");
        assertTrue(restored.drainNotes().get(0).contains("Jenkins restarted"), "and is told why");
    }

    @Test
    void resetDeletesTheSavedConversation() throws Exception {
        chat(new ScriptedProvider().text("Hi."), "hello");
        File file = ConversationStore.fileFor("dev");
        assertTrue(file.isFile());

        ConversationStore.get().reset("dev");

        assertFalse(file.exists());
        assertTrue(new ConversationStore().forUser("dev").getTranscript().isEmpty());
    }

    @Test
    void cleanUpDeletesOldConversationsAndThoseOfDeletedUsers() throws Exception {
        chat(new ScriptedProvider().text("Hi."), "hello");
        File dev = ConversationStore.fileFor("dev");
        long twoDaysAgo = System.currentTimeMillis() - Duration.ofDays(2).toMillis();
        assertTrue(dev.setLastModified(twoDaysAgo));
        File gone = ConversationStore.fileFor("gone");
        Files.writeString(gone.toPath(), "{\"user\":\"gone\",\"transcript\":[]}");
        File fresh = ConversationStore.fileFor("new-gone");
        Files.writeString(fresh.toPath(), "{\"user\":\"new-gone\",\"transcript\":[]}");
        assertTrue(gone.setLastModified(twoDaysAgo));

        assertEquals(1, ConversationStore.get().cleanUp(0), "no retention: only the user that does not exist");
        assertFalse(gone.exists());
        assertTrue(dev.exists());
        assertTrue(fresh.exists(), "younger than a day: the user record may still come");

        assertEquals(0, ConversationStore.get().cleanUp(3), "two days old is within three");
        assertEquals(1, ConversationStore.get().cleanUp(1));
        assertFalse(dev.exists());
        assertTrue(ConversationStore.get().forUser("dev").getTranscript().isEmpty(), "not kept in memory either");
    }

    @Test
    void fileNamesDoNotDependOnWhatTheUserIdContains() {
        File file = ConversationStore.fileFor("../../secrets/x y");
        assertEquals(ConversationStore.directory(), file.getParentFile());
        assertFalse(file.getName().contains("secrets"));
    }

    @Test
    void anUnreadableFileStartsANewConversation() throws Exception {
        File file = ConversationStore.fileFor("dev");
        Files.createDirectories(file.getParentFile().toPath());
        Files.writeString(file.toPath(), "{not json", StandardCharsets.UTF_8);

        assertTrue(new ConversationStore().forUser("dev").getTranscript().isEmpty());
        chat(new ScriptedProvider().text("Hi."), "hello"); // and saving over it works
        assertEquals(2, new ConversationStore().forUser("dev").getTranscript().size());
    }
}
