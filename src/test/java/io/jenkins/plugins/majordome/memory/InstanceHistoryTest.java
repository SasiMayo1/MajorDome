package io.jenkins.plugins.majordome.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.Result;
import hudson.model.User;
import hudson.model.listeners.ItemListener;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.tools.builtin.DiagnoseBuildTool;
import io.jenkins.plugins.majordome.tools.builtin.GetInstanceHistoryTool;
import io.jenkins.plugins.majordome.util.Json;
import java.util.List;
import java.util.Map;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class InstanceHistoryTest {

    private static String as(String user, String tool, String args) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return "history".equals(tool)
                    ? new GetInstanceHistoryTool().execute(Json.parse(args))
                    : new DiagnoseBuildTool().execute(Json.parse(args));
        }
    }

    @Test
    void changesAreRecordedAndShownToWhoMaySeeThem(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        FreeStyleProject app = j.createFreeStyleProject("app");
        FreeStyleProject secret = j.createFreeStyleProject("secret");
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ).everywhere().to("dev")
                .grant(Item.READ).onItems(app).to("dev"));
        try (ACLContext ignored = ACL.as2(User.getById("alice", true).impersonate2())) {
            ItemListener.fireOnUpdated(app);
        }
        ItemListener.fireOnUpdated(secret);
        j.createSlave("linux-1", null, null);
        j.jenkins.save();

        String admin = as("admin", "history", "{}");
        assertTrue(admin.contains("job app: configuration changed (by alice)"), admin);
        assertTrue(admin.contains("job secret: configuration changed"), admin);
        assertTrue(admin.contains("node linux-1: created"), admin);
        assertTrue(admin.contains("settings Jenkins: global configuration saved"), admin);

        String dev = as("dev", "history", "{}");
        assertTrue(dev.contains("job app: configuration changed"), dev);
        assertFalse(dev.contains("secret"), "a job dev may not read: " + dev);
        assertFalse(dev.contains("linux-1"), "the instance's configuration is for who may read it: " + dev);
    }

    /** "It fails since the configuration changed": the change between the last success and the failure. */
    @Test
    void aDiagnosisNamesTheChangesSinceTheLastSuccess(JenkinsRule j) throws Exception {
        FreeStyleProject app = j.createFreeStyleProject("app");
        FreeStyleProject other = j.createFreeStyleProject("other");
        app.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) {
                return build.getNumber() == 1;
            }
        });
        j.buildAndAssertSuccess(app);
        Thread.sleep(5);
        ItemListener.fireOnUpdated(app);
        ItemListener.fireOnUpdated(other);
        Thread.sleep(5);
        j.buildAndAssertStatus(Result.FAILURE, app);

        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy().grant(Jenkins.ADMINISTER).everywhere().to("admin"));
        JsonNode changes = Json.parse(as("admin", "diagnose", "{\"job\":\"app\"}")).path("otherChangesSinceLastSuccess");
        assertTrue(changes.toString().contains("job app: configuration changed"), changes.toString());
        assertFalse(changes.toString().contains("job other"), "another job's change does not concern this build");
    }

    @Test
    void pluginVersionsAreComparedAtStart() {
        List<String[]> changes = InstanceHistory.pluginChanges(
                Map.of("git", "5.0", "junit", "1.2", "old", "1.0"), Map.of("git", "5.1", "junit", "1.2", "new", "2.0"));
        List<String> lines = changes.stream().map(c -> c[0] + " " + c[1]).sorted().toList();
        assertEquals(List.of("git 5.0 → 5.1", "new installed 2.0", "old removed"), lines);
    }
}
