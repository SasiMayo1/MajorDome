package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import io.jenkins.plugins.majordome.knowledge.GuideProposals;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.util.List;
import jenkins.model.Jenkins;

/**
 * Proposes a guide for the reference: what was learned solving a problem the guides do not cover. The user
 * confirms sending it; an administrator then approves or rejects it in Manage Jenkins → MajorDome. Only then
 * does it reach the answers of everyone.
 */
@Extension
public class ProposeGuideTool extends WriteTool {

    static final int MAX_BODY = 4000;

    @Override
    public List<String> requestWords() {
        return List.of("guida", "guide", "ricorda", "remember", "impara", "learn", "documenta", "document", "annota",
                "note", "knowledge", "conoscenza", "salva", "save");
    }

    @Override
    public String getName() {
        return "propose_guide";
    }

    @Override
    public String getDescription() {
        return "Propose a short guide for the reference, with what solved a problem the reference does not cover."
                + " Administrators approve it before it is used. Only when the user asks to remember or document it.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("title", "Title of the guide", true)
                .string("keywords", "Words to find it by, in English and Italian", true)
                .string("text", "The guide: the problem, its cause and the fix, at most " + MAX_BODY + " characters", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.READ);
    }

    private record Guide(String title, String keywords, String text) {}

    private static Guide guide(JsonNode args) throws ToolException {
        String title = Args.requireString(args, "title").strip();
        String keywords = Args.requireString(args, "keywords").strip();
        String text = Args.requireString(args, "text").strip();
        if (title.isEmpty() || text.isEmpty()) {
            throw new ToolException("A guide needs a title and a text");
        }
        if (title.length() > 120 || keywords.length() > 400 || text.length() > MAX_BODY) {
            throw new ToolException("Keep the guide short: title 120, keywords 400, text " + MAX_BODY + " characters");
        }
        return new Guide(title.replace('\n', ' '), keywords.replace('\n', ' '), text);
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Guide g = guide(args);
        return "Send this guide to the administrators for the reference (they approve or reject it):\n# " + g.title()
                + "\n" + g.text();
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Guide g = guide(args);
        GuideProposals.get().add(Jenkins.getAuthentication2().getName(), g.title(), g.keywords(), g.text());
        return "Guide sent to the administrators: they approve or reject it in Manage Jenkins → MajorDome.";
    }
}
