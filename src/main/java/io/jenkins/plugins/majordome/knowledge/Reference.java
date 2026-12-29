package io.jenkins.plugins.majordome.knowledge;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * Searches every {@link JenkinsDocs} source at once. Used by the search tool, and by the agent to put the
 * reference for a general Jenkins question next to the question itself: small models rarely think of
 * searching, and answer from a memory that is often wrong.
 */
public final class Reference {

    private static final Logger LOGGER = Logger.getLogger(Reference.class.getName());

    /**
     * Below this score a document is not added to a question by the agent. Calibrated on the benchmark
     * questions: questions about this Jenkins' jobs and builds stay below, general Jenkins questions above.
     */
    public static final double AUTO_THRESHOLD = 11.5;

    /** The threshold when the question names one of the user's jobs: it is then almost always about that job. */
    public static final double AUTO_THRESHOLD_WITH_JOB = 20.0;

    private Reference() {}

    /** The best documents of all sources, best first, preceded by notes on steps that are not installed. */
    public static List<JenkinsDocs.Doc> search(String text, int max) {
        JenkinsDocs.Query query = JenkinsDocs.Query.of(text);
        if (query.terms().isEmpty()) {
            return new ArrayList<>();
        }
        List<JenkinsDocs.Doc> docs = sourceDocs(query, max);
        List<JenkinsDocs.Doc> out = new ArrayList<>();
        for (Map.Entry<String, String> missing : missingSteps(query, docs).entrySet()) {
            // First, so that even a small model reads it: the answer to "No such DSL method".
            out.add(new JenkinsDocs.Doc("MajorDome list of common Pipeline steps",
                    "Step '" + missing.getKey() + "' is not installed on this Jenkins",
                    "The step `" + missing.getKey() + "` is provided by the plugin `" + missing.getValue()
                            + "`, which is not installed here (or is disabled). This is what the error"
                            + " \"No such DSL method '" + missing.getKey() + "'\" means. An administrator can install"
                            + " the plugin `" + missing.getValue() + "` in Manage Jenkins → Plugins → Available"
                            + " plugins; then the step works without changing the Jenkinsfile.",
                    100, true));
        }
        out.addAll(knownErrors(query.text()));
        out.addAll(codeChecks(query.text()));
        out.addAll(docs.subList(0, Math.min(max, docs.size())));
        return out;
    }

    /** The documents of every source, best first. */
    private static List<JenkinsDocs.Doc> sourceDocs(JenkinsDocs.Query query, int max) {
        List<JenkinsDocs.Doc> docs = new ArrayList<>();
        for (JenkinsDocs source : JenkinsDocs.all()) {
            try {
                docs.addAll(source.search(query, max));
            } catch (RuntimeException e) {
                LOGGER.log(Level.WARNING, "Jenkins docs source " + source.getClass().getName() + " failed", e);
            }
        }
        docs.sort(Comparator.comparingDouble(JenkinsDocs.Doc::score).reversed());
        return docs;
    }

    /**
     * The common steps that {@code text} names in a question about a step or the DSL error and that are not
     * installed here, with the plugin that provides each: step name → plugin id.
     */
    public static Map<String, String> missingStepsIn(String text) {
        JenkinsDocs.Query query = JenkinsDocs.Query.of(text);
        return query.terms().isEmpty() ? Map.of() : missingSteps(query, sourceDocs(query, 5));
    }

    /** The "Common errors" of the Jenkins basics sheet: the quoted messages of each entry, and the entry. */
    record KnownError(List<String> messages, String explanation) {}

    private static volatile List<KnownError> knownErrors;

    static List<KnownError> knownErrorCatalog() {
        List<KnownError> k = knownErrors;
        if (k == null) {
            k = parseKnownErrors(basicsSheet());
            knownErrors = k;
        }
        return k;
    }

    static String basicsSheet() {
        try (InputStream in = Reference.class.getResourceAsStream("jenkins-basics.md")) {
            return in == null ? "" : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Cannot read the Jenkins basics", e);
            return "";
        }
    }

    /**
     * Entries like {@code - "Message one" / "Message two": cause}. In a message, {@code 'x'} and {@code ...}
     * stand for any text, so only the part before them has to appear in the question.
     */
    static List<KnownError> parseKnownErrors(String sheet) {
        List<KnownError> out = new ArrayList<>();
        java.util.regex.Pattern quoted = java.util.regex.Pattern.compile("\"([^\"]+)\"");
        for (String line : sheet.split("\n")) {
            if (!line.startsWith("- \"")) {
                continue;
            }
            int colon = line.indexOf("\": ");
            if (colon < 0) {
                continue;
            }
            List<String> messages = new ArrayList<>();
            java.util.regex.Matcher m = quoted.matcher(line.substring(0, colon + 1));
            while (m.find()) {
                String msg = m.group(1).split("'x'|\\.\\.\\.", 2)[0].strip();
                if (msg.length() >= 12) { // shorter is too common to mean this error
                    messages.add(msg.toLowerCase(Locale.ROOT));
                }
            }
            if (!messages.isEmpty()) {
                out.add(new KnownError(messages, line.substring(2).strip()));
            }
        }
        return List.copyOf(out);
    }

    /** The known errors quoted in {@code text}, as exact documents. */
    static List<JenkinsDocs.Doc> knownErrors(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        List<JenkinsDocs.Doc> out = new ArrayList<>();
        for (KnownError e : knownErrorCatalog()) {
            if (e.messages().stream().anyMatch(lower::contains)) {
                out.add(new JenkinsDocs.Doc("MajorDome list of common Jenkins errors", "Known Jenkins error",
                        "This error and its cause: " + e.explanation(), 100, true));
            }
        }
        return out;
    }

    /** {@code sh "…${…}…"} (or bat, powershell): a double-quoted command that Groovy interpolates. */
    private static final java.util.regex.Pattern INTERPOLATED_COMMAND = java.util.regex.Pattern.compile(
            "\\b(sh|bat|powershell)\\s*\\(?\\s*(script:\\s*)?\"[^\"\\n]*\\$\\{?\\w+");

    /**
     * Whether code in {@code text} passes a secret to sh, bat or powershell in a double-quoted, Groovy-interpolated
     * string. The agent warns the user itself: in the benchmark a 3B model, given the explanation, still told
     * the user the code was safe.
     */
    public static boolean interpolatesSecret(String text) {
        boolean credentials = text.contains("withCredentials") || text.contains("credentials(")
                || java.util.regex.Pattern.compile("(?i)\\$\\{?\\w*(pass|pwd|psw|token|secret|key)\\w*").matcher(text).find();
        return credentials && INTERPOLATED_COMMAND.matcher(text).find();
    }

    /** Checks of the Jenkinsfile code quoted in {@code text}, for mistakes too costly to leave to the model. */
    static List<JenkinsDocs.Doc> codeChecks(String text) {
        List<JenkinsDocs.Doc> out = new ArrayList<>();
        if (interpolatesSecret(text)) {
            out.add(new JenkinsDocs.Doc("MajorDome check of the code in the question", "Secret interpolated by Groovy",
                    "The code in the question is NOT safe: in sh \"...${VAR}...\" (double quotes) Groovy puts the"
                            + " secret into the command text before the shell runs it, so it can end up in the"
                            + " log, in the process list and in the Pipeline's stored script, and Jenkins warns"
                            + " \"A secret was passed to sh using Groovy String interpolation, which is insecure\"."
                            + " Fix: single quotes, so that the shell expands the variables:"
                            + " sh 'curl -u \"$USER:$PASS\" https://...' inside the same withCredentials block.",
                    100, true));
        }
        return out;
    }

    /**
     * Reference text for the agent to put next to {@code question}, or null when nothing is relevant
     * enough: then the question is probably about this Jenkins' own jobs and builds.
     */
    @CheckForNull
    public static String forQuestion(String question, int maxDocs, int maxChars) {
        double threshold = namesJob(question) ? AUTO_THRESHOLD_WITH_JOB : AUTO_THRESHOLD;
        // Installed steps only when the question names one: their long help texts match almost any question.
        List<JenkinsDocs.Doc> docs = search(question, maxDocs + 3).stream()
                .filter(d -> d.exact() || (!d.source().startsWith("Pipeline step") && d.score() >= threshold))
                .limit(maxDocs)
                .toList();
        if (docs.stream().anyMatch(JenkinsDocs.Doc::exact)) {
            // An exact answer is enough: every other guide is more text to read, ~13 ms a token on a CPU.
            docs = docs.stream().filter(JenkinsDocs.Doc::exact).toList();
        }
        if (docs.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (JenkinsDocs.Doc d : docs) {
            sb.append("## ").append(d.title()).append(" (").append(d.source()).append(")\n");
            String t = d.text();
            sb.append(t.length() > maxChars ? t.substring(0, maxChars) + "…" : t).append("\n\n");
        }
        return sb.toString().strip();
    }

    /** Whether a word of {@code question} is the full name of a job or folder the current user can see. */
    public static boolean namesJob(String question) {
        return !jobsNamedIn(question).isEmpty();
    }

    /** The full names of the jobs and folders the current user can see that {@code question} names, in order. */
    public static java.util.Set<String> jobsNamedIn(String question) {
        Jenkins jenkins = Jenkins.get();
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String w : question.split("[^\\p{L}\\p{N}_.\\-/]+")) {
            String name = w.replaceAll("^[./-]+|[./-]+$", "");
            if (!name.isEmpty() && jenkins.getItemByFullName(name) != null) {
                out.add(name);
            }
        }
        return out;
    }

    /** Step name → plugin id, for common steps: {@code guides/steps-plugins.properties}. */
    static Map<String, String> knownSteps() {
        Map<String, String> steps = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Properties p = new Properties();
        try (InputStream in = Reference.class.getResourceAsStream("guides/steps-plugins.properties")) {
            if (in != null) {
                p.load(in);
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Cannot read the list of common Pipeline steps", e);
        }
        p.forEach((k, v) -> steps.put(k.toString(), v.toString()));
        return steps;
    }

    /**
     * Known steps named in a question about a step or the DSL error that are not installed here, with the
     * plugin that provides them. A step counts as installed when the installed-steps source returned it.
     */
    static Map<String, String> missingSteps(JenkinsDocs.Query query, List<JenkinsDocs.Doc> docs) {
        Map<String, String> missing = new TreeMap<>();
        String lower = query.text().toLowerCase(Locale.ROOT);
        if (!(lower.contains("dsl") || lower.contains("no such") || lower.contains("step") || lower.contains("method"))) {
            return missing; // only for questions about a step, not every mention of a common word
        }
        Map<String, String> known = knownSteps();
        for (String word : query.terms()) {
            String plugin = known.get(word);
            if (plugin == null) {
                continue;
            }
            boolean installed = docs.stream().anyMatch(d -> d.source().startsWith("Pipeline step installed")
                    && d.title().toLowerCase(Locale.ROOT).startsWith(word + ":"));
            if (!installed) {
                String name = known.keySet().stream().filter(k -> k.equalsIgnoreCase(word)).findFirst().orElse(word);
                missing.put(name, plugin);
            }
        }
        return missing;
    }
}
