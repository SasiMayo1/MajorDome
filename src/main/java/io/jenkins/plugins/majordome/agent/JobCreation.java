package io.jenkins.plugins.majordome.agent;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Requests to create a job, answered by MajorDome itself: no tool creates jobs yet. Given such a request a 3B
 * model proposed another change in its place (taking the built-in node offline), then invented the steps (a
 * "Test URL field"), and answered "create it yourself" with the same text. The steps below are Jenkins' own.
 */
final class JobCreation {

    private JobCreation() {}

    /** A request to create something: Italian and English, including "crealo tu". */
    private static final Pattern CREATE = Pattern.compile(
            "(?<![\\p{L}])(crea|crei|creare|creami|crealo|creala|creali|creamelo|creamela|creo|create|creating)"
                    + "(?![\\p{L}])|(?<![\\p{L}])(nuov[oa]|new) (job|pipeline|progetto|cartella|folder)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** "crealo tu", "fallo tu", "do it": the object is in the assistant's previous reply. */
    private static final Pattern PRONOUN = Pattern.compile(
            "(?<![\\p{L}])(crealo|creala|creali|creamelo|creamela|fallo|falla|do it|create it)(?![\\p{L}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern JOB = Pattern.compile(
            "(?<![\\p{L}])(job|pipeline|multibranch|multi-branch|progetto|project|freestyle|folder|cartella|item|elemento)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Words of a request to write code ("create a pipeline with two stages"): that is a Jenkinsfile, not a job. */
    private static final Pattern CODE = Pattern.compile(
            "(?i)stage|step|jenkinsfile|script|codice|code|groovy|esempio|example|sintassi|syntax");

    private static final Pattern NAME = Pattern.compile(
            "(?:nome|chiamat[oa]|named|called|name)\\s+[\"'`«]?([\\p{L}\\p{N}][\\p{L}\\p{N}_.\\-/]*)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern URL = Pattern.compile("(https?://|git@|ssh://)\\S+");

    /** The reply to a request to create a job, or null when {@code userWords} is not one. */
    @CheckForNull
    static String reply(String userWords, String lastReply, @CheckForNull String language) {
        String words = userWords.strip();
        if (!CREATE.matcher(words).find() && !PRONOUN.matcher(words).find() || CODE.matcher(words).find()) {
            return null;
        }
        String about;
        if (JOB.matcher(words).find()) {
            about = words;
        } else if (PRONOUN.matcher(words).find() && words.length() < 60 && JOB.matcher(lastReply).find()
                && (CREATE.matcher(lastReply).find() || lastReply.contains(MARK_IT) || lastReply.contains(MARK_EN))) {
            about = words + "\n" + lastReply; // "crealo tu", after a reply about creating a job
        } else {
            return null;
        }
        String lower = about.toLowerCase(Locale.ROOT);
        String type = lower.contains("multibranch") || lower.contains("multi-branch") ? "multibranch"
                : lower.contains("freestyle") ? "freestyle"
                : lower.contains("folder") || lower.contains("cartella") ? "folder"
                : lower.contains("pipeline") ? "pipeline" : "any";
        Matcher n = NAME.matcher(words);
        String name = n.find() ? n.group(1) : null;
        Matcher u = URL.matcher(words);
        String url = u.find() ? u.group() : null;
        return "Italian".equals(language) ? italian(type, name, url) : english(type, name, url);
    }

    /** Opening words of the replies, to recognize them in the next turn. */
    static final String MARK_IT = "Non posso creare job";
    static final String MARK_EN = "I cannot create jobs";

    private static String italian(String type, @CheckForNull String name, @CheckForNull String url) {
        StringBuilder sb = new StringBuilder(MARK_IT).append(": per ora MajorDome non ha uno strumento per farlo, e"
                + " non uso altre azioni al suo posto. Puoi crearlo tu in un minuto:\n\n");
        String n = name == null ? "un nome" : "il nome `" + name + "`";
        String repo = url == null ? "l'URL del repository Git" : "l'URL `" + url + "`";
        switch (type) {
            case "multibranch" -> sb.append("1. Nella dashboard, **Nuovo elemento** (*New Item*).\n")
                    .append("2. Scrivi ").append(n).append(", scegli **Multibranch Pipeline** e premi OK.\n")
                    .append("3. In **Branch Sources → Add source** scegli Git (o GitHub, GitLab, Bitbucket se hai il"
                            + " plugin), inserisci ").append(repo).append(" e le credenziali, se servono.\n")
                    .append("4. In **Build Configuration** lascia *by Jenkinsfile*, con Script Path `Jenkinsfile`.\n")
                    .append("5. Facoltativo: in **Scan Multibranch Pipeline Triggers** attiva *Periodically if not"
                            + " otherwise run* (es. 1 ora), oppure configura un webhook.\n")
                    .append("6. **Save**: Jenkins scansiona il repository e crea un job per ogni branch che"
                            + " contiene un `Jenkinsfile`.\n\n")
                    .append("Ogni branch deve avere il suo `Jenkinsfile`. Il più semplice:\n\n")
                    .append(JENKINSFILE);
            case "pipeline" -> sb.append("1. Nella dashboard, **Nuovo elemento** (*New Item*).\n")
                    .append("2. Scrivi ").append(n).append(", scegli **Pipeline** e premi OK.\n")
                    .append("3. Nella sezione **Pipeline**, *Definition*: **Pipeline script from SCM** → Git, ")
                    .append(repo).append(", credenziali, branch (es. `*/main`) e Script Path `Jenkinsfile`.")
                    .append(" Oppure **Pipeline script**, per incollare il codice direttamente.\n")
                    .append("4. **Save**, poi **Build Now**.\n\nUn `Jenkinsfile` minimo:\n\n").append(JENKINSFILE);
            case "freestyle" -> sb.append("1. Nella dashboard, **Nuovo elemento** (*New Item*).\n")
                    .append("2. Scrivi ").append(n).append(", scegli **Freestyle project** e premi OK.\n")
                    .append("3. In **Source Code Management** scegli Git e inserisci ").append(repo).append(".\n")
                    .append("4. In **Build Steps → Add build step** scegli *Execute shell* (o *Execute Windows batch"
                            + " command*) e scrivi i comandi.\n")
                    .append("5. **Save**, poi **Build Now**.\n");
            case "folder" -> sb.append("1. Nella dashboard, **Nuovo elemento** (*New Item*).\n")
                    .append("2. Scrivi ").append(n).append(", scegli **Folder** e premi OK.\n")
                    .append("3. **Save**. I job creati dentro la cartella hanno il nome `cartella/job`.\n");
            default -> sb.append("1. Nella dashboard, **Nuovo elemento** (*New Item*).\n")
                    .append("2. Scrivi ").append(n).append(" e scegli il tipo: **Pipeline** (un Jenkinsfile),"
                            + " **Multibranch Pipeline** (un job per ogni branch di un repository), **Freestyle"
                            + " project** (passi configurati dall'interfaccia) o **Folder**. Premi OK.\n")
                    .append("3. Configura il job e premi **Save**.\n\nDimmi il tipo e ti do i passi precisi.\n");
        }
        return sb.append("\nCreare job da qui è in programma: sarà una proposta che confermi tu, come le altre"
                + " modifiche.").toString();
    }

    private static String english(String type, @CheckForNull String name, @CheckForNull String url) {
        StringBuilder sb = new StringBuilder(MARK_EN).append(": MajorDome has no tool for that yet, and I do not"
                + " use other actions in its place. You can create it in a minute:\n\n");
        String n = name == null ? "a name" : "the name `" + name + "`";
        String repo = url == null ? "the URL of the Git repository" : "the URL `" + url + "`";
        switch (type) {
            case "multibranch" -> sb.append("1. On the dashboard, **New Item**.\n")
                    .append("2. Enter ").append(n).append(", choose **Multibranch Pipeline** and click OK.\n")
                    .append("3. In **Branch Sources → Add source** choose Git (or GitHub, GitLab, Bitbucket with"
                            + " their plugin), enter ").append(repo).append(" and the credentials, if needed.\n")
                    .append("4. In **Build Configuration** keep *by Jenkinsfile*, Script Path `Jenkinsfile`.\n")
                    .append("5. Optional: in **Scan Multibranch Pipeline Triggers** enable *Periodically if not"
                            + " otherwise run* (e.g. 1 hour), or set up a webhook.\n")
                    .append("6. **Save**: Jenkins scans the repository and creates a job for each branch that"
                            + " has a `Jenkinsfile`.\n\n")
                    .append("Each branch needs its own `Jenkinsfile`. The simplest one:\n\n").append(JENKINSFILE);
            case "pipeline" -> sb.append("1. On the dashboard, **New Item**.\n")
                    .append("2. Enter ").append(n).append(", choose **Pipeline** and click OK.\n")
                    .append("3. In the **Pipeline** section, *Definition*: **Pipeline script from SCM** → Git, ")
                    .append(repo).append(", credentials, branch (e.g. `*/main`) and Script Path `Jenkinsfile`.")
                    .append(" Or **Pipeline script**, to paste the code directly.\n")
                    .append("4. **Save**, then **Build Now**.\n\nA minimal `Jenkinsfile`:\n\n").append(JENKINSFILE);
            case "freestyle" -> sb.append("1. On the dashboard, **New Item**.\n")
                    .append("2. Enter ").append(n).append(", choose **Freestyle project** and click OK.\n")
                    .append("3. In **Source Code Management** choose Git and enter ").append(repo).append(".\n")
                    .append("4. In **Build Steps → Add build step** choose *Execute shell* (or *Execute Windows"
                            + " batch command*) and write the commands.\n")
                    .append("5. **Save**, then **Build Now**.\n");
            case "folder" -> sb.append("1. On the dashboard, **New Item**.\n")
                    .append("2. Enter ").append(n).append(", choose **Folder** and click OK.\n")
                    .append("3. **Save**. Jobs created inside it are named `folder/job`.\n");
            default -> sb.append("1. On the dashboard, **New Item**.\n")
                    .append("2. Enter ").append(n).append(" and choose the type: **Pipeline** (a Jenkinsfile),"
                            + " **Multibranch Pipeline** (a job for each branch of a repository), **Freestyle"
                            + " project** (steps set in the UI) or **Folder**. Click OK.\n")
                    .append("3. Configure the job and click **Save**.\n\nTell me the type and I will give you the"
                            + " exact steps.\n");
        }
        return sb.append("\nCreating jobs from here is planned: it will be a proposal that you confirm, like the"
                + " other changes.").toString();
    }

    private static final String JENKINSFILE = "```groovy\npipeline {\n    agent any\n    stages {\n"
            + "        stage('Build') {\n            steps {\n                echo 'Hello from Jenkins'\n"
            + "            }\n        }\n    }\n}\n```\n";
}
