package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.model.AbstractItem;
import hudson.model.Item;
import hudson.model.Job;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Lookup;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Redactor;
import jenkins.model.Jenkins;

/**
 * A job's config.xml, with secrets redacted: what update_job_config changes. Needs Job/ExtendedRead, as
 * the {@code config.xml} URL does.
 */
@Extension
public class GetJobConfigTool extends ReadTool {

    static final int MAX_CHARS = 12_000;

    @Override
    public String getName() {
        return "get_job_config";
    }

    @Override
    public String getDescription() {
        return "The configuration (config.xml) of a job, secrets redacted. Read it before proposing a change"
                + " with update_job_config.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object().string("job", "Full name of the job", true).build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    static AbstractItem configurable(Job<?, ?> job, hudson.security.Permission permission) {
        job.checkPermission(permission);
        return job;
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        Job<?, ?> job = Lookup.job(Args.requireString(args, "job"));
        String xml = configurable(job, Item.EXTENDED_READ).getConfigFile().asString();
        String shown = redact(xml);
        ObjectNode out = Json.object();
        out.put("job", job.getFullName());
        if (shown.length() > MAX_CHARS) {
            out.put("config", shown.substring(0, MAX_CHARS));
            out.put("note", "Cut at " + MAX_CHARS + " of " + shown.length() + " characters.");
        } else {
            out.put("config", shown);
        }
        String script = pipelineScript(xml);
        if (script != null) {
            // The script as it is written, for update_pipeline_script: in the XML "<" is "&lt;".
            out.put("pipelineScript", redact(script));
        }
        return Json.write(out);
    }

    private static final java.util.regex.Pattern SCRIPT = java.util.regex.Pattern.compile(
            "<definition class=\"org\\.jenkinsci\\.plugins\\.workflow\\.cps\\.CpsFlowDefinition\"[^>]*>.*?<script>(.*?)</script>",
            java.util.regex.Pattern.DOTALL);

    /** The script of a Pipeline written in Jenkins, unescaped; null for other jobs. */
    @edu.umd.cs.findbugs.annotations.CheckForNull
    static String pipelineScript(String xml) {
        java.util.regex.Matcher m = SCRIPT.matcher(xml);
        if (!m.find()) {
            return null;
        }
        return m.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&#xd;", "\r").replace("&#13;", "\r").replace("&amp;", "&");
    }

    /** The usual redaction, plus the encrypted secrets Jenkins keeps in config files ({AQAAAB...}). */
    static String redact(String xml) {
        return Redactor.redact(xml).replaceAll("\\{[A-Za-z0-9+/]{24,}={0,2}}", "{REDACTED SECRET}");
    }
}
