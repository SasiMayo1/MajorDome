package io.jenkins.plugins.majordome.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Guides written as Markdown: {@code # Title}, then a {@code keywords:} line in English and Italian, then the
 * text. The format of the guides bundled with MajorDome, of downloaded knowledge packs and of the guides
 * administrators approved.
 */
public final class GuideFiles {

    private GuideFiles() {}

    /** One guide; {@code id} names it in the source of a search result. */
    public record Guide(String id, String title, String keywords, String body) {

        /** All its text, for embeddings and word statistics. */
        String all() {
            return title + "\n" + keywords + "\n" + body;
        }
    }

    public static Guide parse(String id, String text) {
        List<String> lines = text.lines().toList();
        if (lines.isEmpty()) {
            return new Guide(id, id, "", "");
        }
        String title = lines.get(0).replaceFirst("^#\\s*", "").trim();
        int start = 1;
        String keywords = "";
        if (lines.size() > 1 && lines.get(1).startsWith("keywords:")) {
            keywords = lines.get(1).substring("keywords:".length()).trim();
            start = 2;
        }
        String body = String.join("\n", lines.subList(start, lines.size())).strip();
        return new Guide(id, title, keywords, body);
    }

    /** The text of all guides: bundled, of the packs and approved. */
    static List<String> corpus() {
        List<String> all = new ArrayList<>();
        for (BundledGuides b : hudson.ExtensionList.lookup(BundledGuides.class)) {
            b.guides().forEach(g -> all.add(g.all()));
        }
        for (KnowledgePacks k : hudson.ExtensionList.lookup(KnowledgePacks.class)) {
            k.guides().forEach(g -> all.add(g.all()));
        }
        return all;
    }

    /** The text of a guide file, as {@link #parse} reads it. */
    public static String format(String title, String keywords, String body) {
        return "# " + title.strip() + "\nkeywords: " + keywords.strip() + "\n\n" + body.strip() + "\n";
    }

    /**
     * The guides that match {@code query}, best first: words (rarer words weigh more), plus how close their
     * meaning is when semantic search is on. {@code source} names where they come from.
     */
    static List<JenkinsDocs.Doc> search(List<Guide> guides, JenkinsDocs.Query query, int max, String source) {
        // Rare words weigh more, counted over every guide: a pack of one guide would weigh none.
        Map<String, Double> weights = query.idf(corpus());
        Semantic semantic = Semantic.get();
        float[] question = semantic == null ? null : semantic.question(query.text());
        List<JenkinsDocs.Doc> out = new ArrayList<>();
        for (Guide g : guides) {
            double score = query.score(g.title(), g.keywords(), g.body(), t -> weights.getOrDefault(t, 1.0));
            if (question != null) {
                score += semantic.boost(question, g.all());
            }
            if (score >= 3) {
                out.add(new JenkinsDocs.Doc(source + " '" + g.id() + "'", g.title(), g.body(), score, false));
            }
        }
        out.sort(Comparator.comparingDouble(JenkinsDocs.Doc::score).reversed());
        return out.size() > max ? out.subList(0, max) : out;
    }
}
