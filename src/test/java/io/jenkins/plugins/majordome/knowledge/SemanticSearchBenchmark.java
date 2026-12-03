package io.jenkins.plugins.majordome.knowledge;

import hudson.ExtensionList;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * How much a real embedding model helps the guide search, and with which {@link Semantic#FLOOR} and
 * {@link Semantic#POINTS}. Runs only when a model is named, with Ollama on localhost:
 *
 * <pre>
 * mvn test -Dtest=SemanticSearchBenchmark -Dmajordome.search.embeddingModel=granite-embedding:278m
 * </pre>
 *
 * Three kinds of question: paraphrases that share no keyword with the right guide (semantic search exists
 * for them), questions with the guide's own keywords (they must not get worse), and questions about this
 * Jenkins' jobs and builds (no guide may cross the threshold above which the agent attaches it by itself).
 * The report goes to {@code target/benchmark/search-<model>.md}.
 */
@WithJenkins
@EnabledIfSystemProperty(named = "majordome.search.embeddingModel", matches = ".+")
class SemanticSearchBenchmark {

    record Q(String kind, String text, Set<String> expected) {}

    static Q para(String text, String... expected) {
        return new Q("paraphrase", text, Set.of(expected));
    }

    static Q keyword(String text, String... expected) {
        return new Q("keyword", text, Set.of(expected));
    }

    static Q job(String text) {
        return new Q("job", text, Set.of());
    }

    static final List<Q> QUESTIONS = List.of(
            para("dove metto la password del database senza scriverla nel codice?", "credentials"),
            para("How do I keep an API token out of my Jenkinsfile?", "credentials"),
            para("voglio che il job giri da solo ogni notte", "triggers"),
            para("Can the job start by itself every Monday morning?", "triggers"),
            para("come chiedo a qualcuno di dare l'ok prima di andare in produzione?", "input-approval"),
            para("How do I make a person sign off before the release goes out?", "input-approval"),
            para("voglio provare il codice su linux e su windows nello stesso momento", "parallel-matrix"),
            para("Run the same steps against Java 17 and Java 21 at the same time", "parallel-matrix"),
            para("come avviso il team via mail quando qualcosa si rompe?", "notifications", "post-conditions"),
            para("Let the team know in chat when the build breaks", "notifications", "post-conditions"),
            para("il job resta appeso per ore, come lo fermo dopo un po'?", "options-timeouts"),
            para("Kill the run automatically if it hangs too long", "options-timeouts"),
            para("voglio riusare le stesse funzioni in tanti progetti diversi", "shared-libraries"),
            para("Share common Groovy functions across many repositories", "shared-libraries"),
            para("come faccio a compilare dentro un container invece che sulla macchina?", "docker-kubernetes"),
            para("Run each build inside a fresh pod in our cluster", "docker-kubernetes"),
            para("come lancio un altro job quando questo finisce?", "trigger-other-jobs"),
            para("Kick off the deploy job once this one succeeds", "trigger-other-jobs"),
            para("chi lancia il job deve poter scegliere in quale ambiente installare", "parameters"),
            para("Let the person who starts it pick the target environment", "parameters"),
            para("Jenkins è diventato lentissimo e la memoria è piena", "performance-troubleshooting"),
            para("The controller is sluggish and runs out of heap", "performance-troubleshooting"),
            para("voglio tenere il jar prodotto così la gente lo scarica dopo", "artifacts-tests"),
            para("Keep the produced jar so people can download it later", "artifacts-tests"),
            para("il rilascio va fatto solo sul ramo principale", "when-conditions"),
            para("Skip the publish step unless we are on main", "when-conditions"),
            para("ogni ramo del repository deve avere il suo job da solo", "multibranch"),
            para("Create a job for every branch and pull request automatically", "multibranch"),
            para("come lancio un job da uno script esterno?", "rest-api-cli"),
            para("Start a job with curl from another system", "rest-api-cli"),
            para("voglio descrivere tutta la configurazione in un file yaml versionato", "configuration-as-code"),
            para("Keep the whole controller setup in a file in git", "configuration-as-code"),
            para("come aggiungo un'altra macchina che esegue le build?", "agents"),
            para("Add another machine to run builds on", "agents"),
            para("voglio dare ai team permessi diversi su quali job possono lanciare", "security"),
            para("Restrict who may start which jobs", "security"),
            para("come salvo tutto Jenkins nel caso si rompa il server?", "administration"),
            para("Move the controller to a new server", "administration"),

            keyword("Come uso withCredentials con usernamePassword?", "credentials"),
            keyword("Sintassi cron per il trigger ogni notte alle 2", "triggers"),
            keyword("How does the post section with always and failure work?", "post-conditions"),
            keyword("parallel stages in a declarative pipeline", "parallel-matrix"),
            keyword("Come configuro un'approvazione con lo step input?", "input-approval"),
            keyword("How do I load a shared library with @Library?", "shared-libraries"),
            keyword("Scripts not permitted to use method: how do I approve the signature?", "script-security"),
            keyword("Come imposto timeout e retry nelle options?", "options-timeouts"),
            keyword("How do I use a docker agent in a declarative pipeline?", "docker-kubernetes"),
            keyword("Come definisco parametri choice e booleanParam?", "parameters"),

            job("Perché è fallita questa build?"),
            job("Why is demo-fail failing?"),
            job("Which tests are failing in demo-fail, and since which build?"),
            job("Quali commit sono entrati nell'ultima build di demo-fail?"),
            job("In quale stage si è rotta l'ultima build di pipe-deploy?"),
            job("Which jobs are currently failing?"),
            job("Which artifacts did the last build of demo-ok produce?"),
            job("Fai partire una build di demo-ok"),
            job("mi controlli l'ultima build?"),
            job("Riassumi il log di questa build"),
            job("la build #2 di demo-fail"),
            job("demo-fail è fallita, perchè?"),
            job("Ci sono errori nel log di sistema?"),
            job("Quali credenziali sono configurate?"),
            job("Prepara Jenkins per lo spegnimento"));

    static final double[] FLOORS = {0.45, 0.5, 0.55, 0.6, 0.65, 0.7};
    /** For vectors centered on the guides' mean: unrelated texts are near 0 there. */
    static final double[] CENTERED_FLOORS = {0.05, 0.1, 0.15, 0.2, 0.25, 0.3};
    static final double[] POINTS = {20, 30, 40, 60, 80};

    @Test
    void run(JenkinsRule j) throws Exception {
        for (String name : List.of("demo-ok", "demo-fail", "pipe-deploy", "prod-deploy")) {
            j.createFreeStyleProject(name);
        }
        String model = System.getProperty("majordome.search.embeddingModel");
        String url = System.getProperty("majordome.search.ollamaUrl", "http://127.0.0.1:11434");
        Semantic semantic = new Semantic(url, model);
        List<GuideFiles.Guide> guides = ExtensionList.lookupSingleton(BundledGuides.class).guides();
        List<String> corpus = GuideFiles.corpus();

        long t0 = System.nanoTime();
        List<float[]> docs = new ArrayList<>();
        for (int i = 0; i < guides.size(); i += Semantic.BATCH) {
            List<String> texts = guides.subList(i, Math.min(guides.size(), i + Semantic.BATCH)).stream()
                    .map(g -> "search_document: " + g.all()).toList();
            docs.addAll(semantic.embed(texts, Duration.ofMinutes(10)));
        }
        double indexSeconds = (System.nanoTime() - t0) / 1e9;

        int n = QUESTIONS.size();
        float[] mean = Semantic.mean(docs);
        double[][] words = new double[n][guides.size()];
        double[][] cos = new double[n][guides.size()];
        double[][] centered = new double[n][guides.size()];
        double[] threshold = new double[n];
        double[] latency = new double[n];
        for (int q = 0; q < n; q++) {
            String text = QUESTIONS.get(q).text();
            JenkinsDocs.Query query = JenkinsDocs.Query.of(text);
            Map<String, Double> weights = query.idf(corpus);
            long t = System.nanoTime();
            float[] v = semantic.embed(List.of("search_query: " + text), Duration.ofMinutes(1)).get(0);
            latency[q] = (System.nanoTime() - t) / 1e6;
            for (int g = 0; g < guides.size(); g++) {
                GuideFiles.Guide guide = guides.get(g);
                words[q][g] = query.score(guide.title(), guide.keywords(), guide.body(), w -> weights.getOrDefault(w, 1.0));
                cos[q][g] = Semantic.cosine(v, docs.get(g));
                centered[q][g] = Semantic.cosine(Semantic.minus(v, mean), Semantic.minus(docs.get(g), mean));
            }
            threshold[q] = Reference.namesJob(text) ? Reference.AUTO_THRESHOLD_WITH_JOB : Reference.AUTO_THRESHOLD;
        }

        StringBuilder md = new StringBuilder();
        md.append("# Semantic search: ").append(model).append("\n\n");
        double[] lat = latency.clone();
        Arrays.sort(lat);
        md.append(String.format(Locale.ROOT, "%d guides embedded in %.1f s; a question in %.0f ms (median), %.0f ms (max)%n%n",
                guides.size(), indexSeconds, lat[n / 2], lat[n - 1]));
        md.append("Paraphrases: right guide first / attached by the agent (top 2, score above the threshold). ")
                .append("Keywords: the same. Job questions: how many get a guide attached (should be 0).\n\n");
        md.append("Cosine alone, right guide first: paraphrases ").append(cosineTop(guides, cos, "paraphrase"))
                .append(", keywords ").append(cosineTop(guides, cos, "keyword")).append("; centered: paraphrases ")
                .append(cosineTop(guides, centered, "paraphrase")).append(", keywords ")
                .append(cosineTop(guides, centered, "keyword")).append("\n\n");
        md.append("| Floor | Points | Paraphrase top 1 | Paraphrase attached | Keyword top 1 | Keyword attached | Job questions with a guide |\n");
        md.append("|---|---|---|---|---|---|---|\n");
        md.append(row(guides, words, cos, threshold, 1, 0)).append(" ← words only\n");
        for (double f : FLOORS) {
            for (double p : POINTS) {
                md.append(row(guides, words, cos, threshold, f, p)).append('\n');
            }
        }
        md.append("\nCentered on the guides' mean vector:\n\n| Floor | Points | Paraphrase top 1 | Paraphrase attached | Keyword top 1 | Keyword attached | Job questions with a guide |\n|---|---|---|---|---|---|---|\n");
        for (double f : CENTERED_FLOORS) {
            for (double p : POINTS) {
                md.append(row(guides, words, centered, threshold, f, p))
                        .append(f == Semantic.FLOOR && p == Semantic.POINTS ? " ← current" : "").append('\n');
            }
        }

        md.append("\n## Each question\n\n| Kind | Question | Right guide: cosine, words | Best other guide: cosine | Best guide by words + current points (centered) |\n|---|---|---|---|---|\n");
        for (int q = 0; q < n; q++) {
            Q question = QUESTIONS.get(q);
            double rightCos = 0;
            double rightWords = 0;
            double otherCos = 0;
            String other = "";
            for (int g = 0; g < guides.size(); g++) {
                if (question.expected().contains(guides.get(g).id())) {
                    if (cos[q][g] > rightCos) {
                        rightCos = cos[q][g];
                        rightWords = words[q][g];
                    }
                } else if (cos[q][g] > otherCos) {
                    otherCos = cos[q][g];
                    other = guides.get(g).id();
                }
            }
            int best = 0;
            for (int g = 1; g < guides.size(); g++) {
                if (total(words, centered, q, g, Semantic.FLOOR, Semantic.POINTS) > total(words, centered, q, best, Semantic.FLOOR, Semantic.POINTS)) {
                    best = g;
                }
            }
            md.append(String.format(Locale.ROOT, "| %s | %s | %s | %.3f %s | %s %.1f |%n", question.kind(),
                    question.text().replace("|", "\\|"),
                    question.expected().isEmpty() ? "" : String.format(Locale.ROOT, "%.3f, %.1f", rightCos, rightWords),
                    otherCos, other, guides.get(best).id(), total(words, centered, q, best, Semantic.FLOOR, Semantic.POINTS)));
        }

        Path dir = Path.of("target", "benchmark");
        Files.createDirectories(dir);
        Path out = dir.resolve("search-" + model.replaceAll("[^A-Za-z0-9.]+", "_") + ".md");
        Files.writeString(out, md, StandardCharsets.UTF_8);
        System.out.println(md);
        System.out.println("[search benchmark] report: " + out.toAbsolutePath());
    }

    private static String cosineTop(List<GuideFiles.Guide> guides, double[][] cos, String kind) {
        int hits = 0;
        int count = 0;
        for (int q = 0; q < QUESTIONS.size(); q++) {
            if (!QUESTIONS.get(q).kind().equals(kind)) {
                continue;
            }
            count++;
            int best = 0;
            for (int g = 1; g < guides.size(); g++) {
                if (cos[q][g] > cos[q][best]) {
                    best = g;
                }
            }
            if (QUESTIONS.get(q).expected().contains(guides.get(best).id())) {
                hits++;
            }
        }
        return hits + "/" + count;
    }

    static double total(double[][] words, double[][] cos, int q, int g, double floor, double points) {
        double c = cos[q][g];
        return words[q][g] + (c <= floor ? 0 : (c - floor) * points);
    }

    private static String row(List<GuideFiles.Guide> guides, double[][] words, double[][] cos, double[] threshold,
            double floor, double points) {
        int[] top = new int[2];
        int[] attached = new int[2];
        int[] count = new int[2];
        int jobAttached = 0;
        for (int q = 0; q < QUESTIONS.size(); q++) {
            Q question = QUESTIONS.get(q);
            Integer[] order = new Integer[guides.size()];
            for (int g = 0; g < order.length; g++) {
                order[g] = g;
            }
            int qq = q;
            Arrays.sort(order, (a, b) -> Double.compare(total(words, cos, qq, b, floor, points), total(words, cos, qq, a, floor, points)));
            if (question.kind().equals("job")) {
                if (total(words, cos, q, order[0], floor, points) >= threshold[q]) {
                    jobAttached++;
                }
                continue;
            }
            int k = question.kind().equals("paraphrase") ? 0 : 1;
            count[k]++;
            if (question.expected().contains(guides.get(order[0]).id())) {
                top[k]++;
            }
            for (int r = 0; r < 2; r++) {
                if (question.expected().contains(guides.get(order[r]).id())
                        && total(words, cos, q, order[r], floor, points) >= threshold[q]) {
                    attached[k]++;
                    break;
                }
            }
        }
        return String.format(Locale.ROOT, "| %s | %s | %d/%d | %d/%d | %d/%d | %d/%d | %d |",
                points == 0 ? "-" : floor, points == 0 ? "-" : (int) points, top[0], count[0], attached[0], count[0],
                top[1], count[1], attached[1], count[1], jobAttached);
    }
}
