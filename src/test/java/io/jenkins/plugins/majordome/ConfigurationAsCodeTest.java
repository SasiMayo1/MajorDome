package io.jenkins.plugins.majordome;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jenkins.plugins.casc.ConfigurationAsCode;
import io.jenkins.plugins.majordome.llm.AnthropicProvider;
import io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider;
import io.jenkins.plugins.majordome.policy.ToolPolicies;
import io.jenkins.plugins.majordome.policy.ToolPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** The JCasC examples of docs/CONFIGURATION.md, loaded as they are written there. */
@WithJenkins
class ConfigurationAsCodeTest {

    @TempDir
    Path tmp;

    static List<String> examples() throws Exception {
        String doc = Files.readString(Path.of("docs", "CONFIGURATION.md"), StandardCharsets.UTF_8);
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("```yaml\\n(.*?)```", Pattern.DOTALL).matcher(doc);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private void load(String yaml) throws Exception {
        Path file = tmp.resolve("jenkins-" + System.nanoTime() + ".yaml");
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        ConfigurationAsCode.get().configure(file.toString());
    }

    @Test
    void theExamplesOfTheGuideLoad(JenkinsRule j) throws Exception {
        List<String> examples = examples();
        assertEquals(2, examples.size());

        load(examples.get(0));
        MajorDomeConfiguration c = MajorDomeConfiguration.get();
        OpenAiCompatibleProvider local = (OpenAiCompatibleProvider) c.getProvider();
        assertEquals("http://127.0.0.1:11434/v1", local.getBaseUrl());
        assertEquals("qwen2.5:3b-majordome", local.getModel());
        assertEquals(300, local.getTimeoutSeconds());
        assertEquals("granite-embedding:278m", c.getEmbeddingModel());
        assertTrue(ToolPolicies.isDisabled("trigger_build"));
        assertFalse(ToolPolicies.isDisabled("get_build_log"));

        System.setProperty("ANTHROPIC_API_KEY", "sk-ant-test");
        try {
            load(examples.get(1));
        } finally {
            System.clearProperty("ANTHROPIC_API_KEY");
        }
        AnthropicProvider cloud = (AnthropicProvider) c.getProvider();
        assertEquals("anthropic-api-key", cloud.getCredentialsId());
        assertEquals("claude-sonnet-5-5", cloud.getModel());
        assertEquals(2_000_000, c.getMonthlyTokenBudget());
        assertEquals(ToolPolicy.Mode.FOUR_EYES, ToolPolicies.modeOf("create_job"));
        assertTrue(ToolPolicies.isDisabled("run_admin_script"), "off until listed");
        assertFalse(ToolPolicies.isDisabled("trigger_build"), "the policies of the first example are replaced");
    }
}
