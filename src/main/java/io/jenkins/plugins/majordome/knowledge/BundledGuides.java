package io.jenkins.plugins.majordome.knowledge;

import hudson.Extension;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Short guides on Jenkins written for the assistant, bundled with the plugin in {@code knowledge/*.md} and
 * listed in {@code knowledge/index.txt}. Each starts with {@code # Title} and a {@code keywords:} line in
 * English and Italian, so that a question in either language finds it.
 */
@Extension
public class BundledGuides implements JenkinsDocs {

    private static final Logger LOGGER = Logger.getLogger(BundledGuides.class.getName());

    record Guide(String id, String title, String keywords, String body) {}

    private volatile List<Guide> guides;

    List<Guide> guides() {
        List<Guide> g = guides;
        if (g == null) {
            g = load();
            guides = g;
        }
        return g;
    }

    @Override
    public List<Doc> search(Query query, int max) {
        List<Guide> all = guides();
        // A word found in many guides ("pipeline", "build") tells less than a rare one ("credenziali").
        java.util.Map<String, Double> weights =
                query.idf(all.stream().map(g -> g.title() + " " + g.keywords() + " " + g.body()).toList());
        List<Doc> out = new ArrayList<>();
        for (Guide g : all) {
            double score = query.score(g.title(), g.keywords(), g.body(), t -> weights.getOrDefault(t, 1.0));
            if (score >= 3) {
                out.add(new Doc("MajorDome guide '" + g.id() + "'", g.title(), g.body(), score, false));
            }
        }
        out.sort(Comparator.comparingDouble(Doc::score).reversed());
        return out.size() > max ? out.subList(0, max) : out;
    }

    private static List<Guide> load() {
        List<Guide> out = new ArrayList<>();
        for (String id : lines("index.txt")) {
            if (id.isBlank() || id.startsWith("#")) {
                continue;
            }
            List<String> lines = lines(id.trim() + ".md");
            if (lines.isEmpty()) {
                LOGGER.warning("MajorDome guide " + id + " is listed but missing");
                continue;
            }
            String title = lines.get(0).replaceFirst("^#\\s*", "").trim();
            int start = 1;
            String keywords = "";
            if (lines.size() > 1 && lines.get(1).startsWith("keywords:")) {
                keywords = lines.get(1).substring("keywords:".length()).trim();
                start = 2;
            }
            String body = String.join("\n", lines.subList(start, lines.size())).strip();
            out.add(new Guide(id.trim(), title, keywords, body));
        }
        return List.copyOf(out);
    }

    private static List<String> lines(String name) {
        List<String> out = new ArrayList<>();
        try (InputStream in = BundledGuides.class.getResourceAsStream("guides/" + name)) {
            if (in == null) {
                return out;
            }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Cannot read MajorDome guide " + name, e);
        }
        return out;
    }
}
