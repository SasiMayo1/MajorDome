package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import java.util.List;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.pipeline.modeldefinition.endpoints.ModelConverterAction;
import org.jenkinsci.plugins.pipeline.modeldefinition.parser.Converter;

/**
 * Checks a Jenkinsfile without running it, as the Declarative linter does: a Declarative Pipeline against the
 * steps, agents and options installed here, any other script for Groovy syntax only. Lets the model check the
 * code it writes before showing it, and the user check theirs. Needs Declarative Pipeline installed.
 */
@Extension(optional = true)
public class ValidateJenkinsfileTool extends ReadTool {

    static final int MAX_CHARS = 60_000;

    @Override
    public String getName() {
        return "validate_jenkinsfile";
    }

    @Override
    public String getDescription() {
        return "Check a Jenkinsfile without running it: a Declarative Pipeline against the steps and plugins"
                + " installed on this Jenkins, a scripted one for Groovy syntax. Use it on code before giving it.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object().string("script", "The whole Jenkinsfile", true).build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    /** What is wrong with {@code script}: empty when it is valid. */
    record Result(String kind, List<String> errors) {}

    static Result check(String script) {
        if (!script.matches("(?s).*\\bpipeline\\s*\\{.*")) {
            return new Result("scripted", GroovySyntax.errors(script));
        }
        try {
            Converter.scriptToPipelineDef(script);
            return new Result("declarative", List.of());
        } catch (Exception e) {
            return new Result("declarative", ModelConverterAction.errorToStrings(e));
        }
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        String script = Args.requireString(args, "script");
        if (script.length() > MAX_CHARS) {
            throw new ToolException("The script is longer than " + MAX_CHARS + " characters");
        }
        Result r = check(script);
        ObjectNode out = Json.object();
        out.put("kind", r.kind());
        out.put("valid", r.errors().isEmpty());
        ArrayNode errors = out.putArray("errors");
        r.errors().forEach(errors::add);
        if ("scripted".equals(r.kind()) && r.errors().isEmpty()) {
            out.put("note", "Only the Groovy syntax was checked: steps and their arguments are checked when it runs.");
        }
        return Json.write(out);
    }
}
