package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.Util;
import hudson.model.BuildableItem;
import hudson.model.Cause;
import hudson.model.Failure;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.TopLevelItem;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;
import jenkins.model.ModifiableTopLevelItemGroup;

/**
 * Creates a job as New Item does: a Pipeline (Jenkinsfile written here, or read from a Git repository), a
 * multibranch Pipeline on a Git repository, a freestyle job or a folder. No credentials: a private repository
 * gets them in Configure, where the user picks them. Needs Job/Create where the job goes.
 */
@Extension
public class CreateJobTool extends WriteTool {

    /** What a Git remote looks like: an https, ssh or scp-like URL, with nothing that could break the XML. */
    private static final Pattern GIT_URL = Pattern.compile("(https?|ssh|git)://[^\\s<>\"'&]+|[\\w.-]+@[\\w.-]+:[^\\s<>\"'&]+");
    private static final Pattern BRANCH = Pattern.compile("[\\w./*-]{1,100}");

    @Override
    public List<String> requestWords() {
        return List.of("crea", "crei", "creo", "create", "creating", "nuov", "new", "aggiung", "add", "fallo",
                "falla", "do it", "make");
    }

    @Override
    public String getName() {
        return "create_job";
    }

    @Override
    public String getDescription() {
        return "Create a new job: 'pipeline' (with a Jenkinsfile script, or one read from a Git repository),"
                + " 'multibranch' (one job per branch of a Git repository), 'freestyle' or 'folder'.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("name", "Name of the new job, without folders", true)
                .string("type", "pipeline, multibranch, freestyle or folder", true)
                .string("folder", "Full name of the folder to create it in; empty for the top level", false)
                .string("repository", "Git repository URL (needed for multibranch; for pipeline, reads its Jenkinsfile)", false)
                .string("branch", "Branch with the Jenkinsfile, for a pipeline from a repository (default main)", false)
                .string("script", "Jenkinsfile of a pipeline without repository", false)
                .build();
    }

    /** For users who may create jobs at the top level or in some folder; the others get the steps instead. */
    @Override
    public boolean isAvailable() {
        if (Jenkins.get().hasPermission(Item.CREATE)) {
            return true;
        }
        int scanned = 0;
        for (Item item : Jenkins.get().allItems(Item.class)) {
            if (item instanceof ModifiableTopLevelItemGroup && item.hasPermission(Item.CREATE)) {
                return true;
            }
            if (++scanned > 2000) {
                break;
            }
        }
        return false;
    }

    /** What is created where, checked. */
    record Plan(ModifiableTopLevelItemGroup parent, String name, String type, String repository, String branch,
            String script) {

        String where() {
            return parent instanceof Jenkins ? "" : " in folder '" + ((Item) parent).getFullName() + "'";
        }
    }

    static Plan plan(JsonNode args) throws ToolException {
        String name = Args.requireString(args, "name").trim();
        String type = Args.requireString(args, "type").trim().toLowerCase(Locale.ROOT).replace("-", "");
        String folder = Util.fixEmptyAndTrim(Args.optString(args, "folder"));
        String repository = Util.fixEmptyAndTrim(Args.optString(args, "repository"));
        String branch = Util.fixEmptyAndTrim(Args.optString(args, "branch"));
        String script = Util.fixEmptyAndTrim(Args.optString(args, "script"));

        ModifiableTopLevelItemGroup parent = parent(folder);
        ((hudson.security.AccessControlled) parent).checkPermission(Item.CREATE);
        try {
            Jenkins.checkGoodName(name);
        } catch (Failure e) {
            throw new ToolException("'" + name + "' cannot be a job name: " + e.getMessage());
        }
        if (((ItemGroup<?>) parent).getItem(name) != null) {
            throw new ToolException("'" + name + "' already exists" + (folder == null ? "" : " in '" + folder + "'"));
        }
        if (repository != null && !GIT_URL.matcher(repository).matches()) {
            throw new ToolException("'" + repository + "' is not a Git repository URL: ask the user for it");
        }
        if (branch != null && !BRANCH.matcher(branch).matches()) {
            throw new ToolException("'" + branch + "' is not a branch name");
        }
        switch (type) {
            case "pipeline" -> {
                need("workflow-job", "Pipeline");
                need("workflow-cps", "Pipeline: Groovy");
                if (repository != null) {
                    need("git", "Git");
                }
            }
            case "multibranch" -> {
                need("workflow-multibranch", "Pipeline: Multibranch");
                need("git", "Git");
                if (repository == null) {
                    throw new ToolException("A multibranch pipeline needs the URL of its Git repository: ask the user for it");
                }
            }
            case "folder" -> need("cloudbees-folder", "Folders");
            case "freestyle" -> { }
            default -> throw new ToolException("type must be pipeline, multibranch, freestyle or folder");
        }
        if ("pipeline".equals(type) && repository == null && script == null) {
            // An empty script fails its first build, and a 3B then could not fill it in: update_pipeline_script
            // needs a piece of the script to replace. A minimal Jenkinsfile runs, and has its place for steps.
            script = MINIMAL_SCRIPT;
        }
        return new Plan(parent, name, type, repository, branch == null ? "main" : branch, script);
    }

    /** The script of a new Pipeline nobody wrote one for: it runs, and shows where the steps go. */
    public static final String MINIMAL_SCRIPT = minimalScript("echo 'Hello from Jenkins'");

    /** A minimal declarative Jenkinsfile with {@code step} as its only step. */
    public static String minimalScript(String step) {
        return "pipeline {\n    agent any\n    stages {\n        stage('Hello') {\n            steps {\n"
                + "                " + step + "\n            }\n        }\n    }\n}\n";
    }

    /** {@code echo '…'} for {@code text}, quoted for Groovy. */
    public static String echo(String text) {
        return "echo '" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static ModifiableTopLevelItemGroup parent(String folder) throws ToolException {
        if (folder == null) {
            return Jenkins.get();
        }
        Item item = Jenkins.get().getItemByFullName(folder.replaceAll("^/+|/+$", ""));
        if (item instanceof ModifiableTopLevelItemGroup group) {
            return group;
        }
        throw new ToolException("Folder '" + folder + "' not found or not visible to you");
    }

    private static void need(String plugin, String title) throws ToolException {
        if (Jenkins.get().getPlugin(plugin) == null) {
            throw new ToolException("This needs the '" + title + "' plugin (" + plugin + "), which is not installed");
        }
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Plan p = plan(args);
        return switch (p.type()) {
            case "multibranch" -> "Create the multibranch pipeline '" + p.name() + "'" + p.where()
                    + ": one job for each branch of " + p.repository() + " that has a Jenkinsfile";
            case "pipeline" -> p.repository() != null
                    ? "Create the pipeline '" + p.name() + "'" + p.where() + " running the Jenkinsfile of branch "
                            + p.branch() + " of " + p.repository()
                    : "Create the pipeline '" + p.name() + "'" + p.where() + " with this script:\n" + p.script();
            case "folder" -> "Create the folder '" + p.name() + "'" + p.where();
            default -> "Create the freestyle job '" + p.name() + "'" + p.where();
        };
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Plan p = plan(args);
        TopLevelItem item = p.parent().createProjectFromXML(p.name(),
                new ByteArrayInputStream(xml(p).getBytes(StandardCharsets.UTF_8)));
        String extra = "";
        if (p.repository() != null && "multibranch".equals(p.type()) && item instanceof BuildableItem b) {
            b.scheduleBuild(0, new Cause.UserIdCause()); // scan the branches now
            extra = " Branches are being scanned now.";
        }
        if (p.repository() != null) {
            extra += " If the repository is private, add its credentials in Configure.";
        }
        return "Created '" + item.getFullName() + "'." + extra;
    }

    /** The config.xml Jenkins would write for a new job of this kind with only these settings. */
    static String xml(Plan p) {
        String repo = p.repository() == null ? "" : Util.xmlEscape(p.repository());
        return switch (p.type()) {
            case "folder" -> "<com.cloudbees.hudson.plugins.folder.Folder/>";
            case "freestyle" -> "<project><builders/><publishers/><buildWrappers/></project>";
            case "multibranch" -> "<org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject>"
                    + "<sources class=\"jenkins.branch.MultiBranchProject$BranchSourceList\"><data>"
                    + "<jenkins.branch.BranchSource><source class=\"jenkins.plugins.git.GitSCMSource\">"
                    + "<id>" + UUID.randomUUID() + "</id><remote>" + repo + "</remote>"
                    + "<traits><jenkins.plugins.git.traits.BranchDiscoveryTrait/></traits>"
                    + "</source></jenkins.branch.BranchSource></data>"
                    + "<owner class=\"org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject\" reference=\"../..\"/>"
                    + "</sources>"
                    + "<factory class=\"org.jenkinsci.plugins.workflow.multibranch.WorkflowBranchProjectFactory\">"
                    + "<owner class=\"org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject\" reference=\"../..\"/>"
                    + "<scriptPath>Jenkinsfile</scriptPath></factory>"
                    + "</org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject>";
            default -> p.repository() != null
                    ? "<flow-definition><definition class=\"org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition\">"
                            + "<scm class=\"hudson.plugins.git.GitSCM\"><configVersion>2</configVersion>"
                            + "<userRemoteConfigs><hudson.plugins.git.UserRemoteConfig><url>" + repo
                            + "</url></hudson.plugins.git.UserRemoteConfig></userRemoteConfigs>"
                            + "<branches><hudson.plugins.git.BranchSpec><name>*/" + Util.xmlEscape(p.branch())
                            + "</name></hudson.plugins.git.BranchSpec></branches></scm>"
                            + "<scriptPath>Jenkinsfile</scriptPath><lightweight>true</lightweight></definition>"
                            + "</flow-definition>"
                    : "<flow-definition><definition class=\"org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition\">"
                            + "<script>" + Util.xmlEscape(p.script() == null ? "" : p.script()) + "</script>"
                            + "<sandbox>true</sandbox></definition></flow-definition>";
        };
    }
}
