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
                    "sul", "sulla", "al", "alla", "puoi", "fallita", "fallito", "errore", "significa", "spieghi",
                    "spiega", "dimmi", "aiutami", "perchè", "questi", "queste", "va", "bene", "così", "dentro",
                    "uso", "devo", "mio", "mia",
                    // Short questions about a job: "Perché demo-fail fallisce?" had one word above.
                    "fallisce", "falliscono", "falliti", "fallite", "rotto", "rotta", "funziona", "andata",
                    "andato", "successo", "lenta", "lento", "bloccata", "bloccato",
                    // Short replies and requests: "sì vai", "grazie", "spiegami".
                    "sì", "si", "vai", "procedi", "grazie", "ciao", "allora", "adesso", "ora", "qui", "dove",
                    "quando", "chi", "quanto", "quanti", "quante", "spiegami", "mostrami", "controlla", "guarda",
                    "dammi", "tutti", "tutte", "ancora", "sempre", "poi", "ma", "nessun", "nessuna", "sto", "sei",
                    "stata", "stato", "fatto", "fare", "motivo"),
            // No "a": Italian has it too ("vai a vedere"). No "fail" or "error": they are in job names.
            "English", Set.of("the", "is", "was", "and", "of", "to", "that", "this", "it", "for", "with", "are",
                    "has", "have", "you", "do", "does", "why", "which", "what", "how", "last", "since", "please",
                    "can", "my", "me", "did", "failing", "failed", "an", "start", "show",
                    "explain", "tell", "give", "there", "any", "not", "where", "when", "who", "will", "would",
                    "could", "should", "be", "on", "at", "from", "about", "all", "yes", "thanks", "hello", "go",
                    "get", "let", "been", "were", "doesn", "didn", "isn", "wasn", "don", "its", "after", "before",
                    "now", "still", "again", "into", "our", "your", "we", "reason", "broke", "happened", "wrong"),
            "Spanish", Set.of("el", "los", "las", "de", "que", "es", "no", "por", "una", "un", "con", "esta", "este", "qué", "cuál", "último", "última", "ha", "puedes", "del"),
            "French", Set.of("le", "les", "la", "de", "des", "que", "est", "ne", "pas", "pour", "une", "un", "avec",
                    "cette", "ce", "pourquoi", "quel", "quelle", "dernier", "dernière", "du", "peux"),
            "German", Set.of("der", "die", "das", "und", "ist", "nicht", "für", "ein", "eine", "mit", "warum",
                    "welche", "welcher", "letzte", "letzten", "den", "dem", "von", "kannst", "bitte"));

    /**
     * Spanish words that small models (qwen2.5:3b above all) slip into Italian replies, with the Italian
     * word. Only words that are not Italian too, or almost never are ("para", "pero").
     */
    private static final Map<String, String> SPANISH_SLIPS = Map.ofEntries(
            Map.entry("para", "per"), Map.entry("el", "il"), Map.entry("los", "i"),
            Map.entry("podrías", "potresti"), Map.entry("podrias", "potresti"), Map.entry("podrresti", "potresti"),
            Map.entry("podresti", "potresti"), Map.entry("podría", "potrebbe"), Map.entry("podria", "potrebbe"),
            Map.entry("podemos", "possiamo"), Map.entry("puedes", "puoi"), Map.entry("puede", "può"),
            Map.entry("también", "anche"), Map.entry("ahora", "ora"), Map.entry("aquí", "qui"),
            Map.entry("gracias", "grazie"), Map.entry("está", "è"), Map.entry("muy", "molto"),
            Map.entry("pero", "però"), Map.entry("estoy", "sto"), Map.entry("tengo", "ho"),
            Map.entry("cómo", "come"), Map.entry("qué", "che"), Map.entry("necesitas", "ti serve"),
            Map.entry("hasta", "fino a"), Map.entry("desde", "da"), Map.entry("usted", "lei"),
            Map.entry("ejemplo", "esempio"), Map.entry("cuando", "quando"), Map.entry("esta", "questa"),
            Map.entry("este", "questo"), Map.entry("estos", "questi"), Map.entry("estas", "queste"),
            Map.entry("como", "come"));

    private static final java.util.regex.Pattern WORD = java.util.regex.Pattern.compile("\\p{L}+");

    /**
     * {@code text}, an Italian reply, with the Spanish words of {@link #SPANISH_SLIPS} replaced by the Italian
     * ones. A leading "Para," that only opens the reply is dropped. Code (fenced blocks and inline
     * {@code `code`}) is left as it is. The real cure is a model that does not mix them up; this keeps the
     * replies readable meanwhile.
     */
    public static String withoutSpanishSlips(String text) {
        StringBuilder out = new StringBuilder();
        boolean inFence = false;
        String[] lines = text.split("\n", -1);
        for (int l = 0; l < lines.length; l++) {
            String line = lines[l];
            if (line.strip().startsWith("```")) {
                inFence = !inFence;
            } else if (!inFence) {
                line = fixLine(line);
            }
            out.append(line);
            if (l < lines.length - 1) {
                out.append('\n');
            }
        }
        String fixed = out.toString();
        // "Para, sto cercando…": an opening word with no meaning in Italian.
        java.util.regex.Matcher opening = java.util.regex.Pattern.compile("^(\\s*)(?:Per|Para),\\s+(\\p{L})").matcher(fixed);
        if (opening.find() && text.stripLeading().startsWith("Para,")) {
            fixed = opening.group(1) + opening.group(2).toUpperCase(Locale.ROOT) + fixed.substring(opening.end());
        }
        return fixed;
    }

    private static String fixLine(String line) {
        StringBuilder out = new StringBuilder();
        String[] parts = line.split("`", -1); // odd parts are inline code
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                out.append('`');
            }
            out.append(i % 2 != 0 && i < parts.length - 1 ? parts[i] : fixWords(parts[i]));
        }
        return out.toString();
    }

    private static String fixWords(String s) {
        java.util.regex.Matcher m = WORD.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String word = m.group();
            String italian = SPANISH_SLIPS.get(word.toLowerCase(Locale.ROOT));
            if (italian != null && (partOfName(s, m.start() - 1) || partOfName(s, m.end()))) {
                italian = null; // a job, host or file name: como-server, para/deploy, el.yaml
            }
            if (italian != null && Character.isUpperCase(word.charAt(0))) {
                italian = Character.toUpperCase(italian.charAt(0)) + italian.substring(1);
            }
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(italian == null ? word : italian));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Whether the character at {@code i} joins a word into a name ("-", "_", "/", ".", ":", "@", a digit). */
    private static boolean partOfName(String s, int i) {
        if (i < 0 || i >= s.length()) {
            return false;
        }
        char c = s.charAt(i);
        // "." ends sentences too: it joins only when a letter or digit follows ("el.yaml", not "è el.").
        if (c == '.' || c == ':') {
            return i + 1 < s.length() && Character.isLetterOrDigit(s.charAt(i + 1))
                    && i > 0 && Character.isLetterOrDigit(s.charAt(i - 1));
        }
        return c == '-' || c == '_' || c == '/' || c == '@' || Character.isDigit(c);
    }

    /** Lines of a pasted log, stack trace or command output rather than the user's own words. */
    private static final java.util.regex.Pattern MACHINE_LINE = java.util.regex.Pattern.compile(
            // "[ERROR] Failed to execute goal…" (Maven), "npm ERR!", "SunCertPathBuilderException: …".
            "^\\s*(\\[?\\d{1,4}[-:/.]\\d{1,2}|at\\s|Caused by|Suppressed:|\\.\\.\\.|[>$#+]\\s|\\[?[A-Z]{3,}[:\\]]|\\{|<"
                    + "|npm ERR!)"
                    + "|\\w*Exception[:(]|\\b(Error|fatal|stderr|stdout)\\b[:(]|[\\w$]+\\.[\\w$]+\\.[\\w$]+\\(|\\S+\\.java:\\d+"
                    + "|\\s--[a-z][\\w-]+");

    /**
     * The words the user wrote, without what they pasted: code blocks and lines that look like a log, a stack
     * trace or command output. A question followed by an English log is still a question in Italian.
     */
    public static String userWords(String text) {
        String[] lines = text.split("\n");
        boolean[] pasted = new boolean[lines.length];
        boolean inFence = false;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].strip().startsWith("```")) {
                inFence = !inFence;
                pasted[i] = true;
            } else {
                pasted[i] = inFence || MACHINE_LINE.matcher(lines[i]).find();
            }
        }
        // A line between two log lines belongs to the log ("To add an exception for this directory, call:").
        int first = -1;
        int last = -1;
        for (int i = 0; i < lines.length; i++) {
            if (pasted[i]) {
                first = first < 0 ? i : first;
                last = i;
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (!pasted[i] && (i < first || i > last || first < 0)) {
                out.append(lines[i]).append('\n');
            }
        }
        return out.toString();
    }

    /**
     * The language of {@code text} (e.g. "Italian"), or null when no language clearly wins. "build"
     * counts for no language: Italians write it too ("questa build"), and "build app" is English. Names
     * (release-start, team/app, #3, v1.2) count for no language. Two words decide; in a message of a few
     * words, one word decides when no other language has any ("explain this", "sì vai").
     */
    /** Up to this many words, one word of a single language is enough. */
    private static final int SHORT_MESSAGE_WORDS = 4;

    @CheckForNull
    public static String detect(String text) {
        String best = null;
        int bestScore = 0;
        int second = 0;
        String[] words = text.toLowerCase(Locale.ROOT).replaceAll("\\S*(\\p{L}[-_/.]\\p{L}|\\d|#)\\S*", " ").strip()
                .split("[^\\p{L}]+");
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
        int count = 0;
        for (String w : words) {
            count += w.isEmpty() ? 0 : 1;
        }
        boolean shortAndClear = count <= SHORT_MESSAGE_WORDS && bestScore == 1 && second == 0;
        return bestScore >= 2 && bestScore > second || shortAndClear ? best : null;
    }
}
