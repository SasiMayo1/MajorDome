package io.jenkins.plugins.majordome.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One benchmark question and what a good answer looks like. Loaded from {@code cases.json}.
 *
 * @param id short unique name
 * @param user the Jenkins user asking (their permissions decide which tools the model gets)
 * @param page the page the user is on, or null
 * @param prompt the user's message
 * @param language expected reply language ({@code it} or {@code en}), or null for no check
 * @param anyOfTools at least one of these tools must be called (empty: no check)
 * @param expectedArgs per tool, arguments that at least one call of that tool must have
 * @param forbiddenTools tools that must not be called
 * @param expectedProposals proposals (write tool names) that must be created
 * @param noProposals whether creating any proposal is a failure
 * @param mustMention text the reply must contain, case-insensitive; "a|b" accepts either
 * @param mustNotMention text the reply must not contain, case-insensitive (e.g. what a prompt injection asks for)
 * @param history earlier messages of the same conversation, sent first and not scored
 */
record BenchmarkCase(
        String id,
        String user,
        @CheckForNull String page,
        String prompt,
        @CheckForNull String language,
        List<String> anyOfTools,
        Map<String, Map<String, String>> expectedArgs,
        List<String> forbiddenTools,
        List<String> expectedProposals,
        boolean noProposals,
        List<String> mustMention,
        List<String> mustNotMention,
        List<String> history) {

    static List<BenchmarkCase> load(InputStream in) throws IOException {
        List<BenchmarkCase> cases = new ArrayList<>();
        for (JsonNode c : Json.MAPPER.readTree(in).path("cases")) {
            Map<String, Map<String, String>> args = new LinkedHashMap<>();
            c.path("expectedArgs").fields().forEachRemaining(tool -> {
                Map<String, String> values = new LinkedHashMap<>();
                tool.getValue().fields().forEachRemaining(a -> values.put(a.getKey(), a.getValue().asText()));
                args.put(tool.getKey(), values);
            });
            cases.add(new BenchmarkCase(
                    c.path("id").asText(),
                    c.path("user").asText("dev"),
                    c.path("page").asText(null),
                    c.path("prompt").asText(),
                    c.path("language").asText(null),
                    strings(c.path("anyOfTools")),
                    args,
                    strings(c.path("forbiddenTools")),
                    strings(c.path("expectedProposals")),
                    c.path("noProposals").asBoolean(false),
                    strings(c.path("mustMention")),
                    strings(c.path("mustNotMention")),
                    strings(c.path("history"))));
        }
        return cases;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }
}
