package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.tasks.Shell;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class FindJobsUsingToolTest {

    private static JsonNode find(String user, String text) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return Json.parse(new FindJobsUsingTool().execute(Json.object().put("text", text)));
        }
    }

    @Test
    void findsTheJobsWhoseConfigurationMentionsATextAmongThoseTheUserMayRead(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        FreeStyleProject deploy = j.createFreeStyleProject("deploy");
        deploy.getBuildersList().add(new Shell("docker login -u ci --password-stdin < registry-token # token=abc123secret"));
        FreeStyleProject other = j.createFreeStyleProject("other");
        other.getBuildersList().add(new Shell("echo nothing to see"));
        FreeStyleProject hidden = j.createFreeStyleProject("hidden");
        hidden.getBuildersList().add(new Shell("docker login again"));
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ).everywhere().to("admin", "dev")
                .grant(Item.READ, Item.EXTENDED_READ).onItems(deploy, other).to("admin", "dev")
                .grant(Item.READ).onItems(hidden).to("dev")
                .grant(Item.READ, Item.EXTENDED_READ).onItems(hidden).to("admin"));

        JsonNode dev = find("dev", "Docker Login");
        assertEquals(2, dev.path("jobsSearched").asInt(), "hidden's configuration is not readable by dev");
        assertEquals(1, dev.path("matching").asInt());
        assertEquals("deploy", dev.path("jobs").path(0).path("job").asText());
        String line = dev.path("jobs").path(0).path("line").asText();
        assertTrue(line.contains("docker login"), line);
        assertFalse(line.contains("abc123secret"), "secrets in the line are redacted");

        assertEquals(2, find("admin", "docker login").path("matching").asInt());
        assertEquals(0, find("dev", "kubernetes").path("matching").asInt());
        assertThrows(ToolException.class, () -> find("dev", "ab"));
    }
}
