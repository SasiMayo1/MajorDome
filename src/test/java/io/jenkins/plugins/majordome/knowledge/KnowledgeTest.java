package io.jenkins.plugins.majordome.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider;
import io.jenkins.plugins.majordome.tools.builtin.ProposeGuideToolAccess;
import io.jenkins.plugins.majordome.util.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Knowledge packs, guides proposed by the assistant and approved by administrators, semantic search. */
@WithJenkins
class KnowledgeTest {

    private JenkinsRule j;

    @TempDir
    Path tmp;

    @BeforeEach
    void setUp(JenkinsRule rule) {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ).everywhere().to("dev"));
    }

    private static <T> T as(String user, java.util.concurrent.Callable<T> call) throws Exception {
        try (ACLContext ignored = ACL.as2(User.getById(user, true).impersonate2())) {
            return call.call();
        }
    }

    private static byte[] zip(Map<String, String> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> f : files.entrySet()) {
                z.putNextEntry(new ZipEntry(f.getKey()));
                z.write(f.getValue().getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private record Packed(String url, String sha256) {}

    private Packed pack(String name, Map<String, String> files) throws Exception {
        byte[] data = zip(files);
        Path f = tmp.resolve(name);
        Files.write(f, data);
        return new Packed(f.toUri().toString(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)));
    }

    private static List<String> titles(String question) {
        return Reference.search(question, 5).stream().map(JenkinsDocs.Doc::title).toList();
    }

    @Test
    void aPackIsInstalledFromAVerifiedZipAndSearched() throws Exception {
        Packed p = pack("maven.zip", Map.of(
                "maven/pack.json", "{\"id\":\"maven\",\"title\":\"Maven errors\",\"version\":\"1\",\"license\":\"CC BY\"}",
                "maven/dependency-resolution.md", "# Could not resolve dependencies\nkeywords: maven dipendenze"
                        + " repository nexus\n\nThe artifact is missing from the repositories Maven reads.",
                "maven/../../evil.md", "# Evil\nkeywords: evil\n\nx",
                "maven/run.sh", "rm -rf /"));
        KnowledgePacks packs = KnowledgePacks.get();
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> as("dev", () -> packs.install(p.url(), p.sha256())));
        IOException wrong = assertThrows(IOException.class, () -> as("admin", () -> packs.install(p.url(), "0".repeat(64))));
        assertTrue(wrong.getMessage().contains("not installed"), wrong.getMessage());

        KnowledgePacks.Pack installed = as("admin", () -> packs.install(p.url(), p.sha256()));
        assertEquals(new KnowledgePacks.Pack("maven", "Maven errors", "1", "CC BY", 1), installed);
        Path dir = KnowledgePacks.root().resolve("maven");
        assertFalse(Files.exists(dir.resolve("run.sh")));
        assertFalse(Files.exists(KnowledgePacks.root().resolve("evil.md")));
        assertTrue(titles("maven could not resolve dependencies nexus").contains("Could not resolve dependencies"));

        assertTrue(as("admin", () -> packs.remove("maven")));
        assertFalse(titles("maven could not resolve dependencies nexus").contains("Could not resolve dependencies"));

        Packed empty = pack("empty.zip", Map.of("readme.txt", "nothing"));
        assertThrows(IOException.class, () -> as("admin", () -> packs.install(empty.url(), empty.sha256())));
        Packed site = pack("site.zip", Map.of("pack.json", "{\"id\":\"site\"}", "a.md", "# A\n\nx"));
        assertThrows(IOException.class, () -> as("admin", () -> packs.install(site.url(), site.sha256())));
    }

    @Test
    void theBuildErrorsPackOfTheCatalogIsInstalledAndAnswersBuildLogErrors() throws Exception {
        KnowledgeCatalog.Entry entry = KnowledgeCatalog.entries().stream()
                .filter(e -> e.id().equals("build-errors")).findFirst().orElseThrow();
        JenkinsRule.WebClient admin = j.createWebClient().login("admin");
        String before = admin.goTo("majordome-admin/").asNormalizedText();
        assertTrue(before.contains(entry.title()) && before.contains("Install pack"), before);

        Path zip = tmp.resolve("build-errors.zip");
        Files.write(zip, KnowledgePackFilesTest.build("build-errors"));
        // The zip of the release, offline: the same bytes, so the SHA-256 of the catalog.
        KnowledgePacks.Pack p = as("admin", () -> KnowledgePacks.get().install(zip.toUri().toString(), entry.sha256()));
        assertEquals(7, p.guides());
        // Once a pack is installed the Knowledge section starts closed: read the catalog table itself.
        assertTrue(admin.goTo("majordome-admin/").getElementById("majordome-catalog").getTextContent().contains("Installed"));

        assertEquals("Network, proxy and certificate errors", titles("PKIX path building failed: unable to find valid"
                + " certification path to requested target").get(0));
        assertEquals("Docker errors in builds", titles("permission denied while trying to connect to the Docker daemon"
                + " socket at unix:///var/run/docker.sock").get(0));
        assertEquals("npm, Node.js and Yarn errors", titles("npm ERR! ERESOLVE unable to resolve dependency tree").get(0));
        assertEquals("Python and pip errors", titles("error: externally-managed-environment").get(0));
        assertEquals("Maven build errors", titles("Could not resolve dependencies for project com.acme:app").get(0));
    }

    @Test
    void aGuideTheAssistantProposesIsUsedOnlyOnceAnAdministratorApprovesIt() throws Exception {
        String args = "{\"title\":\"Proxy aziendale per Maven\",\"keywords\":\"maven proxy settings.xml aziendale\","
                + "\"text\":\"Behind the company proxy Maven needs <proxies> in settings.xml. token=abc123secret\"}";
        assertTrue(as("dev", () -> ProposeGuideToolAccess.preview(args)).startsWith("Send this guide to the administrators"));
        as("dev", () -> ProposeGuideToolAccess.perform(args));
        GuideProposals proposals = GuideProposals.get();
        assertEquals(1, proposals.list().size());
        GuideProposals.Proposal p = proposals.list().get(0);
        assertEquals("dev", p.user());
        assertTrue(p.body().contains("token=[REDACTED]"), p.body());
        assertFalse(titles("maven proxy aziendale settings.xml").contains("Proxy aziendale per Maven"), "not before approval");

        assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> as("dev", () -> proposals.approve(p.id())));
        assertTrue(as("admin", () -> proposals.approve(p.id())));
        assertEquals(0, proposals.count());
        assertTrue(titles("maven proxy aziendale settings.xml").contains("Proxy aziendale per Maven"));
        assertEquals("site", KnowledgePacks.get().list().get(0).id());

        as("dev", () -> ProposeGuideToolAccess.perform(args.replace("Proxy aziendale", "Altro")));
        String other = proposals.list().get(0).id();
        assertTrue(as("admin", () -> proposals.reject(other)));
        assertEquals(0, proposals.count());
        assertFalse(as("admin", () -> proposals.approve("../../secrets")));
    }

    @Test
    void semanticSearchFindsAGuideThatSharesNoWordWithTheQuestion() throws Exception {
        // A fake embedding model: texts about horses or zebras point the same way, the rest elsewhere.
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int[] calls = {0};
        server.createContext("/v1/embeddings", ex -> {
            calls[0]++;
            var body = Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var out = Json.object();
            var data = out.putArray("data");
            int index = 0;
            for (var input : body.path("input")) {
                String t = input.asText().toLowerCase(java.util.Locale.ROOT);
                var d = data.addObject().put("index", index++);
                var v = d.putArray("embedding");
                boolean equine = t.contains("zebra") || t.contains("cavall");
                boolean question = t.startsWith("search_query:");
                // Equine texts one way; other guides another; other questions near them, with a direction of
                // their own (once the guides' mean is subtracted, a question unlike every guide is near none).
                v.add(equine ? 1.0 : 0.0).add(equine ? 0.0 : 1.0).add(!equine && question ? 1.0 : 0.0);
            }
            byte[] rsp = Json.write(out).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, rsp.length);
            ex.getResponseBody().write(rsp);
            ex.close();
        });
        server.start();
        try {
            Packed p = pack("animals.zip", Map.of("stalla.md", "# Stalla\nkeywords: fieno\n\nIl cavallo mangia fieno."));
            as("admin", () -> KnowledgePacks.get().install(p.url(), p.sha256()));
            assertTrue(titles("zebra striata").isEmpty(), "no shared word, and semantic search is off: " + titles("zebra striata"));

            MajorDomeConfiguration.get().setProvider(new OpenAiCompatibleProvider(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "qwen2.5:3b"));
            MajorDomeConfiguration.get().setEmbeddingModel("fake-embed");
            titles("zebra striata"); // the guides are embedded in the background
            Semantic.get().awaitIndexed();
            assertEquals(List.of("Stalla"), titles("zebra striata"));
            assertTrue(titles("motore diesel").isEmpty());
            assertTrue(calls[0] >= 2);

            // After a restart the guides are not embedded again: their vectors were saved.
            java.nio.file.Path saved = Semantic.storeFor(j.jenkins.getRootDir().toPath(), "fake-embed");
            assertTrue(java.nio.file.Files.isRegularFile(saved), saved.toString());
            int before = calls[0];
            Semantic restarted = new Semantic("http://127.0.0.1:" + server.getAddress().getPort(), "fake-embed", saved);
            restarted.awaitIndexed();
            assertEquals(Semantic.get().indexed(), restarted.indexed());
            assertEquals(before, calls[0]);
        } finally {
            server.stop(0);
        }
        assertEquals(0.0, Semantic.points(0.1));
        assertEquals(10.0, Semantic.points(0.35), 1e-9);
        assertEquals(1.0, Semantic.cosine(new float[] {1, 2}, new float[] {2, 4}), 1e-6);
    }
}
