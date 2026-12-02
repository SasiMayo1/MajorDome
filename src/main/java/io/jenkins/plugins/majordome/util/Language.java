package io.jenkins.plugins.majordome.util;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Guesses the language of a chat message from common short words. Small models tend to answer in
 * English after reading English tool output, whatever the system prompt says, so the agent repeats
 * the user's language next to the data. A guess is only made when the evidence is clear.
 */
public final class Language {

    private Language() {}

    private static final Map<String, Set<String>> STOPWORDS = Map.of(
            "Italian", Set.of("il", "lo", "la", "gli", "le", "di", "da", "che", "è", "non", "per", "una", "un", "uno",
                    "della", "del", "dei", "delle", "nel", "nella", "sono", "con", "questa", "questo", "quale",
                    "quali", "ultima", "ultimo", "perché", "anche", "ho", "hai", "mi", "fai", "come", "cosa", "ci",
                    "sul", "sulla", "al", "alla", "puoi", "fallita", "fallito", "build"),
            "English", Set.of("the", "is", "was", "and", "of", "to", "that", "this", "it", "for", "with", "are",
                    "has", "have", "you", "do", "does", "why", "which", "what", "how", "last", "since", "please",
                    "can", "my", "me", "did", "failing", "failed", "a", "an", "start", "show"),
            "Spanish", Set.of("el", "los", "las", "de", "que", "es", "no", "por", "una", "un", "con", "esta", "este", "qué", "cuál", "último", "última", "ha", "puedes", "del"),
            "French", Set.of("le", "les", "la", "de", "des", "que", "est", "ne", "pas", "pour", "une", "un", "avec",
                    "cette", "ce", "pourquoi", "quel", "quelle", "dernier", "dernière", "du", "peux"),
            "German", Set.of("der", "die", "das", "und", "ist", "nicht", "für", "ein", "eine", "mit", "warum",
                    "welche", "welcher", "letzte", "letzten", "den", "dem", "von", "kannst", "bitte"));

    /**
     * The language of {@code text} (e.g. "Italian"), or null when no language clearly wins. "build"
     * counts for Italian on purpose: Italian users write it as an Italian noun ("questa build").
     */
    @CheckForNull
    public static String detect(String text) {
        String best = null;
        int bestScore = 0;
        int second = 0;
        String[] words = text.toLowerCase(Locale.ROOT).split("[^\\p{L}]+");
        for (Map.Entry<String, Set<String>> lang : STOPWORDS.entrySet()) {
            int score = 0;
            for (String w : words) {
                if (lang.getValue().contains(w)) {
                    score++;
                }
            }
            if (score > bestScore) {
                second = bestScore;
                bestScore = score;
                best = lang.getKey();
            } else if (score > second) {
                second = score;
            }
        }
        return bestScore >= 2 && bestScore > second ? best : null;
    }
}
