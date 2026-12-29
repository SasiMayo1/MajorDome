package io.jenkins.plugins.majordome.agent;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import java.util.List;

/**
 * The questions an empty chat offers, chosen by the page the user is on: someone new to Jenkins often
 * does not know what to ask, and a question about the build they are looking at is the most common one.
 * Each is a question the built-in tools answer, written with the job and build in it so the model needs
 * no guessing.
 */
public final class Suggestions {

    private Suggestions() {}

    /** Two or three questions for the page at {@code path}, in {@code lang} ("it" or "en"). */
    public static List<String> forPage(@CheckForNull String path, String lang) {
        boolean it = "it".equals(lang);
        PageContext.Page page = PageContext.resolve(path);
        if (page == null) {
            return it
                    ? List.of(
                            "Quali job stanno fallendo?",
                            "Come creo una pipeline per un progetto Maven?",
                            "Cos'è un agent e quale devo usare?")
                    : List.of(
                            "Which jobs are failing?",
                            "How do I create a pipeline for a Maven project?",
                            "What is an agent and which one should I use?");
        }
        Job<?, ?> job = page.job();
        String name = job.getFullName();
        Run<?, ?> run = page.run();
        if (run == null) {
            Run<?, ?> last = job.getLastCompletedBuild();
            boolean failing = last != null && last.getResult() != null && last.getResult().isWorseThan(Result.SUCCESS);
            return it
                    ? List.of(
                            failing ? "Perché è fallita l'ultima build di " + name + "?"
                                    : "Com'è andata l'ultima build di " + name + "?",
                            "Spiegami cosa fa il job " + name,
                            "Avvia una build di " + name)
                    : List.of(
                            failing ? "Why did the last build of " + name + " fail?"
                                    : "How did the last build of " + name + " go?",
                            "Explain what the job " + name + " does",
                            "Start a build of " + name);
        }
        String build = "#" + run.getNumber() + (it ? " di " : " of ") + name;
        if (run.isBuilding()) {
            return it
                    ? List.of("A che punto è la build " + build + "?", "Cosa è cambiato nella build " + build + "?")
                    : List.of("How far is build " + build + "?", "What changed in build " + build + "?");
        }
        Result result = run.getResult();
        if (result != null && result.isWorseThan(Result.SUCCESS)) {
            return it
                    ? List.of(
                            "Perché è fallita la build " + build + "?",
                            "Quali test sono falliti nella build " + build + "?",
                            "Cosa è cambiato nella build " + build + "?")
                    : List.of(
                            "Why did build " + build + " fail?",
                            "Which tests failed in build " + build + "?",
                            "What changed in build " + build + "?");
        }
        return it
                ? List.of("Cosa è cambiato nella build " + build + "?", "Quali artifact ha prodotto la build " + build + "?")
                : List.of("What changed in build " + build + "?", "Which artifacts did build " + build + " produce?");
    }
}
