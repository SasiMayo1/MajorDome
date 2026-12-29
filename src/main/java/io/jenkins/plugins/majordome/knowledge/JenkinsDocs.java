package io.jenkins.plugins.majordome.knowledge;

import hudson.ExtensionList;
import hudson.ExtensionPoint;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A source of Jenkins reference text that the assistant can search: the guides bundled with MajorDome, the
 * Pipeline steps installed on this controller, or anything another plugin contributes with
 * {@code @Extension}. Small models know little Jenkins and invent syntax; reading the reference first keeps
 * their answers right.
 */
public interface JenkinsDocs extends ExtensionPoint {

    /** One piece of reference text. {@code score} orders the results of all sources. */
    record Doc(String source, String title, String text, double score, boolean exact) {}

    /** The documents that match {@code query}, best first, at most {@code max}. */
    List<Doc> search(Query query, int max);

    static ExtensionList<JenkinsDocs> all() {
        return ExtensionList.lookup(JenkinsDocs.class);
    }

    /** The words of a search, lowercase, without the most common English and Italian words. */
    record Query(String text, Set<String> terms) {

        // Set.copyOf: some words ("i", "in") are in both lists.
        private static final Set<String> STOP = Set.copyOf(List.of(
                // English
                "a", "an", "the", "is", "are", "was", "be", "to", "of", "in", "on", "for", "with", "and", "or",
                "how", "do", "does", "can", "i", "my", "me", "what", "why", "when", "which", "it", "this", "that",
                "use", "using", "jenkins", "please", "about", "from", "into", "should", "there", "get",
                // Italian
                "il", "lo", "la", "i", "gli", "le", "un", "uno", "una", "di", "da", "del", "della", "dei", "delle",
                "nel", "nella", "in", "con", "su", "per", "tra", "e", "o", "come", "cosa", "che", "perché",
                "perche", "quale", "quali", "mi", "si", "posso", "faccio", "fare", "è", "non", "al", "alla", "ai"));

        public static Query of(String text) {
            Set<String> terms = new LinkedHashSet<>();
            for (String w : words(text)) {
                if (w.length() >= 2 && !STOP.contains(w)) {
                    terms.add(w);
                }
            }
            return new Query(text, terms);
        }

        /** Lowercase words; keeps characters that are part of identifiers ({@code withCredentials}, {@code H/5}). */
        public static List<String> words(String text) {
            List<String> out = new ArrayList<>();
            for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}_$.-]+")) {
                String t = w.replaceAll("^[.-]+|[.-]+$", "");
                if (!t.isEmpty()) {
                    out.add(t);
                }
            }
            return out;
        }

        /**
         * How well a document matches: each query term found in the title or keywords counts 3, in the body 1
         * (at most 3 times). A term counts also when it is a prefix of a word, so "credential" finds
         * "credentials" and "pipelin" finds "pipeline".
         */
        public double score(String title, String keywords, String body) {
            return score(title, keywords, body, term -> 1.0);
        }

        /** As {@link #score(String, String, String)}, with each term's points multiplied by {@code weight}. */
        public double score(String title, String keywords, String body, java.util.function.ToDoubleFunction<String> weight) {
            List<String> head = words(title + " " + keywords);
            List<String> text = words(body);
            double score = 0;
            for (String term : terms) {
                score += weight.applyAsDouble(term) * termScore(term, head, text);
            }
            return score;
        }

        static double termScore(String term, List<String> head, List<String> text) {
            double s = head.stream().anyMatch(w -> matches(w, term)) ? 3 : 0;
            return s + text.stream().filter(w -> matches(w, term)).limit(3).count();
        }

        /** Whether {@code term} occurs in the text at all. */
        public boolean occurs(String term, String all) {
            return words(all).stream().anyMatch(w -> matches(w, term));
        }

        /**
         * Inverse document frequency of each term over {@code documents} (each the whole text of one
         * document): a word found in many of them ("build", "pipeline") tells less than a rare one
         * ("credenziali", "cron").
         */
        public java.util.Map<String, Double> idf(List<String> documents) {
            java.util.Map<String, Double> weights = new java.util.HashMap<>();
            List<List<String>> words = documents.stream().map(Query::words).toList();
            for (String term : terms) {
                long df = words.stream().filter(ws -> ws.stream().anyMatch(w -> matches(w, term))).count();
                weights.put(term, Math.log((documents.size() + 1.0) / (df + 0.5)));
            }
            return weights;
        }

        private static boolean matches(String word, String term) {
            return word.equals(term) || (term.length() >= 4 && word.startsWith(term))
                    || (word.length() >= 4 && term.startsWith(word) && term.length() - word.length() <= 3);
        }
    }
}
