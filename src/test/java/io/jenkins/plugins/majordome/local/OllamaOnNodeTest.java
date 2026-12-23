package io.jenkins.plugins.majordome.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.airlift.compress.zstd.ZstdOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import org.apache.tools.tar.TarConstants;
import org.apache.tools.tar.TarEntry;
import org.apache.tools.tar.TarOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Installing, starting and stopping Ollama on a node, without a real release or a real Ollama. */
class OllamaOnNodeTest {

    @TempDir
    Path tmp;

    /** A release with the layout of Ollama's: bin/ollama, CPU libraries, a link, and GPU libraries. */
    static byte[] release(String ollamaScript, Map<String, String> extra) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarOutputStream tar = new TarOutputStream(new ZstdOutputStream(bytes))) {
            tar.setLongFileMode(TarOutputStream.LONGFILE_GNU);
            file(tar, "./bin/ollama", ollamaScript, 0755);
            file(tar, "./lib/ollama/libggml-base.so.1.0.0", "cpu", 0644);
            TarEntry link = new TarEntry("./lib/ollama/libggml-base.so", TarConstants.LF_SYMLINK);
            link.setLinkName("libggml-base.so.1.0.0");
            tar.putNextEntry(link);
            tar.closeEntry();
            file(tar, "./lib/ollama/cuda_v12/libggml-cuda.so", "gpu", 0644);
            for (Map.Entry<String, String> e : extra.entrySet()) {
                file(tar, e.getKey(), e.getValue(), 0644);
            }
        }
        return bytes.toByteArray();
    }

    private static void file(TarOutputStream tar, String name, String content, int mode) throws IOException {
        byte[] b = content.getBytes(StandardCharsets.UTF_8);
        TarEntry e = new TarEntry(name);
        e.setSize(b.length);
        e.setMode(mode);
        tar.putNextEntry(e);
        tar.write(b);
        tar.closeEntry();
    }

    @Test
    void onlyTheCpuPartIsExtracted() throws Exception {
        Path out = tmp.resolve("dist");
        OllamaOnNode.extract(new ByteArrayInputStream(release("#!/bin/sh\n", Map.of())), out);
        assertTrue(Files.isExecutable(out.resolve("bin/ollama")));
        assertEquals("cpu", Files.readString(out.resolve("lib/ollama/libggml-base.so")), "the link works");
        assertTrue(Files.isSymbolicLink(out.resolve("lib/ollama/libggml-base.so")));
        assertFalse(Files.exists(out.resolve("lib/ollama/cuda_v12")), "no GPU libraries");
    }

    @Test
    void anArchiveCannotWriteOutsideItsDirectory() throws Exception {
        byte[] evil = release("#!/bin/sh\n", Map.of("../../evil.txt", "x"));
        assertThrows(IOException.class,
                () -> OllamaOnNode.extract(new ByteArrayInputStream(evil), tmp.resolve("dist")));
        assertFalse(Files.exists(tmp.getParent().resolve("evil.txt")));
    }

    @Test
    void platforms() throws Exception {
        assertEquals("amd64", OllamaOnNode.platform("Linux", "amd64"));
        assertEquals("arm64", OllamaOnNode.platform("Linux", "aarch64"));
        assertThrows(IOException.class, () -> OllamaOnNode.platform("Windows 11", "amd64"));
        assertThrows(IOException.class, () -> OllamaOnNode.platform("Linux", "s390x"));
        IOException alpine = assertThrows(IOException.class, () -> OllamaOnNode.platform("Linux", "amd64", true));
        assertTrue(alpine.getMessage().contains("Alpine"), alpine.getMessage());

        Path glibc = Files.createDirectories(tmp.resolve("debian/lib"));
        Files.writeString(glibc.resolve("ld-linux-x86-64.so.2"), "");
        assertFalse(OllamaOnNode.isMusl(glibc));
        Path musl = Files.createDirectories(tmp.resolve("alpine/lib"));
        Files.writeString(musl.resolve("ld-musl-x86_64.so.1"), "");
        assertTrue(OllamaOnNode.isMusl(musl));
        assertFalse(OllamaOnNode.isMusl(tmp.resolve("missing")));
    }

    @Test
    void aDownloadWithTheWrongChecksumIsRejected() throws Exception {
        byte[] archive = release("#!/bin/sh\n", Map.of());
        HttpServer server = serve(archive);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/ollama.tar.zst";
            Path dir = tmp.resolve("node");
            IOException e = assertThrows(IOException.class,
                    () -> new OllamaOnNode.Install(url, "00".repeat(32), null, 0).invoke(dir.toFile(), null));
            assertTrue(e.getMessage().contains("SHA-256"), e.getMessage());
            assertFalse(Files.exists(dir.resolve(OllamaOnNode.DIST)), "nothing installed");
            assertFalse(Files.exists(dir.resolve(OllamaOnNode.PART)), "download deleted");

            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive));
            new OllamaOnNode.Install(url, sha, null, 0).invoke(dir.toFile(), null);
            assertTrue(Files.isExecutable(dir.resolve("dist/bin/ollama")));
            assertFalse(Files.exists(dir.resolve(OllamaOnNode.PART)));
        } finally {
            server.stop(0);
        }
    }

    static HttpServer serve(byte[] body) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.createContext("/", x -> {
            x.sendResponseHeaders(200, body.length);
            try (OutputStream o = x.getResponseBody()) {
                o.write(body);
            }
        });
        s.start();
        return s;
    }

    /** "ollama serve" stand-in: records its environment, then serves /api/version with Python. */
    private static final String FAKE_OLLAMA = """
            #!/bin/sh
            env > "$OLLAMA_MODELS/../env.txt"
            mkdir -p "$OLLAMA_MODELS/../www/api" && echo '{"version":"fake"}' > "$OLLAMA_MODELS/../www/api/version"
            cd "$OLLAMA_MODELS/../www" && exec python3 -m http.server --bind 127.0.0.1 "${OLLAMA_HOST##*:}"
            """;

    @Test
    void startsOnLoopbackWithTheMeasuredSettingsAndStops() throws Exception {
        Assumptions.assumeTrue(new ProcessBuilder("python3", "--version").start().waitFor() == 0, "needs python3");
        Path dir = tmp.resolve("node");
        OllamaOnNode.extract(new ByteArrayInputStream(release(FAKE_OLLAMA, Map.of())), dir.resolve(OllamaOnNode.DIST));
        int port;
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            port = free.getLocalPort();
        }
        long pid = new OllamaOnNode.Start(port, ManagedOllama.environment(), 30).invoke(dir.toFile(), null);
        try {
            assertTrue(pid > 0);
            assertTrue(OllamaOnNode.answers(port));
            String env = Files.readString(dir.resolve("env.txt"));
            assertTrue(env.contains("OLLAMA_HOST=127.0.0.1:" + port), env);
            assertTrue(env.contains("OLLAMA_FLASH_ATTENTION=1"), env);
            assertTrue(env.contains("OLLAMA_KEEP_ALIVE=-1"), env);
            assertEquals(-1L, new OllamaOnNode.Start(port, Map.of(), 30).invoke(dir.toFile(), null),
                    "already running: reused");
        } finally {
            assertTrue(new OllamaOnNode.Stop().invoke(dir.toFile(), null));
        }
        for (int i = 0; i < 20 && OllamaOnNode.answers(port); i++) {
            Thread.sleep(250);
        }
        assertFalse(OllamaOnNode.answers(port), "stopped");
        assertFalse(new OllamaOnNode.Stop().invoke(dir.toFile(), null), "nothing left to stop");
    }
}
