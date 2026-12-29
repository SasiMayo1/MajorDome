package io.jenkins.plugins.majordome.knowledge;

import hudson.Extension;
import hudson.PluginWrapper;
import io.jenkins.plugins.majordome.util.Text;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.jenkinsci.plugins.structs.describable.DescribableParameter;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;

/**
 * The Pipeline steps installed on this controller, with their parameters and help, read from the plugins
 * themselves: what {@code Pipeline Syntax → Steps Reference} shows. So the assistant gives the syntax of the
 * steps that exist here, in the installed versions. Loaded only when Pipeline is installed.
 */
@Extension(optional = true)
public class PipelineStepDocs implements JenkinsDocs {

    private static final Logger LOGGER = Logger.getLogger(PipelineStepDocs.class.getName());
    static final int MAX_HELP_CHARS = 2_500;

    record StepDoc(String function, String title, String keywords, String body) {}

    private volatile List<StepDoc> index;
    private volatile int indexedCount = -1;

    List<StepDoc> index() {
        List<StepDescriptor> all = StepDescriptor.all();
        List<StepDoc> current = index;
        if (current == null || indexedCount != all.size()) { // plugins were installed or removed
            current = build(all);
            index = current;
            indexedCount = all.size();
        }
        return current;
    }

    @Override
    public List<Doc> search(Query query, int max) {
        List<StepDoc> all = index();
        java.util.Map<String, Double> weights =
                query.idf(all.stream().map(s -> s.title() + " " + s.body()).toList());
        List<Doc> out = new ArrayList<>();
        for (StepDoc s : all) {
            double score = query.score(s.title(), s.keywords(), s.body(), t -> weights.getOrDefault(t, 1.0));
            boolean named = namesStep(query.text(), s.function());
            if (named) {
                score += 10; // the step named in the question
            }
            if (score >= 3) {
                out.add(new Doc("Pipeline step installed on this Jenkins", s.title(), s.body(), score, named));
            }
        }
        out.sort(Comparator.comparingDouble(Doc::score).reversed());
        return out.size() > max ? out.subList(0, max) : out;
    }

    /**
     * Whether {@code text} names the step {@code function} as a step, not as an ordinary word: many steps
     * are English words ("build", "stage", "input"). A camelCase name (withCredentials) counts anywhere;
     * others only in quotes or backticks, or followed by "(" or "step".
     */
    static boolean namesStep(String text, String function) {
        String fn = java.util.regex.Pattern.quote(function);
        boolean camel = !function.equals(function.toLowerCase(Locale.ROOT));
        if (camel) {
            return java.util.regex.Pattern.compile("(?i)\\b" + fn + "\\b").matcher(text).find();
        }
        return java.util.regex.Pattern.compile("['\"`]" + fn + "['\"`]|\\b" + fn + "\\s*\\(|\\b" + fn + "\\s+step\\b")
                .matcher(text).find();
    }

    private static List<StepDoc> build(List<StepDescriptor> descriptors) {
        List<StepDoc> out = new ArrayList<>();
        for (StepDescriptor d : descriptors) {
            try {
                out.add(describe(d));
            } catch (RuntimeException | LinkageError e) {
                LOGGER.log(Level.FINE, "Cannot describe Pipeline step " + d.getFunctionName(), e);
            }
        }
        return List.copyOf(out);
    }

    private static StepDoc describe(StepDescriptor d) {
        String function = d.getFunctionName();
        StringBuilder body = new StringBuilder();
        PluginWrapper plugin = Jenkins.get().getPluginManager().whichPlugin(d.clazz);
        body.append("Step `").append(function).append("`: ").append(d.getDisplayName());
        if (plugin != null) {
            body.append(" (plugin ").append(plugin.getShortName()).append(' ').append(plugin.getVersion()).append(')');
        }
        body.append('\n');
        if (d.takesImplicitBlockArgument()) {
            body.append("Takes a block: ").append(function).append("(...) { ... }\n");
        }
        StringBuilder params = new StringBuilder();
        String help = null;
        try {
            DescribableModel<?> model = DescribableModel.of(d.clazz);
            help = model.getHelp();
            for (DescribableParameter p : model.getParameters()) {
                params.append("- ").append(p.getName()).append(" (").append(p.getType())
                        .append(p.isRequired() ? ", required" : "").append(p.isDeprecated() ? ", deprecated" : "")
                        .append(")\n");
            }
        } catch (RuntimeException | java.io.IOException e) {
            // some steps cannot be described (e.g. legacy metasteps): name and title are still useful
        }
        if (params.length() > 0) {
            body.append("Parameters:\n").append(params);
        }
        if (help != null && !help.isBlank()) {
            body.append("Help: ").append(Text.truncate(plain(help), MAX_HELP_CHARS)).append('\n');
        }
        return new StepDoc(function, function + ": " + d.getDisplayName(), function, body.toString().strip());
    }

    /** Help is HTML: keep the text, with code and line breaks readable. */
    static String plain(String html) {
        return html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?i)<br\\s*/?>|</p>|</li>|</pre>|</div>", "\n")
                .replaceAll("(?i)<li[^>]*>", "- ")
                .replaceAll("<[^>]+>", "")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n\\s*\\n+", "\n")
                .strip();
    }
}
