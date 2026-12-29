package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import groovy.lang.Binding;
import groovy.lang.GroovyShell;
import groovy.transform.TimedInterrupt;
import hudson.Extension;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import io.jenkins.plugins.majordome.util.Redactor;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import jenkins.model.Jenkins;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.customizers.ASTTransformationCustomizer;
import org.jenkinsci.plugins.scriptsecurity.sandbox.RejectedAccessException;
import org.jenkinsci.plugins.scriptsecurity.sandbox.groovy.GroovySandbox;
import org.jenkinsci.plugins.scriptsecurity.sandbox.whitelists.GenericWhitelist;
import org.jenkinsci.plugins.scriptsecurity.sandbox.whitelists.ProxyWhitelist;

/**
 * A short Groovy script that only reads, for the questions no other tool answers ("which jobs have not run
 * in 90 days?"). It runs in the Script Security sandbox with {@link ReadOnlyWhitelist}: approving it cannot
 * change anything, read a secret or a file, or reach the network, whatever it says. Still shown in full and
 * confirmed, and limited in time and output. Runs as the user who confirms it. Overall/SystemRead.
 */
@Extension(optional = true)
public class RunReadOnlyScriptTool extends WriteTool {

    static final int MAX_SCRIPT = 3000;
    static final int MAX_OUTPUT = 4000;
    static final long TIMEOUT_SECONDS = 10;

    @Override
    public List<String> requestWords() {
        return List.of("script", "groovy", "console", "quali", "quanti", "elenca", "trova", "cerca", "which", "how many",
                "list", "find", "count");
    }

    @Override
    public String getName() {
        return "run_readonly_script";
    }

    @Override
    public String getDescription() {
        return "Run a short read-only Groovy script (Jenkins.get(), jobs, builds, nodes, queue; getters only, no"
                + " secrets, files or changes) when no other tool answers. Print the answer with println.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("script", "The Groovy script, at most " + MAX_SCRIPT + " characters", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.SYSTEM_READ);
    }

    private static String script(JsonNode args) throws ToolException {
        Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);
        String script = Args.requireString(args, "script").strip();
        if (script.isEmpty()) {
            throw new ToolException("The script is empty");
        }
        if (script.length() > MAX_SCRIPT) {
            throw new ToolException("Keep the script under " + MAX_SCRIPT + " characters: one question at a time");
        }
        List<String> errors = GroovySyntax.errors(script);
        if (!errors.isEmpty()) {
            throw new ToolException("The script does not compile: " + String.join("; ", errors));
        }
        return script;
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        return "Run this read-only script (sandboxed: it can only read jobs, builds, nodes and the queue that you"
                + " can see):\n" + script(args);
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        return run(script(args));
    }

    static String run(String script) throws ToolException {
        StringWriter out = new StringWriter();
        Binding binding = new Binding();
        binding.setVariable("out", new PrintWriter(out, true));
        CompilerConfiguration config = GroovySandbox.createSecureCompilerConfiguration();
        config.addCompilationCustomizers(new ASTTransformationCustomizer(
                Map.of("value", TIMEOUT_SECONDS), TimedInterrupt.class)); // seconds by default
        // "Jenkins.get()", "Job", "Result" as in the Script Console.
        config.addCompilationCustomizers(new org.codehaus.groovy.control.customizers.ImportCustomizer()
                .addStarImports("jenkins.model", "hudson.model"));
        ClassLoader loader = GroovySandbox.createSecureClassLoader(Jenkins.get().getPluginManager().uberClassLoader);
        GroovyShell shell = new GroovyShell(loader, binding, config);
        Object result;
        try {
            result = new GroovySandbox()
                    .withWhitelist(new ProxyWhitelist(new GenericWhitelist(), new ReadOnlyWhitelist()))
                    .runScript(shell, script);
        } catch (RejectedAccessException e) {
            throw new ToolException("Not allowed in a read-only script: " + e.getSignature()
                    + ". Use only getters of jobs, builds, nodes and the queue, or another tool.");
        } catch (Exception e) {
            if (e instanceof java.util.concurrent.TimeoutException) {
                throw new ToolException("The script ran longer than " + TIMEOUT_SECONDS + " s and was stopped");
            }
            throw new ToolException("The script failed: " + e);
        }
        StringBuilder sb = new StringBuilder(out.toString().strip());
        if (result != null) {
            sb.append(sb.length() == 0 ? "" : "\n").append("Result: ").append(result);
        }
        String text = Redactor.redact(sb.toString().strip());
        if (text.isEmpty()) {
            return "The script printed nothing.";
        }
        return text.length() > MAX_OUTPUT ? text.substring(0, MAX_OUTPUT) + "\n… (output cut)" : text;
    }
}
