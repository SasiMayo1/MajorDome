package io.jenkins.plugins.majordome.tools;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.model.Computer;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.Items;
import hudson.model.Job;
import hudson.model.Run;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import jenkins.model.Jenkins;

/**
 * Finds Jenkins objects as the current user. {@code getItemByFullName} already hides items the user
 * cannot read, so "not found" and "not visible" look the same, as in the Jenkins UI.
 */
public final class Lookup {

    private Lookup() {}

    public static Job<?, ?> job(String fullName) throws ToolException {
        String name = fullName.replaceAll("^/+|/+$", "");
        Job<?, ?> job = Jenkins.get().getItemByFullName(name, Job.class);
        if (job == null) {
            // "folder/job/42": a build path, as in the page URL the model sees.
            java.util.regex.Matcher build = BUILD_PATH.matcher(name);
            if (build.matches()) {
                Job<?, ?> parent = Jenkins.get().getItemByFullName(build.group(1), Job.class);
                if (parent != null) {
                    throw new JobNotFoundException("'" + name + "' is a build, not a job: the job is '"
                            + parent.getFullName() + "' and the build number " + build.group(2) + ".",
                            name, parent.getFullName(), Integer.valueOf(build.group(2)));
                }
            }
            List<String> similar = similarJobNames(name, 3);
            throw new JobNotFoundException("Job '" + name + "' not found or not visible to you."
                    + (similar.isEmpty()
                            ? " Use list_jobs to find the full name."
                            : " Did you mean: " + String.join(", ", similar.stream().map(s -> "'" + s + "'").toList())
                                    + "? Call the tool again yourself with the exact full name."),
                    name, uniqueMatch(name));
        }
        return job;
    }

    /**
     * The branch meant when {@code name} is a multibranch project or a folder rather than a job ("billing-service
     * #263" for {@code billing-service/dev}): of its jobs the user can read, the one with build {@code number}, or
     * with no number the one built last; the most recent start wins when several have it. Null when {@code name}
     * is not a visible folder or none of its jobs fits.
     */
    @CheckForNull
    public static Job<?, ?> branchOf(String name, @CheckForNull Integer number) {
        Item item = Jenkins.get().getItemByFullName(name.replaceAll("^/+|/+$", ""));
        if (!(item instanceof ItemGroup<?> group) || item instanceof Job) {
            return null;
        }
        Job<?, ?> best = null;
        long bestStart = Long.MIN_VALUE;
        for (Item child : group.getItems()) {
            if (!(child instanceof Job<?, ?> job) || !job.hasPermission(Item.READ)) {
                continue;
            }
            Run<?, ?> run = number == null ? job.getLastCompletedBuild() : job.getBuildByNumber(number);
            if (run != null && run.getStartTimeInMillis() > bestStart) {
                best = job;
                bestStart = run.getStartTimeInMillis();
            }
        }
        return best;
    }

    /**
     * The one visible job that {@code wanted} obviously means, or null. Tried in order, and the first
     * kind of match that has any candidate decides (more than one candidate there means "ambiguous"):
     * the same full name ignoring case; the same last path segment ignoring case (a folder missing, or
     * a wrong one such as the user id); a full name one edit away, for names of five or more letters.
     */
    @CheckForNull
    public static String uniqueMatch(String wanted) {
        String w = wanted.toLowerCase(Locale.ROOT);
        String wLeaf = leaf(w);
        List<String> sameName = new ArrayList<>();
        List<String> sameLeaf = new ArrayList<>();
        List<String> typo = new ArrayList<>();
        int scanned = 0;
        for (Job<?, ?> job : Jenkins.get().allItems(Job.class)) {
            if (++scanned > MAX_SCANNED_FOR_SUGGESTIONS) {
                return null;
            }
            String full = job.getFullName();
            String f = full.toLowerCase(Locale.ROOT);
            if (f.equals(w)) {
                sameName.add(full);
            } else if (leaf(f).equals(wLeaf)) {
                sameLeaf.add(full);
            } else if (wLeaf.length() >= 5
                    && (editDistance(w, f, 1) <= 1 || editDistance(wLeaf, leaf(f), 1) <= 1)) {
                typo.add(full);
            }
        }
        for (List<String> candidates : List.of(sameName, sameLeaf, typo)) {
            if (!candidates.isEmpty()) {
                return candidates.size() == 1 ? candidates.get(0) : null;
            }
        }
        return null;
    }

    private static final java.util.regex.Pattern BUILD_PATH = java.util.regex.Pattern.compile("(.+)/(\\d{1,9})");

    /** At most this many jobs are scanned for suggestions, to keep a typo cheap on huge instances. */
    static final int MAX_SCANNED_FOR_SUGGESTIONS = 5_000;

    /**
     * Full names of visible jobs that look like {@code wanted}: same name ignoring case, one contains the
     * other, or a small edit distance, compared on both the full name and the last path segment. Only
     * jobs the current user can read are considered, so suggestions never reveal hidden jobs.
     */
    public static List<String> similarJobNames(String wanted, int max) {
        String w = wanted.toLowerCase(Locale.ROOT);
        String wLeaf = leaf(w);
        record Scored(String name, int score) {}
        List<Scored> scored = new ArrayList<>();
        int scanned = 0;
        for (Job<?, ?> job : Jenkins.get().allItems(Job.class)) {
            if (++scanned > MAX_SCANNED_FOR_SUGGESTIONS) {
                break;
            }
            String full = job.getFullName();
            String f = full.toLowerCase(Locale.ROOT);
            int score = Math.min(score(w, f), score(wLeaf, leaf(f)) + 1);
            if (score < Integer.MAX_VALUE / 2) {
                scored.add(new Scored(full, score));
            }
        }
        return scored.stream()
                .sorted(Comparator.comparingInt(Scored::score).thenComparing(Scored::name))
                .limit(max)
                .map(Scored::name)
                .toList();
    }

    private static String leaf(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? name : name.substring(slash + 1);
    }

    /** Lower is closer; {@code Integer.MAX_VALUE / 2} means "not similar". */
    private static int score(String wanted, String candidate) {
        if (wanted.isEmpty() || candidate.isEmpty()) {
            return Integer.MAX_VALUE / 2;
        }
        if (wanted.equals(candidate)) {
            return 0;
        }
        if (candidate.contains(wanted) || wanted.contains(candidate)) {
            return 1 + Math.abs(candidate.length() - wanted.length()) / 4;
        }
        int limit = Math.max(2, wanted.length() / 3);
        int d = editDistance(wanted, candidate, limit);
        return d <= limit ? 2 + d : Integer.MAX_VALUE / 2;
    }

    /** Levenshtein distance, giving up (returning {@code limit + 1}) once it exceeds {@code limit}. */
    static int editDistance(String a, String b, int limit) {
        if (Math.abs(a.length() - b.length()) > limit) {
            return limit + 1;
        }
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            int rowMin = cur[0];
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
                rowMin = Math.min(rowMin, cur[j]);
            }
            if (rowMin > limit) {
                return limit + 1;
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    /**
     * The job whose build a read-only tool shows. A folder or a multibranch project (one job per branch) with
     * no build number: its job with the most recent build, since "the last build of crm-client-service" means
     * the newest of its branches. Tools that change something use {@link #job} and need the exact job.
     */
    public static Job<?, ?> jobForBuild(String fullName, @CheckForNull Integer number) throws ToolException {
        if (number == null) {
            Run<?, ?> latest = latestInFolder(fullName);
            if (latest != null) {
                return latest.getParent();
            }
        }
        return job(fullName);
    }

    /** The most recent build of the jobs inside the folder {@code fullName} the user can see; null if it is no folder. */
    @CheckForNull
    private static Run<?, ?> latestInFolder(String fullName) {
        Item item = Jenkins.get().getItemByFullName(fullName.replaceAll("^/+|/+$", ""));
        if (!(item instanceof ItemGroup<?> group) || item instanceof Job) {
            return null;
        }
        Run<?, ?> latest = null;
        for (Job<?, ?> j : Items.getAllItems(group, Job.class)) { // only the jobs the user may read
            Run<?, ?> last = j.getLastBuild();
            if (last != null && (latest == null || last.getStartTimeInMillis() > latest.getStartTimeInMillis())) {
                latest = last;
            }
        }
        return latest;
    }

    /**
     * The build named by the {@code job} and {@code number} arguments. Without a job, the most recent
     * build of all the jobs the current user can see: "check the last build" names no job, and small
     * models call the tool without one rather than look for it. A folder or multibranch project: see
     * {@link #jobForBuild}.
     */
    public static Run<?, ?> run(@CheckForNull String jobName, @CheckForNull Integer number) throws ToolException {
        if (jobName != null && !jobName.isBlank()) {
            return run(jobForBuild(jobName, number), number);
        }
        if (number != null) {
            throw new ToolException("A build number needs the job: give 'job' too");
        }
        Run<?, ?> latest = null;
        for (Job<?, ?> j : Jenkins.get().allItems(Job.class)) { // only the jobs the user may read
            Run<?, ?> last = j.getLastBuild();
            if (last != null && (latest == null || last.getStartTimeInMillis() > latest.getStartTimeInMillis())) {
                latest = last;
            }
        }
        if (latest == null) {
            throw new ToolException("No job you can see has any build");
        }
        return latest;
    }

    /**
     * A line to put before a tool's output when {@code jobName} was not given and {@code run} is the most
     * recent build of any job; empty otherwise. Small models then say "your last build" without the job.
     */
    public static String latestNote(@CheckForNull String jobName, Run<?, ?> run) {
        if (jobName != null && !jobName.isBlank()) {
            String asked = jobName.replaceAll("^/+|/+$", "");
            String job = run.getParent().getFullName();
            return job.startsWith(asked + "/")
                    ? "'" + asked + "' holds several jobs (a folder, or a multibranch project with one job per"
                            + " branch): this is the most recent build among them, build #" + run.getNumber()
                            + " of job '" + job + "'. Tell the user which branch or job it is.\n"
                    : "";
        }
        return "No job was given: this is the most recent build of all the jobs you can see, build #"
                + run.getNumber() + " of job '" + run.getParent().getFullName() + "'. Tell the user which job it is.\n";
    }

    /** A build by number, or the last build when {@code number} is null. */
    public static Run<?, ?> run(Job<?, ?> job, @CheckForNull Integer number) throws ToolException {
        Run<?, ?> run = number == null ? job.getLastBuild() : job.getBuildByNumber(number);
        if (run == null) {
            throw new ToolException(number == null
                    ? "Job '" + job.getFullName() + "' has no builds"
                    : "Build #" + number + " of '" + job.getFullName() + "' not found");
        }
        return run;
    }

    /** A node's computer. The built-in node is addressed as "built-in". */
    public static Computer computer(String name) throws ToolException {
        String lookup = "built-in".equals(name) || "master".equals(name) ? "" : name;
        Computer computer = Jenkins.get().getComputer(lookup);
        if (computer == null) {
            throw new ToolException("Node '" + name + "' not found. Use list_nodes to see node names.");
        }
        return computer;
    }

    public static String nodeName(Computer computer) {
        return computer.getName().isEmpty() ? "built-in" : computer.getName();
    }
}
