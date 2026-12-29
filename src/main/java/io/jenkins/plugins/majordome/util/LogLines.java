package io.jenkins.plugins.majordome.util;

import java.util.Locale;
import java.util.regex.Pattern;

/** Lines of build logs, compared across builds. */
public final class LogLines {

    private LogLines() {}

    private static final Pattern URL = Pattern.compile("[a-z]+://\\S+");
    private static final Pattern PATH = Pattern.compile("(?:[a-z]:)?[/\\\\][^\\s:'\"]+");
    private static final Pattern QUOTED = Pattern.compile("'[^']*'|\"[^\"]*\"");
    private static final Pattern HASH = Pattern.compile("\\b[0-9a-f]{7,}\\b");
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /**
     * {@code line} with what changes from one build to the next put aside: URLs, paths, quoted names, hashes,
     * numbers (times, durations, build numbers, ports). Two lines with the same signature say the same thing.
     */
    public static String signature(String line) {
        String s = line.toLowerCase(Locale.ROOT);
        s = URL.matcher(s).replaceAll("<url>");
        s = PATH.matcher(s).replaceAll("<path>");
        s = QUOTED.matcher(s).replaceAll("<name>");
        s = HASH.matcher(s).replaceAll("<hash>");
        s = DIGITS.matcher(s).replaceAll("#");
        return SPACES.matcher(s).replaceAll(" ").strip();
    }
}
