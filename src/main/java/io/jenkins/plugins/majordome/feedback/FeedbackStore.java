package io.jenkins.plugins.majordome.feedback;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import io.jenkins.plugins.majordome.agent.TranscriptEntry;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Redactor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;

/**
 * Replies that users marked as wrong, with the conversation that led to them: the material for new benchmark
 * cases and, later, for training. Kept in {@code $JENKINS_HOME/majordome/feedback}, one JSON file each, and never
 * sent anywhere: they may hold the names of jobs and repositories, so turning one into a public benchmark case
 * is a manual step, with the names made up.
 */
@Extension
public class FeedbackStore {

    private static final Logger LOGGER = Logger.getLogger(FeedbackStore.class.getName());

    /** The oldest go beyond this: enough for months of a pilot, a few MB at most. */
    static final int MAX_ENTRIES = 500;

    /** The conversation kept with a report: the reply and what came before it, at most this many entries. */
    static final int CONTEXT_ENTRIES = 12;

    static final int MAX_NOTE_CHARS = 2000;

    private static final Pattern ID = Pattern.compile("\\d{8}-\\d{6}-[0-9a-f]{8}");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** One report, as the admin page lists it. */
    public record Report(String id, String time, String user, String question, String reply, String note) {}

    public static FeedbackStore get() {
        return ExtensionList.lookupSingleton(FeedbackStore.class);
    }

    Path dir() {
        return Jenkins.get().getRootDir().toPath().resolve("majordome").resolve("feedback");
    }

    /**
     * Saves a report on the {@code ordinal}-th reply (0-based) of {@code transcript}. Returns its id.
     *
     * @throws IllegalArgumentException when there is no such reply
     */
    public synchronized String add(String user, List<TranscriptEntry> transcript, int ordinal, @CheckForNull String note,
            String provider) throws IOException {
        int at = -1;
        int seen = 0;
        for (int i = 0; i < transcript.size(); i++) {
            if (transcript.get(i).getKind() == TranscriptEntry.Kind.ASSISTANT && seen++ == ordinal) {
                at = i;
                break;
            }
        }
        if (at < 0) {
            throw new IllegalArgumentException("No reply " + ordinal + " in this conversation");
        }
        Instant now = Instant.now();
        byte[] random = new byte[4];
        RANDOM.nextBytes(random);
        String id = STAMP.format(now) + "-" + HexFormat.of().formatHex(random);
        ObjectNode o = Json.object();
        o.put("id", id);
        o.put("time", now.toString());
        o.put("user", user);
        o.put("provider", provider);
        String n = note == null ? "" : note.strip();
        o.put("note", Redactor.redact(n.length() > MAX_NOTE_CHARS ? n.substring(0, MAX_NOTE_CHARS) : n));
        ArrayNode entries = o.putArray("conversation");
        for (int i = Math.max(0, at - CONTEXT_ENTRIES + 1); i <= at; i++) {
            TranscriptEntry e = transcript.get(i);
            ObjectNode x = entries.addObject();
            x.put("kind", e.getKind().name());
            x.put("text", Redactor.redact(e.getText()));
            if (e.getToolName() != null) {
                x.put("tool", e.getToolName());
            }
        }
        Files.createDirectories(dir());
        Files.writeString(dir().resolve(id + ".json"), Json.write(o), StandardCharsets.UTF_8);
        prune();
        return id;
    }

    private void prune() {
        List<Path> files = files();
        for (Path p : files.subList(Math.min(MAX_ENTRIES, files.size()), files.size())) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Cannot delete the old report " + p, e);
            }
        }
    }

    /** The report files, newest first. */
    private List<Path> files() {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir())) {
            return out;
        }
        try (var s = Files.list(dir())) {
            s.filter(p -> ID.matcher(String.valueOf(p.getFileName()).replace(".json", "")).matches()).forEach(out::add);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Cannot list the reports", e);
        }
        out.sort(Comparator.comparing((Path p) -> String.valueOf(p.getFileName())).reversed());
        return out;
    }

    /** The newest reports, for the admin page. */
    public List<Report> list(int max) {
        List<Report> out = new ArrayList<>();
        for (Path p : files()) {
            if (out.size() >= max) {
                break;
            }
            try {
                JsonNode o = Json.parse(Files.readString(p, StandardCharsets.UTF_8));
                String question = "";
                String reply = "";
                for (JsonNode e : o.path("conversation")) {
                    if ("USER".equals(e.path("kind").asText())) {
                        question = e.path("text").asText();
                    } else if ("ASSISTANT".equals(e.path("kind").asText())) {
                        reply = e.path("text").asText();
                    }
                }
                out.add(new Report(o.path("id").asText(), o.path("time").asText(), o.path("user").asText(),
                        shorten(question), shorten(reply), o.path("note").asText()));
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Cannot read the report " + p, e);
            }
        }
        return out;
    }

    private static String shorten(String s) {
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    /** The JSON of a report, or null. */
    @CheckForNull
    public String read(String id) throws IOException {
        if (!ID.matcher(id).matches()) {
            return null;
        }
        Path p = dir().resolve(id + ".json");
        return Files.exists(p) ? Files.readString(p, StandardCharsets.UTF_8) : null;
    }

    public synchronized boolean delete(String id) throws IOException {
        return ID.matcher(id).matches() && Files.deleteIfExists(dir().resolve(id + ".json"));
    }

    public int count() {
        return files().size();
    }
}
