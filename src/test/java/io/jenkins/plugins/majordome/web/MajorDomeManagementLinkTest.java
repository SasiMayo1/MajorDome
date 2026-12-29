package io.jenkins.plugins.majordome.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.MajorDomePermissions;
import io.jenkins.plugins.majordome.actions.ApprovalStore;
import io.jenkins.plugins.majordome.agent.ChatService;
import io.jenkins.plugins.majordome.agent.ConversationStore;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.policy.ToolPolicy;
import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class MajorDomeManagementLinkTest {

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

    private JenkinsRule.WebClient client(String user) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().withThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setJavaScriptEnabled(false);
        return wc.login(user);
    }

    /** dev asks for a build under the four-eyes policy and confirms it; returns the request id. */
    private static String waitingRequest() throws Exception {
        MajorDomeConfiguration.get().setToolPolicies(List.of(new ToolPolicy("trigger_build", ToolPolicy.Mode.FOUR_EYES)));
        try (ACLContext ignored = ACL.as2(User.getById("dev", true).impersonate2())) {
            ScriptedProvider model = new ScriptedProvider().toolCall("trigger_build", "{\"job\":\"app\"}").text("ok");
            String id = new ChatService(model, 10, Duration.ofMinutes(10))
                    .chat(ConversationStore.get().forUser("dev"), "build app", null).proposals().get(0).id();
            ChatService.confirm(ConversationStore.get().forUser("dev"), id);
            return id;
        }
    }

    private Page post(JenkinsRule.WebClient wc, String path) throws Exception {
        WebRequest req = new WebRequest(new URL(j.getURL(), path), HttpMethod.POST);
        wc.addCrumb(req);
        return wc.getPage(req);
    }

    @Test
    void administratorApprovesFromThePage() throws Exception {
        String id = waitingRequest();
        JenkinsRule.WebClient wc = client("admin");

        HtmlPage page = wc.goTo("manage/majordome-admin");
        assertEquals(200, page.getWebResponse().getStatusCode());
        String html = page.getWebResponse().getContentAsString();
        assertNotNull(page.getElementById("majordome-approvals"), html);
        assertTrue(html.contains("Approve and run"), html);
        assertNotNull(page.getElementById("majordome-chain-ok"));
        assertTrue(html.contains("approval_requested"), "the audit table lists the request");
        assertNotNull(page.getElementById("majordome-usage"), "dev used 2 model calls");

        HtmlPage after = (HtmlPage) post(wc, "manage/majordome-admin/approve?id=" + id);
        assertEquals(200, after.getWebResponse().getStatusCode());
        assertTrue(after.getElementById("majordome-notice").getTextContent().contains("approved and executed"));
        assertNotNull(after.getElementById("majordome-no-approvals"));
        j.waitUntilNoActivity();
        assertEquals(1, app.getBuilds().size());
    }

    @Test
    void theRequesterSeesNoButtonsForTheirOwnRequest() throws Exception {
        MajorDomeConfiguration.get().setToolPolicies(List.of(new ToolPolicy("trigger_build", ToolPolicy.Mode.FOUR_EYES)));
        String id;
        try (ACLContext ignored = ACL.as2(User.getById("admin", true).impersonate2())) {
            ScriptedProvider model = new ScriptedProvider().toolCall("trigger_build", "{\"job\":\"app\"}").text("ok");
            id = new ChatService(model, 10, Duration.ofMinutes(10))
                    .chat(ConversationStore.get().forUser("admin"), "build app", null).proposals().get(0).id();
            ChatService.confirm(ConversationStore.get().forUser("admin"), id);
        }
        JenkinsRule.WebClient wc = client("admin");
        String html = wc.goTo("manage/majordome-admin").getWebResponse().getContentAsString();
        assertFalse(html.contains("Approve and run"), html);

        HtmlPage after = (HtmlPage) post(wc, "manage/majordome-admin/approve?id=" + id);
        assertTrue(after.getElementById("majordome-notice").getTextContent().contains("Another administrator"));
        assertEquals(1, ApprovalStore.get().waiting().size());
    }

    @Test
    void readOnlyWithOneClickKeepsTheReadToolPolicies() throws Exception {
        MajorDomeConfiguration.get().setToolPolicies(List.of(new ToolPolicy("get_build_log", ToolPolicy.Mode.DISABLED)));
        JenkinsRule.WebClient wc = client("admin");
        assertEquals(200, post(wc, "manage/majordome-admin/changesMode?mode=READ_ONLY").getWebResponse().getStatusCode());
        assertTrue(io.jenkins.plugins.majordome.policy.ToolPolicies.isReadOnly());
        assertTrue(io.jenkins.plugins.majordome.policy.ToolPolicies.isDisabled("get_build_log"), "kept");
        assertFalse(io.jenkins.plugins.majordome.policy.ToolPolicies.isDisabled("list_jobs"));
        HtmlPage page = wc.goTo("manage/majordome-admin");
        assertTrue(page.getElementById("majordome-changes-mode").getTextContent().contains("Read only"));

        // In read-only mode the model is not even offered a tool that changes something.
        try (ACLContext ignored = ACL.as2(User.getById("dev", true).impersonate2())) {
            ScriptedProvider model = new ScriptedProvider().text("ok");
            new ChatService(model, 10, Duration.ofMinutes(10)).chat(ConversationStore.get().forUser("dev"), "hi", null);
            assertFalse(model.offeredTools().contains("trigger_build"), model.offeredTools().toString());
            assertTrue(model.offeredTools().contains("list_jobs"));
        }

        post(wc, "manage/majordome-admin/changesMode?mode=FOUR_EYES");
        assertEquals(ToolPolicy.Mode.FOUR_EYES, io.jenkins.plugins.majordome.policy.ToolPolicies.modeOf("trigger_build"));
        post(wc, "manage/majordome-admin/changesMode?mode=ENABLED");
        assertEquals(ToolPolicy.Mode.ENABLED, io.jenkins.plugins.majordome.policy.ToolPolicies.modeOf("trigger_build"));
        assertTrue(io.jenkins.plugins.majordome.policy.ToolPolicies.isDisabled("get_build_log"), "still kept");
        assertEquals(403, post(client("dev"), "manage/majordome-admin/changesMode?mode=ENABLED").getWebResponse().getStatusCode());
    }

    @Test
    void onlyAdministratorsOpenThePage() throws Exception {
        String id = waitingRequest();
        JenkinsRule.WebClient wc = client("dev");
        assertEquals(403, wc.goTo("manage/majordome-admin").getWebResponse().getStatusCode());
        assertEquals(403, post(wc, "manage/majordome-admin/approve?id=" + id).getWebResponse().getStatusCode());
        assertEquals(1, ApprovalStore.get().waiting().size());
    }

    @Test
    void showsATamperedAuditLog() throws Exception {
        waitingRequest();
        File file = AuditLog.get().getFile();
        String content = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        Files.writeString(file.toPath(), content.replaceFirst("\"dev\"", "\"someone\""), StandardCharsets.UTF_8);

        HtmlPage page = client("admin").goTo("manage/majordome-admin");
        assertNotNull(page.getElementById("majordome-chain-broken"));
        assertNull(page.getElementById("majordome-chain-ok"));
    }

    @Test
    void toolPoliciesSurviveTheConfigurationForm() throws Exception {
        MajorDomeConfiguration.get().setToolPolicies(List.of(
                new ToolPolicy("trigger_build", ToolPolicy.Mode.FOUR_EYES),
                new ToolPolicy("get_build_log", ToolPolicy.Mode.DISABLED)));
        JenkinsRule.WebClient wc = j.createWebClient().login("admin");
        j.submit(wc.goTo("configure").getFormByName("config"));
        assertEquals("[trigger_build=FOUR_EYES, get_build_log=DISABLED]",
                MajorDomeConfiguration.get().getToolPolicies().toString());

        MajorDomeConfiguration.get().setToolPolicies(List.of());
        j.submit(wc.goTo("configure").getFormByName("config"));
        assertTrue(MajorDomeConfiguration.get().getToolPolicies().isEmpty());
    }
}
