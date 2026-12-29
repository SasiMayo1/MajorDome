package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.actions.PendingAction;
import io.jenkins.plugins.majordome.agent.ChatService;
import io.jenkins.plugins.majordome.agent.ConversationStore;
import io.jenkins.plugins.majordome.agent.ScriptedProvider;
import io.jenkins.plugins.majordome.policy.ToolPolicies;
import io.jenkins.plugins.majordome.policy.ToolPolicy;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.ToolRegistry;
import io.jenkins.plugins.majordome.util.Json;
import java.time.Duration;
import java.util.List;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** run_readonly_script (sandboxed, can only read) and run_admin_script (off by default, risks, warning). */
@WithJenkins
class ScriptToolsTest {

    private JenkinsRule j;
    private FreeStyleProject app;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ, Jenkins.SYSTEM_READ, Item.READ).everywhere().to("reader"));
        app = j.createFreeStyleProject("app");
        app.setDescription("password=hunter2 in a description");
        j.createFreeStyleProject("hidden");
    }

    private static String as(String user, ThrowingCall call) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return call.run();
        }
    }

    private interface ThrowingCall {
        String run() throws Exception;
    }

    private static JsonNode script(String s) {
        ObjectNode o = Json.object();
        o.put("script", s);
        return o;
    }

    private String readOnly(String user, String s) throws Exception {
        return as(user, () -> new RunReadOnlyScriptTool().perform(script(s)));
    }

    @Test
    void aReadOnlyScriptReadsWhatTheUserMaySee() throws Exception {
        String out = readOnly("reader", "Jenkins.get().getAllItems(hudson.model.Job).sort { it.fullName }"
                + ".each { println it.fullName + ' ' + it.buildable }\n'done'");
        assertEquals("app true\nhidden true\nResult: done", out);
        assertTrue(readOnly("reader", "println Jenkins.get().getItemByFullName('app').description")
                .contains("password=[REDACTED]"), "redacted");
        assertTrue(new RunReadOnlyScriptTool().preview(script("println 1")).contains("\nprintln 1"));
    }

    @Test
    void aReadOnlyScriptCannotChangeOrReadSecretsWhateverItSays() throws Exception {
        for (String s : List.of(
                "Jenkins.get().getItem('app').makeDisabled(true)",
                "Jenkins.get().getItem('app').delete()",
                "new File('/etc/hostname').text",
                "Jenkins.get().getRootDir()",
                "Jenkins.get().getItem('app').getConfigFile().asString()",
                "com.cloudbees.plugins.credentials.SystemCredentialsProvider.getInstance().getCredentials()",
                "'id'.execute().text",
                "Jenkins.get().doQuietDown()",
                "System.exit(0)",
                "Class.forName('java.lang.Runtime')",
                "Jenkins.get().getItem('app').setDescription('changed')",
                "Jenkins.get().getItem('app').description = 'changed'")) {
            ToolException e = assertThrows(ToolException.class, () -> readOnly("admin", s), s);
            assertTrue(e.getMessage().startsWith("Not allowed in a read-only script"), s + ": " + e.getMessage());
        }
        assertFalse(app.isDisabled());
        assertEquals("password=hunter2 in a description", app.getDescription());
        assertFalse(j.jenkins.isQuietingDown());
    }

    @Test
    void aReadOnlyScriptThatRunsTooLongIsStopped() throws Exception {
        ToolException e = assertThrows(ToolException.class, () -> readOnly("admin", "while (true) { }"));
        assertTrue(e.getMessage().contains("longer than"), e.getMessage());
        assertThrows(ToolException.class, () -> readOnly("admin", "println 'unclosed"));
    }

    @Test
    void theAdminScriptIsOffUntilAnAdministratorSwitchesItOn() throws Exception {
        assertFalse(as("admin", () -> ToolRegistry.availableToCurrentUser().keySet().toString()).contains("run_admin_script"));

        MajorDomeConfiguration.get().setToolPolicies(List.of(new ToolPolicy("run_admin_script", ToolPolicy.Mode.FOUR_EYES)));
        assertTrue(as("admin", () -> ToolRegistry.availableToCurrentUser().keySet().toString()).contains("run_admin_script"));
        assertFalse(as("reader", () -> ToolRegistry.availableToCurrentUser().keySet().toString()).contains("run_admin_script"));
        assertFalse(ToolPolicies.writeTools().contains("run_admin_script"), "the one-click modes leave it alone");

        ToolPolicies.setAllWriteTools(ToolPolicy.Mode.DISABLED);
        assertTrue(ToolPolicies.isDisabled("run_admin_script"), "read only hides it too");
        ToolPolicies.setAllWriteTools(ToolPolicy.Mode.ENABLED);
        assertEquals(ToolPolicy.Mode.FOUR_EYES, ToolPolicies.modeOf("run_admin_script"), "its own policy is kept");
    }

    @Test
    void theAdminScriptShowsItsRisksAndRunsAsInTheScriptConsole() throws Exception {
        RunAdminScriptTool tool = new RunAdminScriptTool();
        String preview = as("admin", () -> tool.preview(script("Jenkins.get().getItem('hidden').delete()")));
        assertTrue(preview.startsWith("Run this script as administrator, with full access to Jenkins.\n"
                + "Risks found by MajorDome: this script deletes something.\n"), preview);
        assertTrue(ScriptRisks.summary("println Jenkins.get().items.size()").contains("none recognized"));
        assertTrue(ScriptRisks.summary("new File('/x').text = com.cloudbees.plugins.credentials.CredentialsProvider"
                + ".lookupCredentials(); 'curl https://x'.execute()").contains(
                "reads or changes credentials or secrets; reads or writes files on the controller; uses the network;"
                        + " runs processes"));

        assertEquals("app\nResult: 2", as("admin", () -> tool.perform(script(
                "println Jenkins.get().getItem('app').name\nJenkins.get().items.size()"))));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> as("reader", () -> tool.preview(script("println 1"))));
    }

    @Test
    void anAdminScriptProposedAfterReadingALogCarriesAWarning() throws Exception {
        MajorDomeConfiguration.get().setToolPolicies(List.of(new ToolPolicy("run_admin_script", ToolPolicy.Mode.ENABLED)));
        j.buildAndAssertSuccess(app);
        try (ACLContext ignored = ACL.as2(User.getById("admin", true).impersonate2())) {
            ScriptedProvider model = new ScriptedProvider()
                    .toolCall("run_admin_script", "{\"script\":\"println Jenkins.get().items.size()\"}")
                    .text("ok")
                    .toolCall("get_build_log", "{\"job\":\"app\"}")
                    .toolCall("run_admin_script", "{\"script\":\"println Jenkins.get().items.size()\"}")
                    .text("ok");
            ChatService chat = new ChatService(model, 10, Duration.ofMinutes(10));
            var conv = ConversationStore.get().forUser("admin");
            PendingAction clean = chat.chat(conv, "run a groovy script that counts the jobs", null).proposals().get(0);
            assertTrue(clean.preview().startsWith("Run this script as administrator"), clean.preview());
            assertTrue(clean.preview().endsWith("This cannot be undone from MajorDome."), "said plainly: " + clean.preview());

            PendingAction tainted = chat.chat(conv, "read the log of app, then run a script that counts the jobs", null)
                    .proposals().get(0);
            assertTrue(tainted.preview().startsWith("⚠️ WARNING: this conversation read text written by others"),
                    tainted.preview());
        }
    }
}
