package io.jenkins.plugins.majordome.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.Extension;
import hudson.PluginWrapper;
import hudson.model.UpdateSite;
import io.jenkins.plugins.majordome.tools.Args;
import io.jenkins.plugins.majordome.tools.ReadTool;
import io.jenkins.plugins.majordome.tools.Schema;
import io.jenkins.plugins.majordome.util.Json;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import jenkins.model.Jenkins;

/** Administrators only. */
@Extension
public class ListPluginsTool extends ReadTool {

    @Override
    public String getName() {
        return "list_plugins";
    }

    @Override
    public String getDescription() {
        return "Administrator view of installed plugins with versions, active state, available updates and the"
                + " published security warnings that apply to this Jenkins (core included).";
    }

    @Override
    public ObjectNode getInputSchema() {
        return Schema.object()
                .bool("onlyWithUpdates", "Only list plugins that have an update available", false)
                .bool("onlyWithWarnings", "Only list plugins that have a security warning", false)
                .build();
    }

    @Override
    public boolean isAvailable() {
        return Jenkins.get().hasPermission(Jenkins.SYSTEM_READ);
    }

    @Override
    public String execute(JsonNode args) throws Exception {
        Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);
        boolean onlyUpdates = Boolean.TRUE.equals(Args.optBool(args, "onlyWithUpdates"));
        boolean onlyWarnings = Boolean.TRUE.equals(Args.optBool(args, "onlyWithWarnings"));
        List<SecurityWarnings.Warning> warnings = SecurityWarnings.applicable();
        Set<String> warned = new HashSet<>();
        for (SecurityWarnings.Warning w : warnings) {
            warned.add(w.component());
        }

        List<PluginWrapper> plugins = Jenkins.get().getPluginManager().getPlugins().stream()
                .sorted(Comparator.comparing(PluginWrapper::getShortName))
                .toList();
        ObjectNode out = Json.object();
        ArrayNode list = out.putArray("plugins");
        for (PluginWrapper p : plugins) {
            UpdateSite.Plugin update = p.getUpdateInfo();
            if (onlyUpdates && update == null || onlyWarnings && !warned.contains(p.getShortName())) {
                continue;
            }
            ObjectNode o = list.addObject();
            o.put("name", p.getShortName());
            o.put("version", p.getVersion());
            o.put("active", p.isActive());
            if (update != null) {
                o.put("updateVersion", update.version);
            }
            if (warned.contains(p.getShortName())) {
                o.put("securityWarning", true);
            }
        }
        ArrayNode security = out.putArray("securityWarnings");
        for (SecurityWarnings.Warning w : warnings) {
            ObjectNode o = security.addObject();
            o.put("component", "core".equals(w.component()) ? "Jenkins core" : w.component());
            o.put("id", w.id());
            o.put("message", w.message());
            o.put("url", w.url());
        }
        return Json.write(out);
    }
}
