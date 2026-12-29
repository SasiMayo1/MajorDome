package io.jenkins.plugins.majordome.agent;

import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.knowledge.Reference;
import io.jenkins.plugins.majordome.tools.builtin.CreateJobTool;
import io.jenkins.plugins.majordome.util.Json;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;

/**
 * Requests to make a Pipeline print a text, read by MajorDome itself. Seen in the pilot: after creating the
 * pipeline test-helloworld, "la pipeline deve far uscire un testo tramite echo che dice "Ciao il test ha
 * funzionato?"" got an answer about test results and a log error, then "non puoi farlo tu?" got "non ho il
 * permesso di modificare", and create_job again for the job that existed. Here the job and the text are read
 * from the request, and the change is proposed as update_pipeline_script, without calling the model.
 */
final class PipelineEcho {

    private PipelineEcho() {}

    /** A word for printing a text. */
    private static final Pattern PRINT = Pattern.compile(
            "(?iu)(?<![\\p{L}])(echo|stamp\\p{L}*|print\\p{L}*|scriv\\p{L}*|far\\s+uscire|output|dic[ae]|dire"
                    + "|say|says|write|writes)(?![\\p{L}])");

    /** A word asking for a change: not "why does the log say "X"?". */
    private static final Pattern WANT = Pattern.compile(
            "(?iu)(?<![\\p{L}])(dev[eo]|dovrebbe|voglio|vorrei|fai|fa|falla|fallo|farla|farlo|aggiungi|metti|inserisci"
                    + "|puoi|potresti|make|should|must|add|want|let|have|can|could|please)(?![\\p{L}])");

    /** Words of a question about what happened, not of a change. */
    private static final Pattern QUESTION = Pattern.compile(
            "(?iu)(?<![\\p{L}])(perch[eé]|why|log|errore|error|fallit\\p{L}*|failed|failing)(?![\\p{L}])");

    /** A quoted text: double quotes, «», “”, or single quotes that are not an apostrophe ("l'echo"). */
    private static final Pattern QUOTED = Pattern.compile(
            "\"([^\"\\n]{1,200})\"|«([^»\\n]{1,200})»|“([^”\\n]{1,200})”|(?<![\\p{L}])'([^'\\n]{1,200})'(?![\\p{L}])");

    /** "non puoi farlo tu?", "fallo tu", "do it": the request is the user's message before. */
    private static final Pattern DO_IT = Pattern.compile(
            "(?iu)(?<![\\p{L}])(farlo|fallo|falla|farla|do\\s+it|can't\\s+you|cannot\\s+you)(?![\\p{L}])");

    /** The step a new Pipeline gets: replaced by the user's text. */
    private static final String DEFAULT_STEP = "echo 'Hello from Jenkins'";

    private static final Pattern STEPS = Pattern.compile("(?m)^([ \\t]*)steps\\s*\\{[ \\t]*$");

    /** A request to print {@code text} in the Pipeline {@code job}. */
    record Request(String job, String text) {}

    /**
     * The request in {@code userWords}, or in {@code previousUserWords} when this message only says "do it"; the
     * job is the one named in it or else {@code focusJob}. Null when it is not one, or the job is not a Pipeline
     * with its script in Jenkins.
     */
    @CheckForNull
    static Request detect(String userWords, @CheckForNull String previousUserWords, @CheckForNull String focusJob) {
        Request r = read(userWords, focusJob);
        if (r == null && previousUserWords != null && userWords.length() < 60 && DO_IT.matcher(userWords).find()) {
            r = read(previousUserWords, focusJob);
        }
        return r;
    }

    /**
     * The quoted text that follows a word for printing ("stampa "ciao"", "echo 'hi'"), or null. A quote before it
     * is not it: "crea la pipeline "hello" che stampa "ciao"" prints "ciao".
     */
    @CheckForNull
    static String textToPrint(String words) {
        Matcher p = PRINT.matcher(words);
        if (!p.find()) {
            return null;
        }
        Matcher q = QUOTED.matcher(words);
        if (!q.find(p.end())) {
            return null;
        }
        for (int g = 1; g <= q.groupCount(); g++) {
            if (q.group(g) != null && !q.group(g).isBlank()) {
                return q.group(g).strip();
            }
        }
        return null;
    }

    @CheckForNull
    private static Request read(String words, @CheckForNull String focusJob) {
        String text = textToPrint(words);
        if (text == null) {
            return null;
        }
        String rest = QUOTED.matcher(words).replaceAll(" "); // the words of the request, not of the texts quoted
        if (!WANT.matcher(rest).find() || QUESTION.matcher(rest).find()) {
            return null;
        }
        Set<String> named = Reference.jobsNamedIn(rest);
        String job = named.size() == 1 ? named.iterator().next() : named.isEmpty() ? focusJob : null;
        if (job == null || !(Jenkins.get().getItemByFullName(job) instanceof WorkflowJob w)
                || !(w.getDefinition() instanceof CpsFlowDefinition)) {
            return null;
        }
        return new Request(w.getFullName(), text);
    }

    /**
     * The arguments of update_pipeline_script that make {@code script} print {@code text}: all of it when the
     * script is empty, in place of the step of a new Pipeline, or first in its only {@code steps} block. Null
     * when there is no single place for it: then the model writes the change.
     */
    @CheckForNull
    static ObjectNode args(String job, String script, String text) {
        String echo = CreateJobTool.echo(text);
        ObjectNode args = Json.object();
        args.put("job", job);
        if (script.isBlank()) {
            args.put("find", "");
            args.put("replace", CreateJobTool.minimalScript(echo));
            return args;
        }
        if (once(script, DEFAULT_STEP)) {
            args.put("find", DEFAULT_STEP);
            args.put("replace", echo);
            return args;
        }
        Matcher m = STEPS.matcher(script);
        if (m.find()) {
            String line = m.group();
            String indent = m.group(1) + "    ";
            // The indentation of the step after it, when it is deeper: the script's own.
            Matcher next = Pattern.compile("\\G\\r?\\n([ \\t]*)\\S").matcher(script);
            if (next.find(m.end()) && next.group(1).length() > m.group(1).length()) {
                indent = next.group(1);
            }
            if (!m.find() && once(script, line)) {
                args.put("find", line);
                args.put("replace", line + "\n" + indent + echo);
                return args;
            }
        }
        return null;
    }

    /** The arguments for {@code r}, from the job's current script; null as for {@link #args(String, String, String)}. */
    @CheckForNull
    static ObjectNode args(Request r) {
        if (Jenkins.get().getItemByFullName(r.job()) instanceof WorkflowJob w
                && w.getDefinition() instanceof CpsFlowDefinition d) {
            return args(r.job(), d.getScript(), r.text());
        }
        return null;
    }

    private static boolean once(String text, String piece) {
        int at = text.indexOf(piece);
        return at >= 0 && text.indexOf(piece, at + 1) < 0;
    }
}
