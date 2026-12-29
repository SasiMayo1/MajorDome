package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.PluginWrapper;
import hudson.model.UpdateSite;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.tools.ToolException;
import io.jenkins.plugins.majordome.tools.WriteTool;
import java.util.List;
import jenkins.model.Jenkins;

/**
 * Downloads the update of one installed plugin, as Manage Jenkins → Plugins → Updates does. The new version
 * is used after the next restart, which stays the administrator's call. Administrators only.
 */
@Extension
public class UpdatePluginTool extends WriteTool {

    @Override
    public boolean isRisky() {
        return true;
    }

    @Override
    public List<String> requestWords() {
        return List.of("aggiorn", "update", "upgrade", "plugin", "versione", "version");
    }

    @Override
    public String getName() {
        return "update_plugin";
    }

    @Override
    public String getDescription() {
        return "Download the available update of one installed plugin (see list_plugins). The new version is"
                + " used after Jenkins restarts.";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .string("plugin", "Short name of the plugin, as list_plugins shows it (e.g. 'git')", true)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.ADMINISTER);
    }

    record Target(PluginWrapper installed, UpdateSite.Plugin update) {}

    static Target target(JsonNode args) throws ToolException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        String name = Args.requireString(args, "plugin").trim();
        PluginWrapper installed = Jenkins.get().getPluginManager().getPlugin(name);
        if (installed == null) {
            throw new ToolException("Plugin '" + name + "' is not installed. Use list_plugins for the short names.");
        }
        UpdateSite.Plugin update = installed.getUpdateInfo();
        if (update == null) {
            throw new ToolException("Plugin '" + name + "' " + installed.getVersion()
                    + " has no update available (the update sites were last checked by Jenkins, not now).");
        }
        if (update.isForNewerHudson()) {
            throw new ToolException("Plugin '" + name + "' " + update.version + " needs a newer Jenkins ("
                    + update.requiredCore + "): update Jenkins first.");
        }
        return new Target(installed, update);
    }

    @Override
    public String preview(JsonNode args) throws Exception {
        Target t = target(args);
        StringBuilder sb = new StringBuilder("Update plugin '").append(t.installed().getShortName()).append("' from ")
                .append(t.installed().getVersion()).append(" to ").append(t.update().version);
        List<UpdateSite.Plugin> needed = t.update().getNeededDependencies();
        if (!needed.isEmpty()) {
            sb.append(", with ").append(String.join(", ", needed.stream().map(p -> p.name + " " + p.version).toList()));
        }
        if (SecurityWarnings.appliesTo(t.installed().getShortName(), t.update().version)) {
            sb.append(". Warning: the new version has published security warnings");
        }
        return sb.append(". Jenkins uses it after the next restart").toString();
    }

    @Override
    public String perform(JsonNode args) throws Exception {
        Target t = target(args);
        t.update().deploy(true);
        return "Downloading '" + t.installed().getShortName() + "' " + t.update().version
                + ". Restart Jenkins to use it (Manage Jenkins → Plugins shows the progress).";
    }
}
