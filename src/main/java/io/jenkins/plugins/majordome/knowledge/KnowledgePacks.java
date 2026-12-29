package io.jenkins.plugins.majordome.knowledge;

import hudson.Extension;
import hudson.ExtensionList;
import hudson.Util;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.util.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import jenkins.model.Jenkins;

/**
 * Knowledge packs: guides outside the plugin, in {@code $JENKINS_HOME/majordome/knowledge/<pack>/*.md}, in the
 * format of the bundled ones. Packs are installed by an administrator from a zip (verified with its SHA-256),
 * too big for the plugin and chosen by each installation (Kubernetes, Maven, network…); the pack
 * {@value #SITE} holds the guides administrators approved from the assistant's proposals. Searched with the
 * bundled guides.
 */
@Extension
public class KnowledgePacks implements JenkinsDocs {

    public static final String SITE = "site";
    static final long MAX_ZIP = 50L * 1024 * 1024;
    static final long MAX_GUIDE = 512L * 1024;
    static final int MAX_GUIDES = 2000;
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");
    private static final Pattern FILE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}\\.md");

    /** An installed pack. */
    public record Pack(String id, String title, String version, String license, int guides) {}

    private record Loaded(String pack, GuideFiles.Guide guide) {}

    private volatile List<Loaded> loaded;

    public static KnowledgePacks get() {
        return ExtensionList.lookupSingleton(KnowledgePacks.class);
    }

    static Path root() {
        return Jenkins.get().getRootDir().toPath().resolve("majordome").resolve("knowledge");
    }

    @Override
    public List<Doc> search(Query query, int max) {
        List<Loaded> all = loaded();
        List<Doc> out = new ArrayList<>();
        for (String pack : all.stream().map(Loaded::pack).distinct().toList()) {
            List<GuideFiles.Guide> guides = all.stream().filter(l -> l.pack().equals(pack)).map(Loaded::guide).toList();
            out.addAll(GuideFiles.search(guides, query, max,
                    SITE.equals(pack) ? "Guide approved by the administrators" : "Knowledge pack '" + pack + "', guide"));
        }
        out.sort(Comparator.comparingDouble(Doc::score).reversed());
        return out.size() > max ? out.subList(0, max) : out;
    }

    List<GuideFiles.Guide> guides() {
        return loaded().stream().map(Loaded::guide).toList();
    }

    private List<Loaded> loaded() {
        List<Loaded> l = loaded;
        if (l == null) {
            l = load();
            loaded = l;
        }
        return l;
    }

    /** Reads the packs again: after an install, a removal or an approved guide. */
    public void reload() {
        loaded = null;
    }

    private static List<Loaded> load() {
        List<Loaded> out = new ArrayList<>();
        for (Path dir : packDirs()) {
            for (Path file : guideFiles(dir)) {
                try {
                    String id = String.valueOf(file.getFileName()).replaceFirst("\\.md$", "");
                    out.add(new Loaded(String.valueOf(dir.getFileName()),
                            GuideFiles.parse(id, Files.readString(file, StandardCharsets.UTF_8))));
                } catch (IOException e) {
                    java.util.logging.Logger.getLogger(KnowledgePacks.class.getName())
                            .warning("Cannot read MajorDome guide " + file + ": " + e);
                }
            }
        }
        return List.copyOf(out);
    }

    private static List<Path> packDirs() {
        List<Path> out = new ArrayList<>();
        Path root = root();
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path d : dirs) {
                if (ID.matcher(String.valueOf(d.getFileName())).matches()) {
                    out.add(d);
                }
            }
        } catch (IOException e) {
            return out;
        }
        out.sort(Comparator.comparing(p -> String.valueOf(p.getFileName())));
        return out;
    }

    private static List<Path> guideFiles(Path dir) {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.md")) {
            files.forEach(out::add);
        } catch (IOException e) {
            return out;
        }
        out.sort(Comparator.comparing(p -> String.valueOf(p.getFileName())));
        return out;
    }

    /** The installed packs, the approved guides first. */
    public List<Pack> list() {
        List<Pack> out = new ArrayList<>();
        for (Path dir : packDirs()) {
            String id = String.valueOf(dir.getFileName());
            String title = id;
            String version = "";
            String license = "";
            Path manifest = dir.resolve("pack.json");
            if (Files.isRegularFile(manifest)) {
                try {
                    var m = Json.parse(Files.readString(manifest, StandardCharsets.UTF_8));
                    title = m.path("title").asText(id);
                    version = m.path("version").asText("");
                    license = m.path("license").asText("");
                } catch (IOException | RuntimeException e) {
                    // a pack without a readable manifest is still searched
                }
            }
            out.add(new Pack(id, SITE.equals(id) ? "Approved by the administrators" : title, version, license,
                    guideFiles(dir).size()));
        }
        out.sort(Comparator.comparing((Pack p) -> !SITE.equals(p.id())).thenComparing(Pack::id));
        return out;
    }

    /**
     * Downloads a pack (a zip of guides, with an optional {@code pack.json}: id, title, version, license) and
     * installs it in place of the one with the same id, if its SHA-256 is {@code sha256}. Administrators only.
     */
    public Pack install(String url, String sha256) throws IOException, InterruptedException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        URI uri = URI.create(url.trim());
        if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()) && !"file".equals(uri.getScheme())) {
            throw new IOException("The pack URL must be https:// (or http://, file://)");
        }
        String expected = Util.fixNull(sha256).trim().toLowerCase(Locale.ROOT);
        if (!expected.matches("[0-9a-f]{64}")) {
            throw new IOException("The SHA-256 of the pack is needed: 64 hexadecimal characters");
        }
        byte[] zip = download(uri);
        String actual = HexFormat.of().formatHex(sha256(zip));
        if (!actual.equals(expected)) {
            throw new IOException("The pack's SHA-256 is " + actual + ", not the expected one: not installed");
        }
        String fallbackId = String.valueOf(Path.of(uri.getPath()).getFileName()).toLowerCase(Locale.ROOT)
                .replaceFirst("\\.zip$", "").replaceAll("[^a-z0-9-]", "-");
        Path tmp = Files.createTempDirectory(Files.createDirectories(root()), ".install-");
        try {
            String id = unzip(zip, tmp, fallbackId);
            if (SITE.equals(id)) {
                throw new IOException("'" + SITE + "' is the id of the approved guides: a pack cannot use it");
            }
            Path target = root().resolve(id);
            if (Files.exists(target)) {
                Util.deleteRecursive(target.toFile());
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            reload();
            AuditLog.get().append("knowledge_pack_installed", Jenkins.getAuthentication2().getName(),
                    Json.object().put("pack", id).put("url", url).put("sha256", actual));
            return list().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
        } finally {
            if (Files.exists(tmp)) {
                Util.deleteRecursive(tmp.toFile());
            }
        }
    }

    public boolean remove(String id) throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        if (!ID.matcher(Util.fixNull(id)).matches()) {
            return false;
        }
        Path dir = root().resolve(id);
        if (!Files.isDirectory(dir)) {
            return false;
        }
        Util.deleteRecursive(dir.toFile());
        reload();
        AuditLog.get().append("knowledge_pack_removed", Jenkins.getAuthentication2().getName(),
                Json.object().put("pack", id));
        return true;
    }

    /** Saves a guide in the pack of approved guides; returns its file name. */
    String addSiteGuide(String title, String keywords, String body) throws IOException {
        Path dir = Files.createDirectories(root().resolve(SITE));
        String base = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        base = base.isEmpty() ? "guide" : base.substring(0, Math.min(60, base.length()));
        String name = base + ".md";
        for (int i = 2; Files.exists(dir.resolve(name)); i++) {
            name = base + "-" + i + ".md";
        }
        Files.writeString(dir.resolve(name), GuideFiles.format(title, keywords, body), StandardCharsets.UTF_8);
        reload();
        return name;
    }

    private static byte[] download(URI uri) throws IOException, InterruptedException {
        if ("file".equals(uri.getScheme())) {
            Path p = Path.of(uri);
            if (Files.size(p) > MAX_ZIP) {
                throw new IOException("The pack is larger than " + MAX_ZIP / 1024 / 1024 + " MB");
            }
            return Files.readAllBytes(p);
        }
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20)).build();
        HttpResponse<InputStream> rsp = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5)).GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = rsp.body()) {
            if (rsp.statusCode() != 200) {
                throw new IOException("HTTP " + rsp.statusCode() + " downloading " + uri);
            }
            return readAtMost(in, MAX_ZIP, "The pack is larger than " + MAX_ZIP / 1024 / 1024 + " MB");
        }
    }

    /**
     * Extracts the guides ({@code *.md}) and {@code pack.json} of a zip, at its top or in one folder; nothing
     * else, no paths, nothing too large. Returns the pack id.
     */
    static String unzip(byte[] zip, Path into, String fallbackId) throws IOException {
        String id = null;
        int guides = 0;
        try (ZipInputStream in = new ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (e.isDirectory()) {
                    continue;
                }
                String name = e.getName().replace('\\', '/');
                String[] parts = name.split("/");
                if (parts.length > 2 || name.contains("..")) {
                    continue; // only the top and one folder
                }
                String file = parts[parts.length - 1];
                if (file.equals("pack.json")) {
                    var m = Json.parse(new String(readAtMost(in, MAX_GUIDE, "pack.json is too large"), StandardCharsets.UTF_8));
                    id = m.path("id").asText(null);
                    Files.writeString(into.resolve("pack.json"), Json.write(m), StandardCharsets.UTF_8);
                } else if (FILE.matcher(file).matches()) {
                    if (++guides > MAX_GUIDES) {
                        throw new IOException("The pack has more than " + MAX_GUIDES + " guides");
                    }
                    byte[] text = readAtMost(in, MAX_GUIDE, file + " is larger than " + MAX_GUIDE / 1024 + " KB");
                    Files.write(into.resolve(file), text);
                }
            }
        }
        if (guides == 0) {
            throw new IOException("The zip holds no guides (*.md)");
        }
        String chosen = id == null ? fallbackId : id;
        if (chosen == null || !ID.matcher(chosen).matches()) {
            throw new IOException("Not a valid pack id: '" + chosen + "' (lowercase letters, digits and '-')");
        }
        return chosen;
    }

    private static byte[] readAtMost(InputStream in, long max, String tooLarge) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        for (int n; (n = in.read(buf)) > 0; ) {
            total += n;
            if (total > max) {
                throw new IOException(tooLarge);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
