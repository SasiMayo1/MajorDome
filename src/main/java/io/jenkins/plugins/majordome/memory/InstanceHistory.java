package io.jenkins.plugins.majordome.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.PluginWrapper;
import hudson.XmlFile;
import hudson.init.InitMilestone;
import hudson.init.Initializer;
import hudson.model.Descriptor;
import hudson.model.Item;
import hudson.model.Job;
import hudson.model.Node;
import hudson.model.Saveable;
import hudson.model.User;
import hudson.model.listeners.ItemListener;
import hudson.model.listeners.SaveableListener;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import jenkins.model.NodeListener;
import jenkins.util.SystemProperties;

/**
 * What changed in this Jenkins, for "it fails since you updated the Git plugin": the configuration of jobs and
 * nodes, global settings, credentials (that they changed, never what), and the plugins and core version, compared
 * at each start. Who did it, when. Kept in {@code $JENKINS_HOME/majordome/history.json}, at most
 * {@link #MAX_EVENTS} events and {@link #MAX_AGE_DAYS} days.
 */
@Extension
public final class InstanceHistory {

    private static final Logger LOGGER = Logger.getLogger(InstanceHistory.class.getName());

    static final int MAX_EVENTS = 5000;
    public static final int MAX_AGE_DAYS = SystemProperties.getInteger(InstanceHistory.class.getName() + ".maxAgeDays", 90);

    /** Kinds of change: a job's are shown to who may read it, the others to who may read the system configuration. */
    public enum Kind { JOB, NODE, PLUGIN, CORE, SETTINGS, CREDENTIALS }

    public record Event(long time, Kind kind, String name, String change, String user) {}

    private final List<Event> events = new ArrayList<>();
    private Map<String, String> plugins = new TreeMap<>();
    @CheckForNull
    private String core;
    private boolean loaded;
    private boolean savePending;

    public static InstanceHistory get() {
        return ExtensionList.lookupSingleton(InstanceHistory.class);
    }

    public synchronized void record(Kind kind, String name, String change) {
        load();
        User u = User.current();
        events.add(new Event(System.currentTimeMillis(), kind, name, change, u == null ? "SYSTEM" : u.getId()));
        prune();
        scheduleSave();
    }

    /** The events since {@code since} (epoch ms), oldest first, of the kinds and jobs the current user may see. */
    public synchronized List<Event> since(long since) {
        load();
        boolean system = Jenkins.get().hasPermission(Jenkins.SYSTEM_READ);
        return events.stream().filter(e -> e.time() >= since && visible(e, system)).toList();
    }

    private static boolean visible(Event e, boolean system) {
        if (e.kind() == Kind.JOB) {
            return Jenkins.get().getItemByFullName(e.name(), Item.class) != null || system;
        }
        return system;
    }

    /** "1.2 → 1.3", "installed 1.0", "removed": the differences between two sets of plugin versions. */
    static List<String[]> pluginChanges(Map<String, String> before, Map<String, String> now) {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, String> e : now.entrySet()) {
            String old = before.get(e.getKey());
            if (old == null) {
                out.add(new String[] {e.getKey(), "installed " + e.getValue()});
            } else if (!old.equals(e.getValue())) {
                out.add(new String[] {e.getKey(), old + " → " + e.getValue()});
            }
        }
        for (String name : before.keySet()) {
            if (!now.containsKey(name)) {
                out.add(new String[] {name, "removed"});
            }
        }
        return out;
    }

    /** At each start: the plugins and core version, compared with those of the start before. */
    @Initializer(after = InitMilestone.JOB_CONFIG_ADAPTED)
    public static void compareAtStart() {
        get().compare();
    }

    synchronized void compare() {
        load();
        Jenkins j = Jenkins.get();
        Map<String, String> now = new TreeMap<>();
        for (PluginWrapper p : j.getPluginManager().getPlugins()) {
            now.put(p.getShortName(), p.getVersion());
        }
        String coreNow = Jenkins.VERSION;
        long time = System.currentTimeMillis();
        if (!plugins.isEmpty()) {
            for (String[] c : pluginChanges(plugins, now)) {
                events.add(new Event(time, Kind.PLUGIN, c[0], c[1], "SYSTEM"));
            }
        }
        if (core != null && !core.equals(coreNow)) {
            events.add(new Event(time, Kind.CORE, "Jenkins", core + " → " + coreNow, "SYSTEM"));
        }
        plugins = now;
        core = coreNow;
        prune();
        scheduleSave();
    }

    private static boolean started() {
        Jenkins j = Jenkins.getInstanceOrNull();
        return j != null && j.getInitLevel() == InitMilestone.COMPLETED;
    }

    @Extension
    public static final class Jobs extends ItemListener {
        @Override
        public void onCreated(Item item) {
            if (item instanceof Job && started()) {
                get().record(Kind.JOB, item.getFullName(), "created");
            }
        }

        @Override
        public void onUpdated(Item item) {
            if (item instanceof Job && started()) {
                get().record(Kind.JOB, item.getFullName(), "configuration changed");
            }
        }

        @Override
        public void onDeleted(Item item) {
            if (item instanceof Job && started()) {
                get().record(Kind.JOB, item.getFullName(), "deleted");
            }
        }

        @Override
        public void onLocationChanged(Item item, String oldFullName, String newFullName) {
            if (item instanceof Job && started()) {
                get().record(Kind.JOB, newFullName, "renamed or moved from " + oldFullName);
            }
        }
    }

    @Extension
    public static final class Nodes extends NodeListener {
        @Override
        protected void onCreated(Node node) {
            if (started()) {
                get().record(Kind.NODE, name(node), "created");
            }
        }

        @Override
        protected void onUpdated(Node oldOne, Node newOne) {
            if (started()) {
                get().record(Kind.NODE, name(newOne), "configuration changed");
            }
        }

        @Override
        protected void onDeleted(Node node) {
            if (started()) {
                get().record(Kind.NODE, name(node), "deleted");
            }
        }

        private static String name(Node node) {
            return node.getNodeName().isEmpty() ? "built-in" : node.getNodeName();
        }
    }

    /** Global settings and credentials: that they were saved, never their content. */
    @Extension
    public static final class Settings extends SaveableListener {
        @Override
        public void onChange(Saveable o, XmlFile file) {
            if (!started()) {
                return; // Jenkins saves its files as it starts: not a change anyone made
            }
            if (o instanceof Jenkins) {
                get().record(Kind.SETTINGS, "Jenkins", "global configuration saved");
            } else if (o.getClass().getName().contains("Credentials")) {
                get().record(Kind.CREDENTIALS, o.getClass().getSimpleName(), "credentials changed (values not recorded)");
            } else if (o instanceof Descriptor<?> d && !d.getClass().getName().startsWith("io.jenkins.plugins.majordome.")) {
                get().record(Kind.SETTINGS, d.getDisplayName(), "settings saved");
            }
        }
    }

    private void prune() {
        long oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(MAX_AGE_DAYS);
        events.removeIf(e -> e.time() < oldest);
        while (events.size() > MAX_EVENTS) {
            events.remove(0);
        }
    }

    // --- persistence ---

    @CheckForNull
    private static Path file() {
        Jenkins j = Jenkins.getInstanceOrNull();
        return j == null ? null : j.getRootDir().toPath().resolve("majordome").resolve("history.json");
    }

    private void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        Path f = file();
        if (f == null || !Files.isRegularFile(f)) {
            return;
        }
        try {
            JsonNode saved = Json.parse(Files.readString(f, StandardCharsets.UTF_8));
            for (JsonNode n : saved.path("events")) {
                events.add(new Event(n.path("time").asLong(), Kind.valueOf(n.path("kind").asText()),
                        n.path("name").asText(), n.path("change").asText(), n.path("user").asText()));
            }
            saved.path("plugins").fields().forEachRemaining(e -> plugins.put(e.getKey(), e.getValue().asText()));
            core = saved.path("core").isTextual() ? saved.path("core").asText() : null;
            prune();
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.INFO, "MajorDome: cannot read " + f + "; changes are recorded from now on", e);
        }
    }

    private void scheduleSave() {
        if (savePending) {
            return;
        }
        savePending = true;
        jenkins.util.Timer.get().schedule(this::save, 10, TimeUnit.SECONDS);
    }

    synchronized void save() {
        savePending = false;
        Path f = file();
        if (f == null) {
            return;
        }
        ObjectNode out = Json.object();
        if (core != null) {
            out.put("core", core);
        }
        ObjectNode p = out.putObject("plugins");
        plugins.forEach(p::put);
        ArrayNode list = out.putArray("events");
        for (Event e : events) {
            list.addObject().put("time", e.time()).put("kind", e.kind().name()).put("name", e.name())
                    .put("change", e.change()).put("user", e.user());
        }
        try {
            Path dir = f.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Path tmp = f.resolveSibling("history.json.tmp");
            Files.writeString(tmp, Json.write(out), StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.INFO, "MajorDome: cannot save " + f, e);
        }
    }

    /** One line for the model: "3 days ago, job app: configuration changed (by alice)". */
    public static String describe(Event e) {
        long ago = System.currentTimeMillis() - e.time();
        long days = TimeUnit.MILLISECONDS.toDays(ago);
        String when = days >= 1 ? days + (days == 1 ? " day ago" : " days ago")
                : TimeUnit.MILLISECONDS.toHours(ago) >= 1 ? TimeUnit.MILLISECONDS.toHours(ago) + " h ago" : "less than an hour ago";
        return when + ", " + e.kind().name().toLowerCase(java.util.Locale.ROOT) + " " + e.name() + ": " + e.change()
                + ("SYSTEM".equals(e.user()) ? "" : " (by " + e.user() + ")");
    }
}
