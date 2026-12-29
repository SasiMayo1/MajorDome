package io.jenkins.plugins.majordome.agent;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.knowledge.Reference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The cause and the fix of errors that MajorDome recognizes in the user's message by their text, written by
 * MajorDome itself above the model's reply. The reference already gave them to the model, and in the
 * benchmark the 3B still answered without them now and then, with fixes of its own (cleanWs() for Git's
 * "dubious ownership"). Only errors whose message leaves no doubt about the cause.
 */
final class KnownFixes {

    private KnownFixes() {}

    private static final Pattern DUBIOUS = Pattern.compile(
            "detected dubious ownership in repository at '?([^'\\s]+)'?");
    private static final Pattern MAJOR = Pattern.compile("unsupported class file major version (\\d{2})");

    /** The fixes for the errors quoted in {@code text}, in {@code language} (English when null or other). */
    static List<String> forText(String text, @CheckForNull String language) {
        boolean it = "Italian".equals(language);
        String lower = text.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();

        Matcher dubious = DUBIOUS.matcher(text);
        if (dubious.find()) {
            String dir = dubious.group(1);
            out.add(it
                    ? "Git rifiuta la cartella `" + dir + "` perché appartiene a un altro utente del sistema"
                            + " (`dubious ownership`). Sull'agent, come l'utente che esegue la build, aggiungila"
                            + " alle cartelle fidate: `git config --global --add safe.directory '" + dir + "'`;"
                            + " in alternativa, rendi quell'utente proprietario della cartella (`chown -R`)."
                    : "Git refuses the directory `" + dir + "` because it belongs to another user of the system"
                            + " (`dubious ownership`). On the agent, as the user that runs the build, add it to the"
                            + " trusted directories: `git config --global --add safe.directory '" + dir + "'`;"
                            + " or make that user the owner of the directory (`chown -R`).");
        }

        if (lower.contains("scripts not permitted to use")) {
            out.add(it
                    ? "Il sandbox Groovy di Jenkins ha bloccato questa chiamata. Un amministratore la approva in"
                            + " **Gestisci Jenkins → In-process Script Approval**; in alternativa, il codice va"
                            + " spostato in una shared library fidata."
                    : "Jenkins' Groovy sandbox blocked this call. An administrator approves it in"
                            + " **Manage Jenkins → In-process Script Approval**; or the code moves to a trusted"
                            + " shared library.");
        }

        if (lower.contains("no such dsl method")) {
            for (Map.Entry<String, String> missing : Reference.missingStepsIn(text).entrySet()) {
                String step = missing.getKey();
                String plugin = missing.getValue();
                out.add(it
                        ? "Lo step `" + step + "` è fornito dal plugin `" + plugin + "`, che su questo Jenkins non"
                                + " è installato (o è disattivato). Un amministratore lo installa in **Gestisci"
                                + " Jenkins → Plugin → Plugin disponibili**; il Jenkinsfile non va cambiato."
                        : "The step `" + step + "` comes from the plugin `" + plugin + "`, which is not installed"
                                + " on this Jenkins (or is disabled). An administrator installs it in **Manage"
                                + " Jenkins → Plugins → Available plugins**; the Jenkinsfile needs no change.");
            }
        }

        Matcher major = MAJOR.matcher(lower);
        if (major.find()) {
            int version = Integer.parseInt(major.group(1));
            if (version >= 49 && version <= 80) {
                int java = version - 44;
                out.add(it
                        ? "La versione di classe " + version + " è Java " + java + ": la build gira con Java " + java
                                + ", che lo strumento di build (Gradle, Groovy, un plugin) di quella versione non"
                                + " supporta ancora. Aggiorna il wrapper o lo strumento a una versione che supporta"
                                + " Java " + java + ", oppure esegui la build con il JDK più vecchio richiesto."
                        : "Class file version " + version + " is Java " + java + ": the build runs on Java " + java
                                + ", which that version of the build tool (Gradle, Groovy, a plugin) does not"
                                + " support yet. Upgrade the wrapper or the tool to a version that supports Java "
                                + java + ", or run the build on the older JDK it needs.");
            }
        }

        if (lower.contains("pkix path building failed") || lower.contains("unable to find valid certification path")) {
            out.add(it
                    ? "Java non si fida del certificato HTTPS del server (spesso un certificato aziendale o"
                            + " autofirmato). Importa il certificato della CA nel truststore del JDK che esegue la"
                            + " build: `keytool -importcert -cacerts -alias ca-aziendale -file ca.crt`; oppure"
                            + " indica un truststore con `-Djavax.net.ssl.trustStore=...`."
                    : "Java does not trust the server's HTTPS certificate (often a company or self-signed one)."
                            + " Import the CA certificate into the truststore of the JDK that runs the build:"
                            + " `keytool -importcert -cacerts -alias company-ca -file ca.crt`; or point to a"
                            + " truststore with `-Djavax.net.ssl.trustStore=...`.");
        }

        Matcher found = NPM_FOUND.matcher(text);
        Matcher peer = NPM_PEER.matcher(text);
        if (lower.contains("eresolve") && found.find() && peer.find()) {
            String installed = found.group(1);
            String wanted = peer.group(1) + "@" + peer.group(2);
            String from = peer.group(3);
            out.add(it
                    ? "`" + from + "` richiede `" + wanted + "` (peer dependency), ma il progetto usa `" + installed
                            + "`. Aggiorna `" + from + "` a una versione che supporta `" + installed + "`; come"
                            + " ripiego, `npm ci --legacy-peer-deps` ignora il conflitto."
                    : "`" + from + "` needs `" + wanted + "` (peer dependency), but the project uses `" + installed
                            + "`. Upgrade `" + from + "` to a version that supports `" + installed + "`; as a"
                            + " fallback, `npm ci --legacy-peer-deps` ignores the conflict.");
        }

        if (lower.contains("permission denied while trying to connect to the docker daemon socket")) {
            out.add(it
                    ? "L'utente che esegue la build sull'agent non può usare il socket di Docker"
                            + " (`/var/run/docker.sock`). Aggiungilo al gruppo `docker`"
                            + " (`sudo usermod -aG docker jenkins`) e riavvia l'agent: il gruppo vale solo per i"
                            + " processi avviati dopo."
                    : "The user that runs the build on the agent may not use the Docker socket"
                            + " (`/var/run/docker.sock`). Add it to the `docker` group"
                            + " (`sudo usermod -aG docker jenkins`) and restart the agent: the group only applies to"
                            + " processes started afterwards.");
        }

        if (lower.contains("externally-managed-environment")) {
            out.add(it
                    ? "Il Python di sistema (PEP 668) non permette `pip install` fuori da un ambiente virtuale. Nel"
                            + " Jenkinsfile crea un venv: `sh 'python3 -m venv .venv && . .venv/bin/activate && pip"
                            + " install -r requirements.txt'`; oppure usa un'immagine Docker di Python."
                    : "The system Python (PEP 668) does not allow `pip install` outside a virtual environment. In"
                            + " the Jenkinsfile, create a venv: `sh 'python3 -m venv .venv && . .venv/bin/activate &&"
                            + " pip install -r requirements.txt'`; or use a Python Docker image.");
        }
        return out;
    }

    private static final Pattern NPM_FOUND = Pattern.compile("Found: (\\S+@\\S+)");
    private static final Pattern NPM_PEER = Pattern.compile("peer (\\S+?)@\"([^\"]+)\" from (\\S+)");

    /** The opening of the reply for these fixes. */
    static String text(List<String> fixes, @CheckForNull String language) {
        String head = "Italian".equals(language) ? "🔎 **Errore riconosciuto**: " : "🔎 **Known error**: ";
        return head + String.join("\n\n" + head, fixes);
    }

    /** What the model is told about the opening, so that it adds to it instead of contradicting it. */
    static String note(List<String> fixes) {
        return "MajorDome has already shown the user, above your reply, the cause and the fix of the error in the"
                + " message: " + String.join(" ", fixes) + " Do not repeat it and never contradict it: add only"
                + " what helps with this case, briefly.";
    }
}
