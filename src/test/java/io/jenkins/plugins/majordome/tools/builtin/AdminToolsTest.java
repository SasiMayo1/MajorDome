package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.PasswordParameterDefinition;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.Secret;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** The administration tools: system log, credentials, security warnings, quiet down, plugin updates, config.xml. */
@WithJenkins
class AdminToolsTest {

    private static final Logger SOME_PLUGIN = Logger.getLogger("org.example.SomePlugin");

    private JenkinsRule j;
    private FreeStyleProject app;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ, Item.READ, Item.EXTENDED_READ).everywhere().to("dev"));
        app = j.createFreeStyleProject("app");
        app.setDescription("Builds the app");
        app.addProperty(new ParametersDefinitionProperty(
                new PasswordParameterDefinition("TOKEN", Secret.fromString("default-token-123"), "")));
    }

    private static String as(String user, ThrowingCall call) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return call.run();
        }
    }

    private interface ThrowingCall {
        String run() throws Exception;
    }

    private static boolean availableTo(String user, io.jenkins.plugins.majordome.tools.AgentTool tool) throws Exception {
        return Boolean.parseBoolean(as(user, () -> String.valueOf(tool.isAvailable())));
    }

    @Test
    void theSystemLogShowsWarningsNewestFirstWithoutSecrets() throws Exception {
        // In a real Jenkins WebAppMain installs this buffer on the root logger; the test harness does not.
        hudson.util.RingBufferLogHandler buffer = new hudson.util.RingBufferLogHandler(256);
        SOME_PLUGIN.addHandler(buffer);
        java.util.List<java.util.logging.LogRecord> before = Jenkins.logRecords;
        Jenkins.logRecords = buffer.getView();
        try {
            systemLog();
        } finally {
            Jenkins.logRecords = before;
            SOME_PLUGIN.removeHandler(buffer);
        }
    }

    private void systemLog() throws Exception {
        SOME_PLUGIN.info("all is fine");
        SOME_PLUGIN.log(Level.WARNING, "Failed to connect with password=hunter2", new java.io.IOException("refused"));
        SOME_PLUGIN.warning("Disk almost full");
        GetSystemLogTool tool = new GetSystemLogTool();

        JsonNode out = Json.parse(as("admin", () -> tool.execute(Json.parse("{\"contains\":\"SomePlugin\"}"))));
        assertEquals(2, out.path("records").size(), out.toString());
        assertEquals("Disk almost full", out.path("records").get(0).path("message").asText());
        JsonNode failed = out.path("records").get(1);
        assertEquals("Failed to connect with password=[REDACTED]", failed.path("message").asText());
        assertTrue(failed.path("exception").asText().startsWith("java.io.IOException: refused"), failed.toString());

        JsonNode all = Json.parse(as("admin", () -> tool.execute(Json.parse("{\"contains\":\"somePlugin\",\"level\":\"INFO\",\"max\":1}"))));
        assertEquals(1, all.path("records").size());
        assertEquals(3, all.path("matching").asInt());
        assertThrows(ToolException.class, () -> as("admin", () -> tool.execute(Json.parse("{\"level\":\"LOUD\"}"))));
        assertFalse(availableTo("dev", tool));
    }

    @Test
    void credentialsAreListedWithoutWhatTheyHold() throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, "github-bot", "Token of the GitHub bot", "bot", "s3cr3t-value"));
        SystemCredentialsProvider.getInstance().save();
        ListCredentialsTool tool = new ListCredentialsTool();

        String out = as("admin", () -> tool.execute(Json.parse("{}")));
        JsonNode c = Json.parse(out).path("credentials").get(0);
        assertEquals("github-bot", c.path("id").asText());
        assertEquals("bot", c.path("username").asText());
        assertEquals("GLOBAL", c.path("scope").asText());
        assertEquals("global", c.path("domain").asText());
        assertFalse(out.contains("s3cr3t"), out);
        assertEquals(0, Json.parse(as("admin", () -> tool.execute(Json.parse("{\"contains\":\"gitlab\"}"))))
                .path("credentials").size());
        assertThrows(ToolException.class, () -> as("admin", () -> tool.execute(Json.parse("{\"folder\":\"nope\"}"))));
        assertFalse(availableTo("dev", tool));
    }

    @Test
    void pluginsComeWithTheSecurityWarningsThatApply() throws Exception {
        JsonNode out = Json.parse(as("admin", () -> new ListPluginsTool().execute(Json.parse("{}"))));
        assertTrue(out.path("securityWarnings").isArray(), out.toString());
        assertTrue(out.path("plugins").size() > 0);
        assertEquals(0, Json.parse(as("admin", () -> new ListPluginsTool().execute(Json.parse("{\"onlyWithWarnings\":true}"))))
                .path("plugins").size(), "no update site data in tests");
    }

    @Test
    void aWarningAppliesToTheVersionsItsPatternsMatch() {
        net.sf.json.JSONObject w = net.sf.json.JSONObject.fromObject(
                "{\"versions\":[{\"pattern\":\"1[.][0-4](|[.-].*)\"},{\"pattern\":\"(\"}]}");
        assertTrue(SecurityWarnings.matches(w, "1.3"));
        assertTrue(SecurityWarnings.matches(w, "1.4.2"));
        assertFalse(SecurityWarnings.matches(w, "1.5"));
        assertFalse(SecurityWarnings.matches(net.sf.json.JSONObject.fromObject("{}"), "1.3"));
    }

    @Test
    void quietDownIsProposedThenCancelled() throws Exception {
        QuietDownTool tool = new QuietDownTool();
        assertTrue(tool.isAskedIn("metti jenkins in manutenzione"));
        assertTrue(tool.isAskedIn("prepare for shutdown"));
        assertFalse(tool.isAskedIn("perché fallisce la build?"));
        assertTrue(as("admin", () -> tool.preview(Json.parse("{\"quiet\":true,\"reason\":\"upgrade\"}")))
                .startsWith("Prepare Jenkins for shutdown: no new builds start"));
        assertFalse(j.jenkins.isQuietingDown(), "a preview changes nothing");

        as("admin", () -> tool.perform(Json.parse("{\"quiet\":true,\"reason\":\"upgrade\"}")));
        assertTrue(j.jenkins.isQuietingDown());
        assertThrows(ToolException.class, () -> as("admin", () -> tool.preview(Json.parse("{\"quiet\":true}"))));

        as("admin", () -> tool.perform(Json.parse("{\"quiet\":false}")));
        assertFalse(j.jenkins.isQuietingDown());
        // A 3B calls it with no arguments when asked to prepare for maintenance.
        assertTrue(as("admin", () -> tool.preview(Json.object())).startsWith("Prepare Jenkins for shutdown"));
        assertFalse(availableTo("dev", tool));
    }

    @Test
    void aPluginWithoutAnUpdateIsNotUpdated() throws Exception {
        UpdatePluginTool tool = new UpdatePluginTool();
        ToolException missing = assertThrows(ToolException.class,
                () -> as("admin", () -> tool.preview(Json.parse("{\"plugin\":\"no-such-plugin\"}"))));
        assertTrue(missing.getMessage().contains("is not installed"));
        ToolException current = assertThrows(ToolException.class,
                () -> as("admin", () -> tool.preview(Json.parse("{\"plugin\":\"credentials\"}"))));
        assertTrue(current.getMessage().contains("has no update available"), current.getMessage());
        assertFalse(availableTo("dev", tool));
    }

    @Test
    void theJobConfigIsReadWithoutSecretsAndChangedAsAProposalWithADiff() throws Exception {
        String config = Json.parse(as("dev", () -> new GetJobConfigTool().execute(Json.parse("{\"job\":\"app\"}"))))
                .path("config").asText();
        assertTrue(config.contains("<description>Builds the app</description>"), config);
        assertTrue(config.contains("{REDACTED SECRET}"), "the encrypted default of TOKEN: " + config);
        assertFalse(config.contains("default-token-123"));

        UpdateJobConfigTool tool = new UpdateJobConfigTool();
        String args = "{\"job\":\"app\",\"find\":\"<description>Builds the app</description>\","
                + "\"replace\":\"<description>Builds and tests the app</description>\"}";
        var denied = assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> as("dev", () -> tool.preview(Json.parse(args))));
        assertTrue(denied.getMessage().contains("Job/Configure") || denied.getMessage().contains("permission"),
                denied.getMessage());

        String preview = as("admin", () -> tool.preview(Json.parse(args)));
        assertTrue(preview.startsWith("Change the configuration of 'app':\n"), preview);
        assertTrue(preview.contains("\n- <description>Builds the app</description>\n+ <description>Builds and tests the app</description>"), preview);
        assertEquals("Builds the app", app.getDescription(), "a preview changes nothing");

        as("admin", () -> tool.perform(Json.parse(args)));
        assertEquals("Builds and tests the app", j.jenkins.getItemByFullName("app", FreeStyleProject.class).getDescription());

        assertThrows(ToolException.class, () -> as("admin", () -> tool.preview(Json.parse(args))), "the old text is gone");
        assertThrows(ToolException.class, () -> as("admin", () -> tool.preview(Json.parse(
                "{\"job\":\"app\",\"find\":\"{REDACTED SECRET}\",\"replace\":\"x\"}"))));
        assertThrows(ToolException.class, () -> as("admin", () -> tool.preview(Json.parse(
                "{\"job\":\"app\",\"find\":\"<\",\"replace\":\"x\"}"))), "appears more than once");
        ToolException broken = assertThrows(ToolException.class, () -> as("admin", () -> tool.perform(Json.parse(
                "{\"job\":\"app\",\"find\":\"<description>\",\"replace\":\"<description><oops>\"}"))));
        assertTrue(broken.getMessage().contains("nothing changed"), broken.getMessage());
        assertEquals("Builds and tests the app", j.jenkins.getItemByFullName("app", FreeStyleProject.class).getDescription());
    }

    @Test
    void theDiffShowsOnlyTheChangedLinesWithSomeContext() {
        String before = "a\nb\nc\nd\ne\nf";
        String after = "a\nb\nc\nX\nY\ne\nf";
        assertEquals("  b\n  c\n- d\n+ X\n+ Y\n  e\n  f", UpdateJobConfigTool.diff(before, after));
    }
}
