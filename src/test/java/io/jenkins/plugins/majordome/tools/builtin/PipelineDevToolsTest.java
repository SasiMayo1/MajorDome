package io.jenkins.plugins.majordome.tools.builtin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.cps.replay.ReplayAction;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** validate_jenkinsfile, update_pipeline_script and replay_build. */
@WithJenkins
class PipelineDevToolsTest {

    static final String SCRIPT = "pipeline {\n  agent any\n  stages {\n    stage('Build') {\n"
            + "      steps {\n        echo 'building <app> & co'\n      }\n    }\n  }\n}\n";

    private JenkinsRule j;
    private WorkflowJob app;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, Item.READ, Item.EXTENDED_READ, Item.CONFIGURE, Item.BUILD, ReplayAction.REPLAY)
                .everywhere().to("dev")
                .grant(Jenkins.READ, Item.READ).everywhere().to("viewer"));
        app = j.createProject(WorkflowJob.class, "app");
        app.setDefinition(new CpsFlowDefinition(SCRIPT, true));
    }

    private static String as(String user, ThrowingCall call) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return call.run();
        }
    }

    private interface ThrowingCall {
        String run() throws Exception;
    }

    private static JsonNode args(String job, String find, String replace) {
        ObjectNode o = Json.object();
        o.put("job", job);
        o.put("find", find);
        o.put("replace", replace);
        return o;
    }

    private static JsonNode script(String s) {
        ObjectNode o = Json.object();
        o.put("script", s);
        return o;
    }

    @Test
    void jenkinsfilesAreCheckedWithoutRunningThem() throws Exception {
        ValidateJenkinsfileTool tool = new ValidateJenkinsfileTool();
        JsonNode ok = Json.parse(as("viewer", () -> tool.execute(script(SCRIPT))));
        assertTrue(ok.path("valid").asBoolean(), ok.toString());
        assertEquals("declarative", ok.path("kind").asText());

        JsonNode noAgent = Json.parse(as("viewer", () -> tool.execute(script(SCRIPT.replace("  agent any\n", "")))));
        assertFalse(noAgent.path("valid").asBoolean());
        assertTrue(noAgent.path("errors").toString().contains("agent"), noAgent.toString());

        JsonNode unknownSection = Json.parse(as("viewer", () -> tool.execute(script(SCRIPT.replace("steps {", "stepz {")))));
        assertFalse(unknownSection.path("valid").asBoolean(), unknownSection.toString());

        JsonNode scripted = Json.parse(as("viewer", () -> tool.execute(script("node { echo 'hi' }"))));
        assertTrue(scripted.path("valid").asBoolean(), scripted.toString());
        assertEquals("scripted", scripted.path("kind").asText());
        JsonNode broken = Json.parse(as("viewer", () -> tool.execute(script("node { echo 'hi' "))));
        assertFalse(broken.path("valid").asBoolean(), broken.toString());

        // Parsing alone runs nothing.
        JsonNode sneaky = Json.parse(as("viewer", () -> tool.execute(script(
                "@groovy.transform.ASTTest(value={ System.setProperty('majordome.ran', 'yes') }) def x\nnode {}"))));
        assertEquals("scripted", sneaky.path("kind").asText());
        assertEquals(null, System.getProperty("majordome.ran"));
    }

    @Test
    void thePipelineScriptIsChangedAsAProposalWithADiff() throws Exception {
        JsonNode config = Json.parse(as("dev", () -> new GetJobConfigTool().execute(Json.parse("{\"job\":\"app\"}"))));
        assertEquals(SCRIPT, config.path("pipelineScript").asText(), "unescaped, as written");

        UpdatePipelineScriptTool tool = new UpdatePipelineScriptTool();
        JsonNode change = args("app", "echo 'building <app> & co'", "echo 'building <app> & co'\n        sh 'make'");
        String preview = as("dev", () -> tool.preview(change));
        assertTrue(preview.startsWith("Change the Pipeline script of 'app':\n"), preview);
        assertTrue(preview.contains("\n  echo 'building <app> & co'\n+ sh 'make'\n  }"), preview);
        assertEquals(SCRIPT, ((CpsFlowDefinition) app.getDefinition()).getScript(), "a preview changes nothing");

        // A guessed 'find': the error shows the script, so the model can call again in the same turn.
        ToolException guessed = assertThrows(ToolException.class,
                () -> as("dev", () -> tool.preview(args("app", "BUILD_CMD = 'make'", "BUILD_CMD = 'gradle'"))));
        assertTrue(guessed.getMessage().contains("This is the text now:\n" + SCRIPT), guessed.getMessage());
        String longText = "x\n".repeat(2_000) + "registry = 'r.example:5000'\n" + "y\n".repeat(2_000);
        String nearby = ScriptEdit.nearby(longText, "REGISTRY_PORT = 5000");
        assertEquals("Its lines that look related:\nregistry = 'r.example:5000'\n", nearby);

        // A guessed 'find' that changes one number or word which is in the text: changed there, shown in the diff.
        String registry = "echo 'push to r.example:5000'\nerror 'refused: r.example:5000'\n";
        assertEquals(registry.replace("5000", "5001"),
                ScriptEdit.changedWord(registry, "env.REGISTRY_PORT = 5000;", "env.REGISTRY_PORT = 5001;"));
        assertNull(ScriptEdit.changedWord(registry, "port 50", "port 51"), "50 is not a word of the text");
        assertNull(ScriptEdit.changedWord("<a>true</a><b>true</b>", "x = true", "x = false"), "too common");
        assertNull(ScriptEdit.changedWord(registry, "pipeline.*registryPort.*", "pipeline.registryPort=5001"));
        assertNull(ScriptEdit.changedWord(registry, "port 5000", "port "), "not a deletion");

        // "What does app run?" asked with get_job: the script, for those who may read the configuration.
        String job = as("dev", () -> new GetJobTool().execute(Json.parse("{\"job\":\"app\"}")));
        assertEquals(SCRIPT, Json.parse(job).path("pipelineScript").asText());
        String forViewer = as("viewer", () -> new GetJobTool().execute(Json.parse("{\"job\":\"app\"}")));
        assertFalse(Json.parse(forViewer).has("pipelineScript"), forViewer);

        ToolException invalid = assertThrows(ToolException.class,
                () -> as("dev", () -> tool.preview(args("app", "  agent any\n", ""))));
        assertTrue(invalid.getMessage().startsWith("The changed script is not valid"), invalid.getMessage());
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> as("viewer", () -> tool.preview(change)));

        as("dev", () -> tool.perform(change));
        CpsFlowDefinition after = (CpsFlowDefinition) app.getDefinition();
        assertTrue(after.getScript().contains("sh 'make'"));
        assertTrue(after.isSandbox(), "still in the sandbox");
    }

    @Test
    void aBuildIsReplayedWithAChangeAndTheJobStaysTheSame() throws Exception {
        WorkflowRun first = j.buildAndAssertSuccess(app);
        ReplayBuildTool tool = new ReplayBuildTool();
        JsonNode change = args("app", "echo 'building <app> & co'", "echo 'replayed with a fix'");
        String preview = as("dev", () -> tool.preview(change));
        assertTrue(preview.startsWith("Replay app #1 with this change (the job does not change):\n"), preview);
        assertTrue(preview.contains("+ echo 'replayed with a fix'"), preview);

        as("dev", () -> tool.perform(change));
        j.waitUntilNoActivity();
        WorkflowRun second = app.getBuildByNumber(2);
        j.assertBuildStatusSuccess(second);
        j.assertLogContains("replayed with a fix", second);
        assertEquals(SCRIPT, ((CpsFlowDefinition) app.getDefinition()).getScript(), "the job did not change");
        j.assertLogContains("building <app> & co", first);

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> as("viewer", () -> tool.preview(change)));
    }
}
