package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import io.jenkins.plugins.majordome.knowledge.JenkinsDocs;
import io.jenkins.plugins.majordome.knowledge.Reference;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Text;
import jenkins.model.Jenkins;

/** Searches the Jenkins reference: MajorDome's guides and the Pipeline steps installed here. */
@Extension
public class SearchJenkinsDocsTool extends ReadTool {

    static final int MAX_RESULTS = 3;
    static final int MAX_CHARS_PER_RESULT = 4_000;

    @Override
    public String getName() {
        return "search_jenkins_docs";
    }

    @Override
    public String getDescription() {
        return "Search the Jenkins reference: guides on Jenkinsfile syntax (declarative and scripted), agents,"
                + " credentials, parameters, triggers, shared libraries, plugins, administration, security,"
                + " the REST API and common error messages, plus the Pipeline steps installed on this Jenkins"
                + " with their parameters. Use it for general Jenkins questions (how to do something, what an"
                + " error means, exact syntax) before answering, so examples are correct. Query with a few"
                + " keywords, e.g. 'withCredentials username password' or 'cron trigger'.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("query", "Keywords, in English if possible, e.g. 'post failure email'", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        String text = Args.requireString(args, "query");
        if (JenkinsDocs.Query.of(text).terms().isEmpty()) {
            throw new ToolException("The query has no keywords: use words such as 'credentials' or 'cron'.");
        }
        ObjectNode out = Json.object();
        out.put("query", text);
        ArrayNode results = out.putArray("results");
        for (JenkinsDocs.Doc d : Reference.search(text, MAX_RESULTS)) {
            results.addObject()
                    .put("source", d.source())
                    .put("title", d.title())
                    .put("text", Text.truncate(d.text(), MAX_CHARS_PER_RESULT));
        }
        if (results.isEmpty()) {
            out.put("note", "Nothing found. Try other keywords, or answer from general Jenkins knowledge and say"
                    + " that the exact syntax should be checked in Pipeline Syntax (the link on every Pipeline job).");
        }
        return Json.write(out);
    }
}
