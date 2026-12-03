package io.jenkins.plugins.majordome.tools.builtin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What an administrator script may touch, found by the plugin in its text, not told by the model: the summary
 * the confirmation card shows above the code. Approximate on purpose in one direction only: it may name a risk
 * that is not there, and says so when it finds none, since Groovy can always hide a call.
 */
final class ScriptRisks {

    private ScriptRisks() {}

    private static final Map<String, Pattern> RISKS = new LinkedHashMap<>();

    static {
        RISKS.put("reads or changes credentials or secrets", Pattern.compile(
                "(?i)credential|secret|password|passwd|token|privatekey|apikey|hudson\\.util\\.Secret"));
        RISKS.put("reads or writes files on the controller", Pattern.compile(
                "\\bnew\\s+File\\b|\\bFiles\\.|\\bPaths\\.|\\bFilePath\\b|getRootDir|getRootPath|\\.text\\b|"
                        + "readLines|withWriter|newWriter|\\bdeleteDir|JENKINS_HOME"));
        RISKS.put("uses the network", Pattern.compile(
                "(?i)\\bnew\\s+URL\\b|\\.toURL\\(|HttpClient|HttpURLConnection|Socket|https?://"));
        RISKS.put("runs processes", Pattern.compile(
                "\\.execute\\(|ProcessBuilder|Runtime\\.getRuntime|\\bLauncher\\b"));
        RISKS.put("changes security (users, permissions, realm)", Pattern.compile(
                "SecurityRealm|AuthorizationStrategy|\\bACL\\b|Permission|setSecurity|\\bUser\\.(get|current)|ApiToken"));
        RISKS.put("restarts or stops Jenkins", Pattern.compile(
                "(?i)restart|safeExit|doExit|System\\.exit|cleanUp\\(|doQuietDown|quietDown"));
        RISKS.put("deletes something", Pattern.compile("(?i)\\.delete|deleteBuild|wipe|purge|\\.remove\\(|removeAll"));
        RISKS.put("changes configuration or items", Pattern.compile(
                "\\.save\\(|\\.set[A-Z]\\w*\\(|updateByXml|doReload|\\.reload\\(|createProject|\\.addNode|removeNode|"
                        + "\\.disable\\(|\\.enable\\(|scheduleBuild|doBuild|\\.makeDisabled|\\.rename"));
        RISKS.put("loads code (classes, plugins, other scripts)", Pattern.compile(
                "(?i)classloader|Class\\.forName|evaluate\\(|GroovyShell|\\.parseClass|@Grab|uberClassLoader|PluginManager"));
    }

    static List<String> of(String script) {
        List<String> found = new ArrayList<>();
        RISKS.forEach((what, pattern) -> {
            if (pattern.matcher(script).find()) {
                found.add(what);
            }
        });
        return found;
    }

    /** The lines of the card above the code. */
    static String summary(String script) {
        List<String> found = of(script);
        if (found.isEmpty()) {
            return "Risks found by MajorDome: none recognized (the check reads the text and can miss a hidden call).";
        }
        return "Risks found by MajorDome: this script " + String.join("; ", found) + ".";
    }
}
