package io.jenkins.plugins.majordome.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The knowledge packs written for MajorDome, listed in {@code knowledge/catalog.json} with the URL of their zip and
 * its SHA-256, so an administrator installs one with a click. The SHA-256 ships with the plugin: a zip changed on the
 * server is refused.
 */
public final class KnowledgeCatalog {

    private static final Logger LOGGER = Logger.getLogger(KnowledgeCatalog.class.getName());

    public record Entry(String id, String title, String description, String version, String url, String sha256) {}

    private KnowledgeCatalog() {}

    public static List<Entry> entries() {
        try (InputStream in = KnowledgeCatalog.class.getResourceAsStream("catalog.json")) {
            if (in == null) {
                return List.of();
            }
            List<Entry> out = new ArrayList<>();
            for (JsonNode p : Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).path("packs")) {
                out.add(new Entry(p.path("id").asText(), p.path("title").asText(), p.path("description").asText(),
                        p.path("version").asText(), p.path("url").asText(), p.path("sha256").asText()));
            }
            return List.copyOf(out);
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "MajorDome's knowledge catalog cannot be read", e);
            return List.of();
        }
    }
}
