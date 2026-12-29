package io.jenkins.plugins.majordome.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;

/**
 * Flaky tests put in quarantine, each with an owner, a reason and an end date. The test still runs and its
 * failures are still recorded, and the build's result does not change: MajorDome only reports the failure as
 * a known flaky test with an owner, not as the cause to fix in that build, and says when the quarantine ended
 * or the test is stable again. Kept in {@code $JENKINS_HOME/majordome/quarantine.json}.
 */
@hudson.Extension
public final class Quarantine implements hudson.ExtensionPoint {

    private static final Logger LOGGER = Logger.getLogger(Quarantine.class.getName());

    /** Longest quarantine: a flaky test left alone for longer is forgotten, not fixed. */
    public static final int MAX_DAYS = 60;
    public static final int DEFAULT_DAYS = 14;
    /** At most this many tests in quarantine, all jobs together. */
    static final int MAX_ENTRIES = 2_000;

    /** {@code test} is the test's full name (class and method, as JUnit reports it). */
    public record Entry(String job, String test, String owner, String reason, long since, long until) {

        public boolean isExpired(long now) {
            return now >= until;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private boolean loaded;

    public static Quarantine get() {
        return hudson.ExtensionList.lookupSingleton(Quarantine.class);
    }

    @CheckForNull
    public synchronized Entry find(String job, String test) {
        load();
        for (Entry e : entries) {
            if (e.job().equals(job) && e.test().equals(test)) {
                return e;
            }
        }
        return null;
    }

    public synchronized List<Entry> forJob(String job) {
        load();
        return entries.stream().filter(e -> e.job().equals(job)).toList();
    }

    /** The entries of the jobs {@code canRead} accepts (by full name), oldest end date first. */
    public synchronized List<Entry> all(Predicate<String> canRead) {
        load();
        return entries.stream().filter(e -> canRead.test(e.job()))
                .sorted(java.util.Comparator.comparingLong(Entry::until)).toList();
    }

    /** Puts {@code test} in quarantine, or replaces its quarantine (a new owner, reason or end date). */
    public synchronized Entry add(String job, String test, String owner, String reason, int days) {
        load();
        entries.removeIf(e -> e.job().equals(job) && e.test().equals(test));
        long now = System.currentTimeMillis();
        Entry e = new Entry(job, test, owner, reason, now, now + TimeUnit.DAYS.toMillis(days));
        entries.add(e);
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(0);
        }
        save();
        return e;
    }

    /** Whether {@code test} was in quarantine. */
    public synchronized boolean remove(String job, String test) {
        load();
        boolean removed = entries.removeIf(e -> e.job().equals(job) && e.test().equals(test));
        if (removed) {
            save();
        }
        return removed;
    }

    /** For tests. */
    synchronized void clear() {
        load();
        entries.clear();
        save();
    }

    @CheckForNull
    private static Path file() {
        Jenkins j = Jenkins.getInstanceOrNull();
        return j == null ? null : j.getRootDir().toPath().resolve("majordome").resolve("quarantine.json");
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
            for (JsonNode n : Json.parse(Files.readString(f, StandardCharsets.UTF_8)).path("tests")) {
                entries.add(new Entry(n.path("job").asText(), n.path("test").asText(), n.path("owner").asText(),
                        n.path("reason").asText(), n.path("since").asLong(), n.path("until").asLong()));
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "MajorDome: cannot read " + f + "; no test is in quarantine", e);
        }
    }

    private void save() {
        Path f = file();
        if (f == null) {
            return;
        }
        ObjectNode out = Json.object();
        ArrayNode list = out.putArray("tests");
        for (Entry e : entries) {
            list.addObject().put("job", e.job()).put("test", e.test()).put("owner", e.owner())
                    .put("reason", e.reason()).put("since", e.since()).put("until", e.until());
        }
        try {
            Path dir = f.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Path tmp = f.resolveSibling("quarantine.json.tmp");
            Files.writeString(tmp, Json.write(out), StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "MajorDome: cannot save " + f, e);
        }
    }
}
