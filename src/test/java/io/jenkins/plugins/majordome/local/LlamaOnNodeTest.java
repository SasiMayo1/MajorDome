package io.jenkins.plugins.majordome.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.apache.tools.tar.TarConstants;
import org.apache.tools.tar.TarEntry;
import org.apache.tools.tar.TarOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Installing, starting and stopping llama-server on a node, without a real release or a real llama-server. */
class LlamaOnNodeTest {

    @TempDir
    Path tmp;

    /** An archive with the layout of the llama-server workflow's: one directory, llama-server and LICENSE. */
    static byte[] release(String script, Map<String, String> extra) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarOutputStream tar = new TarOutputStream(new GZIPOutputStream(bytes))) {
            tar.setLongFileMode(TarOutputStream.LONGFILE_GNU);
            file(tar, "llama-server-b1-linux-amd64/llama-server", script, 0755);
            file(tar, "llama-server-b1-linux-amd64/LICENSE", "MIT", 0644);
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

    static String sha256(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    @Test
    void theArchiveIsExtractedWithoutItsTopDirectory() throws Exception {
        Path out = tmp.resolve("engine");
        LlamaOnNode.extract(new ByteArrayInputStream(release("#!/bin/sh\n", Map.of())), out);
        assertTrue(Files.isExecutable(out.resolve("llama-server")));
        assertEquals("MIT", Files.readString(out.resolve("LICENSE")));
    }

    @Test
    void anArchiveCannotWriteOutsideItsDirectoryNorHoldLinks() throws Exception {
        byte[] evil = release("#!/bin/sh\n", Map.of("top/../../evil.txt", "x"));
        assertThrows(IOException.class, () -> LlamaOnNode.extract(new ByteArrayInputStream(evil), tmp.resolve("e1")));
        assertFalse(Files.exists(tmp.resolve("evil.txt")));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarOutputStream tar = new TarOutputStream(new GZIPOutputStream(bytes))) {
            TarEntry link = new TarEntry("top/llama-server", TarConstants.LF_SYMLINK);
            link.setLinkName("/bin/sh");
            tar.putNextEntry(link);
            tar.closeEntry();
        }
        assertThrows(IOException.class,
                () -> LlamaOnNode.extract(new ByteArrayInputStream(bytes.toByteArray()), tmp.resolve("e2")));
        assertThrows(IOException.class, () -> LlamaOnNode.inside(tmp, "../x"));
    }

    @Test
    void platforms() throws Exception {
        assertEquals("amd64", LlamaOnNode.platform("Linux", "amd64"));
        assertEquals("arm64", LlamaOnNode.platform("Linux", "aarch64"));
        assertThrows(IOException.class, () -> LlamaOnNode.platform("Windows 11", "amd64"));
        assertThrows(IOException.class, () -> LlamaOnNode.platform("Linux", "s390x"));
    }

    @Test
    void theBuildFollowsTheCpuFlags() {
        String haswell = "processor\t: 0\nflags\t\t: fpu sse4_2 avx avx2 fma f16c bmi1 bmi2 lzcnt\n\nprocessor\t: 1\n";
        assertEquals("amd64", LlamaOnNode.variant("amd64", haswell));
        // kvm64, the generic CPU model of many virtual machines: no AVX at all
        String kvm64 = "flags\t\t: fpu vme de pse tsc msr pae mce cx8 apic sep mtrr pge mca cmov pat pse36 clflush"
                + " mmx fxsr sse sse2 syscall nx lm rep_good nopl cpuid pni cx16 x2apic hypervisor lahf_lm\n";
        assertEquals("amd64-compat", LlamaOnNode.variant("amd64", kvm64));
        assertEquals("amd64-avx", LlamaOnNode.variant("amd64", "flags : avx avx2 fma f16c sse4_2\n"), "no BMI2");
        // Xeon E3-1245 V2 (Ivy Bridge): AVX and F16C, no AVX2 nor FMA
        String ivyBridge = "flags\t\t: fpu vme sse sse2 ssse3 sse4_1 sse4_2 popcnt aes xsave avx f16c rdrand lahf_lm\n";
        assertEquals("amd64-avx", LlamaOnNode.variant("amd64", ivyBridge));
        assertEquals("amd64-compat", LlamaOnNode.variant("amd64", "flags : sse sse2 sse4_2 avx\n"), "no F16C");
        assertEquals("amd64-compat", LlamaOnNode.variant("amd64", ""), "cannot tell: the one that runs everywhere");
        String neoverse = "Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm"
                + " lrcpc dcpop asimddp\n";
        assertEquals("arm64", LlamaOnNode.variant("arm64", neoverse));
        String pi4 = "Features\t: fp asimd evtstrm crc32 cpuid\n";
        assertEquals("arm64-compat", LlamaOnNode.variant("arm64", pi4));
    }

    @Test
    void aDownloadWithTheWrongChecksumIsRejected() throws Exception {
        byte[] archive = release("#!/bin/sh\n", Map.of());
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = serve(archive, requests);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/llama-server.tar.gz";
            Path dir = tmp.resolve("node");
            IOException e = assertThrows(IOException.class,
                    () -> new LlamaOnNode.InstallEngine(url, "00".repeat(32), null, 0).invoke(dir.toFile(), null));
            assertTrue(e.getMessage().contains("SHA-256"), e.getMessage());
            assertFalse(Files.exists(dir.resolve(LlamaOnNode.ENGINE)), "nothing installed");
            assertFalse(Files.exists(dir.resolve(LlamaOnNode.PART)), "download deleted");

            new LlamaOnNode.InstallEngine(url, sha256(archive), null, 0).invoke(dir.toFile(), null);
            assertTrue(Files.isExecutable(dir.resolve("engine/llama-server")));
            assertFalse(Files.exists(dir.resolve(LlamaOnNode.PART)));
            assertFalse(Files.exists(dir.resolve("engine.tar.gz")), "the archive is not kept");

            // A model: checked, kept, and not downloaded again.
            String model = "models/m.gguf";
            new LlamaOnNode.Download(url, sha256(archive), archive.length, model, null, 0).invoke(dir.toFile(), null);
            assertEquals(archive.length, Files.size(dir.resolve(model)));
            int before = requests.get();
            new LlamaOnNode.Download(url, sha256(archive), archive.length, model, null, 0).invoke(dir.toFile(), null);
            assertEquals(before, requests.get(), "a model already there is kept");
            assertThrows(IOException.class, () -> new LlamaOnNode.Download(url, sha256(archive), 1, "../out.gguf",
                    null, 0).invoke(dir.toFile(), null));
        } finally {
            server.stop(0);
        }
    }

    static HttpServer serve(byte[] body, AtomicInteger requests) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.createContext("/", x -> {
            requests.incrementAndGet();
            x.sendResponseHeaders(200, body.length);
            try (OutputStream o = x.getResponseBody()) {
                o.write(body);
            }
        });
        s.start();
        return s;
    }

    /**
     * llama-server stand-in: records its arguments, then serves /health with Python until it is stopped. Run from
     * the node's directory, where the presets are.
     */
    static final String FAKE_SERVER = """
            #!/bin/sh
            echo "$@" > args.txt
            port=""
            while [ $# -gt 0 ]; do
              [ "$1" = "--port" ] && port="$2"
              shift
            done
            mkdir -p www && echo ok > www/health
            cd www && exec python3 -m http.server --bind 127.0.0.1 "$port"
            """;

    static boolean hasPython() throws Exception {
        try {
            return new ProcessBuilder("python3", "--version").start().waitFor() == 0;
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void startsOnLoopbackWithThePresetsAndStops() throws Exception {
        Assumptions.assumeTrue(hasPython(), "needs python3");
        Path dir = tmp.resolve("node");
        LlamaOnNode.extract(new ByteArrayInputStream(release(FAKE_SERVER, Map.of())), dir.resolve(LlamaOnNode.ENGINE));
        int port;
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            port = free.getLocalPort();
        }
        long pid = new LlamaOnNode.Start(port, 30).invoke(dir.toFile(), null);
        try {
            assertTrue(pid > 0);
            assertTrue(LlamaOnNode.answers(port));
            String args = Files.readString(dir.resolve("args.txt"));
            assertTrue(args.contains("--host 127.0.0.1 --port " + port), args);
            assertTrue(args.contains("--models-preset " + dir.resolve(LlamaOnNode.PRESETS)), args);
            assertTrue(Files.exists(dir.resolve(LlamaOnNode.PRESETS)), "an empty preset file, when there is none");
            assertEquals(-1L, new LlamaOnNode.Start(port, 30).invoke(dir.toFile(), null), "already running: reused");
        } finally {
            assertTrue(new LlamaOnNode.Stop().invoke(dir.toFile(), null));
        }
        for (int i = 0; i < 20 && LlamaOnNode.answers(port); i++) {
            Thread.sleep(250);
        }
        assertFalse(LlamaOnNode.answers(port), "stopped");
        assertFalse(new LlamaOnNode.Stop().invoke(dir.toFile(), null), "nothing left to stop");
    }

    @Test
    void aProcessOfTheSamePidButAnotherStartIsLeftAlone() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("node"));
        long self = ProcessHandle.current().pid();
        Files.writeString(dir.resolve(LlamaOnNode.PID), self + " 1");
        assertFalse(new LlamaOnNode.Stop().invoke(dir.toFile(), null));
        assertTrue(ProcessHandle.current().isAlive());
        assertFalse(Files.exists(dir.resolve(LlamaOnNode.PID)));
    }

    /** A file of {@code bytes} that takes no disk space: the size of a real model, for the download to keep it. */
    static void sparse(Path file, long bytes) throws IOException {
        Files.createDirectories(file.getParent());
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "rw")) {
            f.setLength(bytes);
        }
    }
}
