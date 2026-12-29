package io.jenkins.plugins.majordome.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.ExtensionList;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.util.Json;
import io.jenkins.plugins.majordome.util.Redactor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;

/**
 * Guides the assistant proposed, waiting for an administrator: approved, they join the searched guides;
 * rejected, they are gone. Never written straight into the guides: a 3B would pile up its own mistakes, and a
 * prompt injection read in a log would reach everyone's answers. Kept in
 * {@code $JENKINS_HOME/majordome/guide-proposals/}, secrets redacted.
 */
@Extension
public class GuideProposals {

    static final int MAX_WAITING = 200;
    private static final Pattern ID = Pattern.compile("[0-9a-f-]{36}");

    /** A proposal, as the admin page shows it. */
    public record Proposal(String id, String time, String user, String title, String keywords, String body) {}

    public static GuideProposals get() {
        return ExtensionList.lookupSingleton(GuideProposals.class);
    }

    static Path dir() {
        return Jenkins.get().getRootDir().toPath().resolve("majordome").resolve("guide-proposals");
    }

    public synchronized String add(String user, String title, String keywords, String body) throws IOException {
        if (count() >= MAX_WAITING) {
            throw new IOException(MAX_WAITING + " proposed guides already wait for an administrator");
        }
        String id = UUID.randomUUID().toString();
        ObjectNode o = Json.object();
        o.put("time", Instant.now().toString());
        o.put("user", user);
        o.put("title", Redactor.redact(title.strip()));
        o.put("keywords", Redactor.redact(keywords.strip()));
        o.put("body", Redactor.redact(body.strip()));
        Files.createDirectories(dir());
        Files.writeString(dir().resolve(id + ".json"), Json.write(o), StandardCharsets.UTF_8);
        AuditLog.get().append("guide_proposed", user, Json.object().put("proposal", id).put("title", o.path("title").asText()));
        return id;
    }

    public synchronized List<Proposal> list() {
        List<Proposal> out = new ArrayList<>();
        if (!Files.isDirectory(dir())) {
            return out;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir(), "*.json")) {
            for (Path f : files) {
                Proposal p = read(String.valueOf(f.getFileName()).replaceFirst("\\.json$", ""));
                if (p != null) {
                    out.add(p);
                }
            }
        } catch (IOException e) {
            return out;
        }
        out.sort(Comparator.comparing(Proposal::time));
        return out;
    }

    public int count() {
        if (!Files.isDirectory(dir())) {
            return 0;
        }
        try (var files = Files.list(dir())) {
            return (int) files.filter(f -> String.valueOf(f.getFileName()).endsWith(".json")).count();
        } catch (IOException e) {
            return 0;
        }
    }

    @CheckForNull
    synchronized Proposal read(String id) {
        if (!ID.matcher(id).matches()) {
            return null;
        }
        Path f = dir().resolve(id + ".json");
        try {
            JsonNode o = Json.parse(Files.readString(f, StandardCharsets.UTF_8));
            return new Proposal(id, o.path("time").asText(), o.path("user").asText(), o.path("title").asText(),
                    o.path("keywords").asText(), o.path("body").asText());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Adds the guide to the searched ones. Administrators only. Returns false when there is no such proposal. */
    public synchronized boolean approve(String id) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        Proposal p = read(id);
        if (p == null) {
            return false;
        }
        String file = KnowledgePacks.get().addSiteGuide(p.title(), p.keywords(), p.body());
        Files.deleteIfExists(dir().resolve(id + ".json"));
        AuditLog.get().append("guide_approved", Jenkins.getAuthentication2().getName(),
                Json.object().put("proposal", id).put("proposedBy", p.user()).put("file", file).put("title", p.title()));
        return true;
    }

    public synchronized boolean reject(String id) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        Proposal p = read(id);
        if (p == null) {
            return false;
        }
        Files.deleteIfExists(dir().resolve(id + ".json"));
        AuditLog.get().append("guide_rejected", Jenkins.getAuthentication2().getName(),
                Json.object().put("proposal", id).put("proposedBy", p.user()).put("title", p.title()));
        return true;
    }
}
