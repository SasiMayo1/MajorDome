package io.jenkins.plugins.majordome.tools.builtin;

import hudson.PluginWrapper;
import hudson.model.UpdateSite;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import jenkins.model.Jenkins;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;

/**
 * The security warnings the update sites publish (the "warnings" of update-center.json), matched against
 * what is installed: the same data as the red banner in Manage Jenkins, read from the public JSON since the
 * core classes for it are not an API for plugins. Warnings an administrator hid there still show here.
 */
final class SecurityWarnings {

    private SecurityWarnings() {}

    /** One published warning that applies. {@code component} is "core" or a plugin's short name. */
    record Warning(String component, String id, String message, String url) {}

    static List<Warning> applicable() {
        List<Warning> out = new ArrayList<>();
        for (UpdateSite site : Jenkins.get().getUpdateCenter().getSites()) {
            for (JSONObject w : published(site)) {
                String type = w.optString("type");
                String name = w.optString("name");
                String version;
                if ("core".equals(type)) {
                    version = Jenkins.VERSION;
                } else if ("plugin".equals(type)) {
                    PluginWrapper p = Jenkins.get().getPluginManager().getPlugin(name);
                    version = p == null ? null : p.getVersion();
                } else {
                    version = null;
                }
                if (version != null && matches(w, version)) {
                    out.add(new Warning("core".equals(type) ? "core" : name, w.optString("id"),
                            w.optString("message"), w.optString("url")));
                }
            }
        }
        return out;
    }

    /** Whether a published warning applies to {@code version} of plugin {@code name}: for an update. */
    static boolean appliesTo(String name, String version) {
        for (UpdateSite site : Jenkins.get().getUpdateCenter().getSites()) {
            for (JSONObject w : published(site)) {
                if ("plugin".equals(w.optString("type")) && name.equals(w.optString("name")) && matches(w, version)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<JSONObject> published(UpdateSite site) {
        List<JSONObject> out = new ArrayList<>();
        JSONObject json = site.getJSONObject();
        JSONArray warnings = json == null ? null : json.optJSONArray("warnings");
        if (warnings != null) {
            for (Object o : warnings) {
                if (o instanceof JSONObject w) {
                    out.add(w);
                }
            }
        }
        return out;
    }

    /** A warning lists the affected versions as regular expressions ("versions": [{"pattern": ...}]). */
    static boolean matches(JSONObject warning, String version) {
        JSONArray versions = warning.optJSONArray("versions");
        if (versions == null) {
            return false;
        }
        for (Object o : versions) {
            if (o instanceof JSONObject v) {
                try {
                    if (Pattern.compile(v.optString("pattern", "(?!)")).matcher(version).matches()) {
                        return true;
                    }
                } catch (PatternSyntaxException e) {
                    // a broken pattern matches nothing
                }
            }
        }
        return false;
    }
}
