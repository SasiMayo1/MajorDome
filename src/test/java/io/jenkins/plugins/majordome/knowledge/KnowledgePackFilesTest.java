package io.jenkins.plugins.majordome.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.jenkins.plugins.majordome.util.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/**
 * The packs written for MajorDome, in {@code knowledge-packs/<id>/}: each guide is well formed and short enough for
 * a small model, and the catalog that ships with the plugin names the SHA-256 of the zip built from these files. The
 * zips are written to {@code target/knowledge-packs/}, ready to be attached to a release.
 */
public class KnowledgePackFilesTest {

    private static final Path SOURCES = Path.of("knowledge-packs");
    private static final Path OUT = Path.of("target", "knowledge-packs");
    /** The longest bundled guide is about 3,200 characters: a guide much longer is not read well by a 3B. */
    private static final int MAX_GUIDE = 4_000;

    @Test
    void everyPackIsWellFormedAndItsZipIsTheOneInTheCatalog() throws Exception {
        Map<String, KnowledgeCatalog.Entry> catalog = KnowledgeCatalog.entries().stream()
                .collect(Collectors.toMap(KnowledgeCatalog.Entry::id, e -> e));
        List<Path> packs;
        try (Stream<Path> s = Files.list(SOURCES)) {
            packs = s.filter(Files::isDirectory).sorted().toList();
        }
        assertFalse(packs.isEmpty());
        Files.createDirectories(OUT);
        for (Path dir : packs) {
            String id = dir.getFileName().toString();
            JsonNode manifest = Json.parse(Files.readString(dir.resolve("pack.json")));
            assertEquals(id, manifest.path("id").asText(), "the id in " + dir + "/pack.json");
            try (Stream<Path> s = Files.list(dir)) {
                for (Path md : s.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                    String text = Files.readString(md);
                    GuideFiles.Guide g = GuideFiles.parse(md.getFileName().toString(), text);
                    assertTrue(text.startsWith("# ") && !g.keywords().isEmpty() && !g.body().isEmpty(),
                            md + ": '# Title', a 'keywords:' line, the text");
                    assertTrue(text.length() <= MAX_GUIDE, md + " is " + text.length() + " characters, at most " + MAX_GUIDE);
                }
            }
            byte[] zip = build(id);
            assertTrue(zip.length > 0);
            Files.write(OUT.resolve(id + ".zip"), zip);
            String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(zip));
            KnowledgeCatalog.Entry entry = catalog.remove(id);
            assertTrue(entry != null, "catalog.json has no entry for the pack " + id);
            assertEquals(manifest.path("version").asText(), entry.version(), "the version of " + id + " in catalog.json");
            assertEquals(sha256, entry.sha256(), "the pack " + id + " changed: give it a new version, put this SHA-256"
                    + " in catalog.json and attach target/knowledge-packs/" + id + ".zip to a new release");
            assertTrue(entry.url().startsWith("https://") && entry.url().endsWith("/" + id + ".zip"), entry.url());
        }
        assertTrue(catalog.isEmpty(), "catalog.json lists packs that are not in knowledge-packs/: " + catalog.keySet());
    }

    /** The zip of the pack {@code knowledge-packs/<id>}: its pack.json and its guides. */
    public static byte[] build(String id) throws IOException {
        Path dir = SOURCES.resolve(id);
        Map<String, byte[]> files = new TreeMap<>();
        files.put("pack.json", lf(Files.readString(dir.resolve("pack.json"))));
        try (Stream<Path> s = Files.list(dir)) {
            for (Path md : s.filter(p -> p.toString().endsWith(".md")).toList()) {
                files.put(md.getFileName().toString(), lf(Files.readString(md)));
            }
        }
        assertTrue(files.size() > 1, dir + " has no guide");
        return zip(files);
    }

    private static byte[] lf(String text) {
        return text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** The same files always give the same bytes: sorted, stored (not compressed), with a fixed date. */
    static byte[] zip(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> f : new TreeMap<>(files).entrySet()) {
                ZipEntry e = new ZipEntry(f.getKey());
                e.setMethod(ZipEntry.STORED);
                e.setSize(f.getValue().length);
                CRC32 crc = new CRC32();
                crc.update(f.getValue());
                e.setCrc(crc.getValue());
                e.setTimeLocal(LocalDateTime.of(2026, 1, 1, 0, 0));
                z.putNextEntry(e);
                z.write(f.getValue());
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
