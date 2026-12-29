package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.FilePath;
import hudson.util.RemotingDiagnostics;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import io.jenkins.plugins.majordome.util.Redactor;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import jenkins.model.Jenkins;
import jenkins.security.ImpersonatingExecutorService;

/**
 * A Groovy script run as in the Script Console, which can do anything: off until an administrator switches
 * it on in the tool policies, for administrators only. The card shows the whole script with the risks the
 * plugin finds in it, and a warning when the conversation read text written by others. Short scripts, one
 * step at a time: the unit approved is the script. Audited in full with its output.
 */
@Extension
public class RunAdminScriptTool extends WriteTool {

    static final int MAX_SCRIPT = 2000;
    static final int MAX_OUTPUT = 4000;
    static final long TIMEOUT_SECONDS = 60;

    @Override
    public boolean isOffByDefault() {
        return true;
    }

    @Override
    public List<String> requestWords() {
        return List.of("script", "groovy", "console");
    }

    @Override
    public String getName() {
        return "run_admin_script";
    }

    @Override
    public String getDescription() {
        return "Run a short Groovy script as in the Script Console, with full access to Jenkins. Only when no"
                + " other tool can do it; one step at a time (first a script that reads, then one that changes).";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("script", "The Groovy script, at most " + MAX_SCRIPT + " characters", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.ADMINISTER);
    }

    private static String script(JsonNode args) throws ToolException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        String script = Args.requireString(args, "script").strip();
        if (script.isEmpty()) {
            throw new ToolException("The script is empty");
        }
        if (script.length() > MAX_SCRIPT) {
            throw new ToolException("Keep the script under " + MAX_SCRIPT + " characters: one step at a time");
        }
        List<String> errors = GroovySyntax.errors(script);
        if (!errors.isEmpty()) {
            throw new ToolException("The script does not compile: " + String.join("; ", errors));
        }
        return script;
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        String script = script(args);
        return "Run this script as administrator, with full access to Jenkins.\n" + ScriptRisks.summary(script)
                + "\n" + script;
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        String script = script(args);
        // The Script Console has no time limit; here the answer comes back after a minute at most, and the
        // script keeps running if it needs more.
        ExecutorService executor = new ImpersonatingExecutorService(Executors.newSingleThreadExecutor(),
                Jenkins.getAuthentication2());
        try {
            Future<String> run = executor.submit(() -> RemotingDiagnostics.executeGroovy(script, FilePath.localChannel));
            String output = run.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            String text = Redactor.redact(output == null ? "" : output.strip());
            if (text.isEmpty()) {
                return "The script ran and printed nothing.";
            }
            return text.length() > MAX_OUTPUT ? text.substring(0, MAX_OUTPUT) + "\n… (output cut)" : text;
        } catch (TimeoutException e) {
            return "The script is still running after " + TIMEOUT_SECONDS + " s; its output is not shown.";
        } catch (ExecutionException e) {
            throw new ToolException("The script failed: " + e.getCause());
        } finally {
            executor.shutdown();
        }
    }
}
