package io.jenkins.plugins.majordome.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.model.listeners.RunListener;
import hudson.scm.ChangeLogSet;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.LogLines;
import io.jenkins.plugins.majordome.util.Text;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;
import jenkins.scm.RunWithSCM;
import jenkins.util.SystemProperties;

/**
 * The failures MajorDome has seen, by fingerprint: the first telling error line of the log, with numbers, paths,
 * URLs, hashes and quoted names put aside. Each is linked to the first successful build of its job that came after,
 * and to the commits in between, so that a diagnosis can say "seen 4 times, last fixed by commit X". Kept in
 * {@code $JENKINS_HOME/majordome/failures.json}, at most {@link #MAX_ENTRIES} entries and {@link #MAX_AGE_DAYS}
 * days. Computed without the model.
 */
@Extension
public final class FailureMemory extends RunListener<Run<?, ?>> {

    private static final Logger LOGGER = Logger.getLogger(FailureMemory.class.getName());

    static final int MAX_ENTRIES = 5000;
    static final int MAX_AGE_DAYS = SystemProperties.getInteger(FailureMemory.class.getName() + ".maxAgeDays", 90);
    /** Characters of a failed build's log read to find its fingerprint. */
    static final long MAX_SCAN_CHARS = 16L * 1024 * 1024;
    static final int MAX_FIX_COMMITS = 5;
    static final int MAX_EXAMPLE_CHARS = 300;

    /**
     * Error lines that say only that something failed, not what: two unrelated failures share them. The
     * fingerprint is the first error line that is not one of these, or the first of these when there is no other.
     */
    static final Pattern GENERIC = Pattern.compile("(?i)(exit (code|status) -?\\d+|returned non-zero|build step .*(failed|marked)"
            + "|^\\W*error\\W*$|build failure|-> \\[help|re-run maven|for more information about the errors"
            + "|^error: (build step failed|failed)\\b|there (are|were) test failures|see .* for (details|the individual))");

    /** A failure of {@code job}'s build {@code build}, and the build that fixed it, once there is one. */
    public record Occurrence(String fingerprint, String example, String job, int build, long time, @CheckForNull Fix fix) {}

    /** The first successful build after a failure, and the commits that came in between (at most five). */
    public record Fix(int build, long time, List<String> commits) {}

    private final List<Occurrence> occurrences = new ArrayList<>();
    private boolean loaded;
    private boolean savePending;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(100), r -> {
                Thread t = new Thread(r, "MajorDome failure memory");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.DiscardPolicy());

    public static FailureMemory get() {
        return ExtensionList.lookupSingleton(FailureMemory.class);
    }

    @Override
    public void onCompleted(Run<?, ?> run, TaskListener listener) {
        Result result = run.getResult();
        if (result == Result.FAILURE || result == Result.UNSTABLE) {
            executor.execute(() -> recordFailure(run));
        } else if (result == Result.SUCCESS) {
            executor.execute(() -> recordFix(run));
        }
    }

    /** The fingerprint of the error lines of a log, in the order of the log, or null when there are none. */
    @CheckForNull
    public static String fingerprint(List<String> errorLines) {
        String telling = example(errorLines);
        return telling == null ? null : Text.truncate(LogLines.signature(telling), MAX_EXAMPLE_CHARS);
    }

    /** The line the fingerprint comes from. */
    @CheckForNull
    public static String example(List<String> errorLines) {
        String first = null;
        for (String line : errorLines) {
            if (!io.jenkins.plugins.majordome.web.ErrorLineAnnotator.isErrorLine(line)) {
                continue; // "Failures: 0", "[Pipeline] }" and the like
            }
            if (!GENERIC.matcher(line).find()) {
                return line;
            }
            if (first == null) {
                first = line;
            }
        }
        return first;
    }

    void recordFailure(Run<?, ?> run) {
        List<String> errors;
        try (BufferedReader r = new BufferedReader(run.getLogReader())) {
            errors = io.jenkins.plugins.majordome.tools.builtin.DiagnoseBuildTool.errorLines(r, MAX_SCAN_CHARS);
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.FINE, "MajorDome: cannot read the log of " + run, e);
            return;
        }
        String fingerprint = fingerprint(errors);
        if (fingerprint == null) {
            return;
        }
        String example = Text.truncate(example(errors), MAX_EXAMPLE_CHARS);
        add(new Occurrence(fingerprint, example, run.getParent().getFullName(), run.getNumber(),
                run.getStartTimeInMillis() + run.getDuration(), null));
    }

    void recordFix(Run<?, ?> run) {
        String job = run.getParent().getFullName();
        synchronized (this) {
            load();
            boolean changed = false;
            for (int i = 0; i < occurrences.size(); i++) {
                Occurrence o = occurrences.get(i);
                if (o.fix() == null && o.job().equals(job) && o.build() < run.getNumber()) {
                    occurrences.set(i, new Occurrence(o.fingerprint(), o.example(), o.job(), o.build(), o.time(),
                            new Fix(run.getNumber(), run.getStartTimeInMillis() + run.getDuration(), commits(run, o.build()))));
                    changed = true;
                }
            }
            if (changed) {
                scheduleSave();
            }
        }
    }

    /** The commits of the builds after {@code failed} up to {@code fixed}, newest first, at most five. */
    private static List<String> commits(Run<?, ?> fixed, int failed) {
        List<String> out = new ArrayList<>();
        for (Run<?, ?> r = fixed; r != null && r.getNumber() > failed && out.size() < MAX_FIX_COMMITS; r = r.getPreviousBuild()) {
            if (r instanceof RunWithSCM<?, ?> withScm) {
                for (ChangeLogSet<? extends ChangeLogSet.Entry> set : withScm.getChangeSets()) {
                    for (ChangeLogSet.Entry e : set) {
                        if (out.size() < MAX_FIX_COMMITS) {
                            String id = e.getCommitId();
                            out.add((id == null ? "" : id.substring(0, Math.min(10, id.length())) + " ")
                                    + Text.truncate(e.getMsg(), 120) + " (" + e.getAuthor().getFullName() + ")");
                        }
                    }
                }
            }
        }
        return out;
    }

    synchronized void add(Occurrence o) {
        load();
        occurrences.removeIf(x -> x.job().equals(o.job()) && x.build() == o.build());
        occurrences.add(o);
        prune();
        scheduleSave();
    }

    /**
     * The other failures with {@code fingerprint}, newest first, in the jobs {@code canRead} accepts: never
     * those of the build being diagnosed.
     */
    public synchronized List<Occurrence> others(String fingerprint, String job, int build, Predicate<String> canRead) {
        load();
        List<Occurrence> out = new ArrayList<>();
        for (int i = occurrences.size() - 1; i >= 0; i--) {
            Occurrence o = occurrences.get(i);
            if (o.fingerprint().equals(fingerprint) && !(o.job().equals(job) && o.build() == build) && canRead.test(o.job())) {
                out.add(o);
            }
        }
        return out;
    }

    /** All the failures remembered since {@code since} (epoch ms), oldest first. */
    public synchronized List<Occurrence> since(long since) {
        load();
        return occurrences.stream().filter(o -> o.time() >= since).toList();
    }

    /**
     * The same error in at least {@code minJobs} jobs within {@code windowMs}: a shared service down (the
     * registry, Nexus, a certificate) rather than a bad commit in each. {@code jobs} are those {@code canRead}
     * accepts, in the order they failed.
     */
    public record Incident(String fingerprint, String example, List<String> jobs, long from, long to) {
        public String getExample() {
            return example;
        }

        public String getJobs() {
            return String.join(", ", jobs);
        }

        public java.util.Date getFrom() {
            return new java.util.Date(from);
        }

        public long getMinutes() {
            return TimeUnit.MILLISECONDS.toMinutes(to - from);
        }

        /** How long ago the last of its failures happened, as Jenkins writes it ("3 hr 2 min"). */
        public String getAgo() {
            return hudson.Util.getTimeSpanString(Math.max(0, System.currentTimeMillis() - to));
        }
    }

    /** The incidents among the failures since {@code since}, newest first. */
    public synchronized List<Incident> incidents(long since, int minJobs, long windowMs, Predicate<String> canRead) {
        load();
        java.util.Map<String, List<Occurrence>> byFingerprint = new java.util.LinkedHashMap<>();
        for (Occurrence o : occurrences) {
            if (o.time() >= since && canRead.test(o.job())) {
                byFingerprint.computeIfAbsent(o.fingerprint(), k -> new ArrayList<>()).add(o);
            }
        }
        List<Incident> out = new ArrayList<>();
        for (List<Occurrence> list : byFingerprint.values()) {
            out.addAll(clusters(list, minJobs, windowMs));
        }
        out.sort((x, y) -> Long.compare(y.to(), x.to()));
        return out;
    }

    /** The incident {@code job}'s build {@code build} is part of, or null. */
    @CheckForNull
    public synchronized Incident incidentOf(String job, int build, int minJobs, long windowMs, Predicate<String> canRead) {
        load();
        Occurrence self = occurrences.stream().filter(o -> o.job().equals(job) && o.build() == build).findFirst().orElse(null);
        if (self == null) {
            return null;
        }
        List<Occurrence> near = occurrences.stream().filter(o -> o.fingerprint().equals(self.fingerprint())
                && Math.abs(o.time() - self.time()) <= windowMs && (o == self || canRead.test(o.job()))).toList();
        for (Incident i : clusters(near, minJobs, windowMs)) {
            if (i.jobs().contains(job) && self.time() >= i.from() && self.time() <= i.to()) {
                return i;
            }
        }
        return null;
    }

    /**
     * Groups of failures (one fingerprint, sorted by time) that come within {@code windowMs} of each other and
     * touch at least {@code minJobs} jobs.
     */
    static List<Incident> clusters(List<Occurrence> sameFingerprint, int minJobs, long windowMs) {
        List<Occurrence> sorted = new ArrayList<>(sameFingerprint);
        sorted.sort((x, y) -> Long.compare(x.time(), y.time()));
        List<Incident> out = new ArrayList<>();
        int start = 0;
        while (start < sorted.size()) {
            int end = start;
            // A cluster grows while the next failure comes within the window of the one before.
            while (end + 1 < sorted.size() && sorted.get(end + 1).time() - sorted.get(end).time() <= windowMs) {
                end++;
            }
            List<String> jobs = sorted.subList(start, end + 1).stream().map(Occurrence::job).distinct().toList();
            if (jobs.size() >= minJobs) {
                out.add(new Incident(sorted.get(start).fingerprint(), sorted.get(end).example(), jobs,
                        sorted.get(start).time(), sorted.get(end).time()));
            }
            start = end + 1;
        }
        return out;
    }

    /** Whether the current user may read {@code job}: only then are its failures named. */
    public static boolean canRead(String job) {
        return Jenkins.get().getItemByFullName(job, Job.class) != null;
    }

    private void prune() {
        long oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(MAX_AGE_DAYS);
        occurrences.removeIf(o -> o.time() < oldest);
        while (occurrences.size() > MAX_ENTRIES) {
            occurrences.remove(0);
        }
    }

    // --- persistence ---

    @CheckForNull
    private static Path file() {
        Jenkins j = Jenkins.getInstanceOrNull();
        return j == null ? null : j.getRootDir().toPath().resolve("majordome").resolve("failures.json");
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
            for (JsonNode n : Json.parse(Files.readString(f, StandardCharsets.UTF_8)).path("failures")) {
                Fix fix = null;
                JsonNode fx = n.path("fix");
                if (fx.isObject()) {
                    List<String> commits = new ArrayList<>();
                    fx.path("commits").forEach(c -> commits.add(c.asText()));
                    fix = new Fix(fx.path("build").asInt(), fx.path("time").asLong(), List.copyOf(commits));
                }
                occurrences.add(new Occurrence(n.path("fingerprint").asText(), n.path("example").asText(),
                        n.path("job").asText(), n.path("build").asInt(), n.path("time").asLong(), fix));
            }
            prune();
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.INFO, "MajorDome: cannot read " + f + "; failures are remembered from now on", e);
        }
    }

    private void scheduleSave() {
        if (savePending) {
            return;
        }
        savePending = true;
        jenkins.util.Timer.get().schedule(this::save, 10, TimeUnit.SECONDS);
    }

    /** Writes the file now, replacing it at once. */
    synchronized void save() {
        savePending = false;
        Path f = file();
        if (f == null) {
            return;
        }
        ObjectNode out = Json.object();
        ArrayNode list = out.putArray("failures");
        for (Occurrence o : occurrences) {
            ObjectNode n = list.addObject().put("fingerprint", o.fingerprint()).put("example", o.example())
                    .put("job", o.job()).put("build", o.build()).put("time", o.time());
            Fix fix = o.fix();
            if (fix != null) {
                ObjectNode fx = n.putObject("fix").put("build", fix.build()).put("time", fix.time());
                ArrayNode c = fx.putArray("commits");
                fix.commits().forEach(c::add);
            }
        }
        try {
            Path dir = f.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Path tmp = f.resolveSibling("failures.json.tmp");
            Files.writeString(tmp, Json.write(out), StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.INFO, "MajorDome: cannot save " + f, e);
        }
    }

    /** For tests: waits until the failures and fixes of finished builds are recorded. */
    void awaitRecorded() throws InterruptedException {
        long until = System.currentTimeMillis() + 30_000;
        while ((executor.getActiveCount() > 0 || !executor.getQueue().isEmpty()) && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
    }
}
