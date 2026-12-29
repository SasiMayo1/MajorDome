package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.PasswordParameterDefinition;
import hudson.model.PasswordParameterValue;
import hudson.model.StringParameterDefinition;
import hudson.model.StringParameterValue;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.Secret;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class RebuildBuildToolTest {

    private JenkinsRule j;
    private FreeStyleProject app;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.BUILD).everywhere().to("dev")
                .grant(Jenkins.READ, Item.READ).everywhere().to("viewer"));
        app = j.createFreeStyleProject("app");
        app.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("BRANCH", "main"),
                new PasswordParameterDefinition("TOKEN", Secret.fromString("default-token"), ""),
                new StringParameterDefinition("OLD", "o")));
        j.assertBuildStatusSuccess(app.scheduleBuild2(0, new ParametersAction(
                new StringParameterValue("BRANCH", "feature-x"),
                new PasswordParameterValue("TOKEN", "supersecret-123"),
                new StringParameterValue("OLD", "old-value"))));

        // The job changed since build #1: OLD is gone, NEW is new.
        app.removeProperty(ParametersDefinitionProperty.class);
        app.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("BRANCH", "main"),
                new PasswordParameterDefinition("TOKEN", Secret.fromString("default-token"), ""),
                new StringParameterDefinition("NEW", "n")));
    }

    private static String as(String user, ThrowingCall call) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return call.run();
        }
    }

    private interface ThrowingCall {
        String run() throws Exception;
    }

    @Test
    void previewShowsWhatIsCopiedAndWhatIsNot() throws Exception {
        String preview = as("dev", () -> new RebuildBuildTool().preview(Json.parse("{\"job\":\"app\"}")));
        assertTrue(preview.contains("like build #1"), preview);
        assertTrue(preview.contains("BRANCH = feature-x"), preview);
        assertTrue(preview.contains("TOKEN = (default: the earlier value is secret and is not copied, hidden)"), preview);
        assertTrue(preview.contains("NEW = (default) n"), preview);
        assertTrue(preview.contains("no longer defines them: OLD"), preview);
        assertFalse(preview.contains("supersecret-123"), preview);
        assertFalse(preview.contains("default-token"), preview);
    }

    @Test
    void performRunsANewBuildWithTheSameValues() throws Exception {
        String result = as("dev", () -> new RebuildBuildTool().perform(Json.parse("{\"job\":\"app\",\"number\":1}")));
        assertTrue(result.contains("scheduled"), result);
        j.waitUntilNoActivity();

        FreeStyleBuild second = app.getBuildByNumber(2);
        ParametersAction params = second.getAction(ParametersAction.class);
        assertEquals("feature-x", params.getParameter("BRANCH").getValue());
        assertEquals("n", params.getParameter("NEW").getValue());
        assertEquals("default-token", ((Secret) params.getParameter("TOKEN").getValue()).getPlainText(),
                "the secret of build #1 is not copied");
        assertNull(params.getParameter("OLD"));
    }

    @Test
    void needsBuildPermission() {
        assertThrows(Exception.class,
                () -> as("viewer", () -> new RebuildBuildTool().preview(Json.parse("{\"job\":\"app\"}"))));
    }

    @Test
    void unknownBuildIsReported() {
        ToolException e = assertThrows(ToolException.class,
                () -> as("dev", () -> new RebuildBuildTool().preview(Json.parse("{\"job\":\"app\",\"number\":9}"))));
        assertTrue(e.getMessage().contains("#9"), e.getMessage());
    }
}
