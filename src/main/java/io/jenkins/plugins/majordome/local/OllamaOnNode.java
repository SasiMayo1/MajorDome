package io.jenkins.plugins.majordome.local;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import hudson.remoting.VirtualChannel;
import io.airlift.compress.zstd.ZstdInputStream;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import jenkins.MasterToSlaveFileCallable;
import jenkins.security.MasterToSlaveCallable;
import org.apache.tools.tar.TarEntry;
import org.apache.tools.tar.TarInputStream;

/**
 * What runs on the node that hosts Ollama (an agent, or the controller): find the platform, download and
 * verify a release, extract the CPU part of it, start and stop {@code ollama serve}, and pass an HTTP request
 * to it. The files live in the directory the callables are given: {@code bin/…} and {@code lib/…} under
 * {@code dist}, the models under {@code models}.
 */
final class OllamaOnNode {

    private OllamaOnNode() {}

    /** Inside the node's directory: the extracted release, the models, the log and the process id. */
    static final String DIST = "dist";
    static final String MODELS = "models";
    static final String LOG = "ollama.log";
    static final String PID = "ollama.pid";
    static final String PART = "download.part";
    static final String TOTAL = "download.total";

    /** "amd64" or "arm64" for a Linux node; anything else cannot run the releases MajorDome installs. */
    static final class Platform extends MasterToSlaveCallable<String, IOException> {
        private static final long serialVersionUID = 1L;

        @Override
        @SuppressFBWarnings(value = "DMI_HARDCODED_ABSOLUTE_FILENAME", justification = "musl's loader is always in /lib")
        public String call() throws IOException {
            return platform(System.getProperty("os.name", ""), System.getProperty("os.arch", ""), isMusl(Path.of("/lib")));
        }
    }

    /**
     * Whether the C library is musl (Alpine Linux, e.g. the {@code jenkins/agent:alpine} images): its loader is
     * {@code /lib/ld-musl-<arch>.so.1}. Ollama's releases are built for glibc and stop at once on musl
     * ("Error relocating …: symbol not found").
     */
    static boolean isMusl(Path lib) {
        String[] names = lib.toFile().list();
        if (names == null) {
            return false;
        }
        for (String name : names) {
            if (name.startsWith("ld-musl-")) {
                return true;
            }
        }
        return false;
    }

    static String platform(String osName, String osArch) throws IOException {
        return platform(osName, osArch, false);
    }

    static String platform(String osName, String osArch, boolean musl) throws IOException {
        if (!osName.toLowerCase(Locale.ROOT).contains("linux")) {
            throw new IOException("MajorDome can install Ollama only on Linux; this node runs " + osName
                    + ". Install Ollama there by hand and enter its address instead.");
        }
        if (musl) {
            throw new IOException("This node runs Alpine Linux (musl), and Ollama's releases need glibc: choose an"
                    + " agent on Debian, Ubuntu or RHEL (e.g. the jenkins/agent image without -alpine).");
        }
        return switch (osArch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "amd64";
            case "aarch64", "arm64" -> "arm64";
            default -> throw new IOException("Ollama has no Linux release for the CPU architecture " + osArch);
        };
    }

    /** Downloads {@code url} into the directory, checks its SHA-256, and extracts it into {@link #DIST}. */
    static final class Install extends MasterToSlaveFileCallable<Void> {
        private static final long serialVersionUID = 1L;
        private final String url;
        private final String sha256;
        @CheckForNull
        private final String proxyHost;
        private final int proxyPort;

        Install(String url, String sha256, @CheckForNull String proxyHost, int proxyPort) {
            this.url = url;
            this.sha256 = sha256;
            this.proxyHost = proxyHost;
            this.proxyPort = proxyPort;
        }

        @Override
        public Void invoke(File dir, VirtualChannel channel) throws IOException, InterruptedException {
            Path root = dir.toPath();
            Files.createDirectories(root);
            Path part = root.resolve(PART);
            HttpClient.Builder http = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(30));
            if (proxyHost != null) {
                http.proxy(ProxySelector.of(new InetSocketAddress(proxyHost, proxyPort)));
            }
            HttpResponse<InputStream> rsp = http.build().send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (rsp.statusCode() != 200) {
                rsp.body().close();
                throw new IOException("Downloading " + url + " failed: HTTP " + rsp.statusCode());
            }
            Files.writeString(root.resolve(TOTAL),
                    Long.toString(rsp.headers().firstValueAsLong("Content-Length").orElse(-1)));
            MessageDigest digest = sha256();
            try (InputStream in = new DigestInputStream(rsp.body(), digest);
                    OutputStream out = Files.newOutputStream(part)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (Thread.interrupted()) {
                        throw new InterruptedException("download cancelled");
                    }
                    out.write(buf, 0, n);
                }
            } catch (IOException | InterruptedException e) {
                Files.deleteIfExists(part);
                throw e;
            }
            String got = HexFormat.of().formatHex(digest.digest());
            if (!got.equalsIgnoreCase(sha256)) {
                Files.deleteIfExists(part);
                throw new IOException("The download of " + url + " does not have the expected SHA-256 (expected "
                        + sha256 + ", got " + got + "): it was deleted and nothing was installed.");
            }
            Path fresh = root.resolve(DIST + ".new");
            deleteRecursively(fresh);
            try (InputStream in = Files.newInputStream(part)) {
                extract(in, fresh);
            }
            Path dist = root.resolve(DIST);
            deleteRecursively(dist);
            Files.move(fresh, dist);
            Files.deleteIfExists(part);
            Files.deleteIfExists(root.resolve(TOTAL));
            return null;
        }
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /**
     * Extracts a {@code .tar.zst} release into {@code target}, without the GPU libraries: they are in
     * subdirectories of {@code lib/ollama} (cuda_v12, cuda_v13, rocm, vulkan…), about 2.5 GB that a CPU never
     * loads. Entries that would land outside {@code target} stop the extraction.
     */
    static void extract(InputStream tarZst, Path target) throws IOException {
        Path root = target.toAbsolutePath().normalize();
        Files.createDirectories(root);
        try (TarInputStream tar = new TarInputStream(new ZstdInputStream(new BufferedInputStream(tarZst, 1 << 16)))) {
            TarEntry e;
            while ((e = tar.getNextEntry()) != null) {
                String name = withoutDot(e.getName());
                if (name.isEmpty() || !wanted(name)) {
                    continue;
                }
                Path p = inside(root, name);
                if (e.isDirectory()) {
                    Files.createDirectories(p);
                    continue;
                }
                Path parent = p.getParent();
                if (parent == null) {
                    throw new IOException("Unsafe path in the archive: " + e.getName());
                }
                Files.createDirectories(parent);
                if (e.isSymbolicLink()) {
                    Path link = Path.of(e.getLinkName());
                    if (link.isAbsolute() || !parent.resolve(link).normalize().startsWith(root)) {
                        throw new IOException("Unsafe link in the archive: " + e.getName() + " -> " + e.getLinkName());
                    }
                    Files.deleteIfExists(p);
                    Files.createSymbolicLink(p, link);
                } else if (e.isLink()) {
                    Files.copy(inside(root, withoutDot(e.getLinkName())), p, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.copy(tar, p, StandardCopyOption.REPLACE_EXISTING);
                    if ((e.getMode() & 0111) != 0 && !p.toFile().setExecutable(true, false)) {
                        throw new IOException("Cannot make " + p + " executable");
                    }
                }
            }
        }
    }

    /** Everything but the GPU libraries in subdirectories of {@code lib/ollama}. */
    static boolean wanted(String name) {
        String lib = "lib/ollama/";
        return !name.startsWith(lib) || !name.substring(lib.length()).contains("/");
    }

    private static String withoutDot(String name) {
        String n = name;
        while (n.startsWith("./")) {
            n = n.substring(2);
        }
        return n;
    }

    private static Path inside(Path root, String name) throws IOException {
        Path p = root.resolve(name).normalize();
        if (!p.startsWith(root)) {
            throw new IOException("Unsafe path in the archive: " + name);
        }
        return p;
    }

    static void deleteRecursively(Path p) throws IOException {
        if (!Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try (var children = Files.list(p)) {
                for (Path c : (Iterable<Path>) children::iterator) {
                    deleteRecursively(c);
                }
            }
        }
        Files.delete(p);
    }

    /** Whether an Ollama answers on 127.0.0.1:{@code port} of the machine this runs on. */
    static boolean answers(int port) {
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/api/version")
                    .toURL().openConnection();
            c.setConnectTimeout(1000);
            c.setReadTimeout(2000);
            try {
                return c.getResponseCode() == 200;
            } finally {
                c.disconnect();
            }
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Starts {@code dist/bin/ollama serve} on 127.0.0.1:{@code port}, unless an Ollama answers there already,
     * and waits until it answers. Returns the process id, or -1 when it was already running. The process outlives
     * the agent connection: on reconnect it is found answering and reused.
     */
    static final class Start extends MasterToSlaveFileCallable<Long> {
        private static final long serialVersionUID = 1L;
        private final int port;
        private final Map<String, String> env;
        private final int waitSeconds;

        Start(int port, Map<String, String> env, int waitSeconds) {
            this.port = port;
            this.env = Map.copyOf(env);
            this.waitSeconds = waitSeconds;
        }

        @Override
        public Long invoke(File dir, VirtualChannel channel) throws IOException, InterruptedException {
            if (answers(port)) {
                return -1L;
            }
            Path root = dir.toPath();
            Path bin = root.resolve(DIST).resolve("bin").resolve("ollama");
            if (!Files.isExecutable(bin)) {
                throw new IOException("Ollama is not installed in " + root.resolve(DIST));
            }
            Files.createDirectories(root.resolve(MODELS));
            ProcessBuilder pb = new ProcessBuilder(bin.toString(), "serve");
            pb.environment().putAll(env);
            pb.environment().put("OLLAMA_HOST", "127.0.0.1:" + port); // never reachable from the network
            pb.environment().put("OLLAMA_MODELS", root.resolve(MODELS).toString());
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(root.resolve(LOG).toFile()));
            Process p = pb.start();
            p.getOutputStream().close();
            // With its start time: a pid alone may be recycled by another process after a reboot.
            Files.writeString(root.resolve(PID), p.pid() + " "
                    + p.info().startInstant().map(java.time.Instant::toEpochMilli).orElse(0L));
            for (int i = 0; i < waitSeconds * 4; i++) {
                if (answers(port)) {
                    return p.pid();
                }
                if (!p.isAlive()) {
                    throw new IOException("Ollama stopped right after starting (exit code " + p.exitValue() + "): "
                            + tail(root.resolve(LOG)));
                }
                Thread.sleep(250);
            }
            p.destroy();
            throw new IOException("Ollama did not answer on port " + port + " within " + waitSeconds + " s: "
                    + tail(root.resolve(LOG)));
        }
    }

    /** Stops the Ollama started by {@link Start}, if it still runs. Returns whether one was stopped. */
    static final class Stop extends MasterToSlaveFileCallable<Boolean> {
        private static final long serialVersionUID = 1L;

        @Override
        public Boolean invoke(File dir, VirtualChannel channel) throws IOException, InterruptedException {
            Path pidFile = dir.toPath().resolve(PID);
            if (!Files.exists(pidFile)) {
                return false;
            }
            long pid;
            long started;
            try {
                String[] parts = Files.readString(pidFile).strip().split("\\s+");
                pid = Long.parseLong(parts[0]);
                started = parts.length > 1 ? Long.parseLong(parts[1]) : -1;
            } catch (NumberFormatException e) {
                Files.delete(pidFile);
                return false;
            }
            Optional<ProcessHandle> h = ProcessHandle.of(pid);
            boolean stopped = false;
            // Only our own process: a recycled pid may now belong to anything else.
            if (h.isPresent() && h.get().info().startInstant().map(java.time.Instant::toEpochMilli)
                    .map(t -> t == started).orElse(false)) {
                List<ProcessHandle> children = h.get().descendants().toList();
                h.get().destroy();
                children.forEach(ProcessHandle::destroy);
                for (int i = 0; i < 40 && h.get().isAlive(); i++) {
                    Thread.sleep(250);
                }
                if (h.get().isAlive()) {
                    h.get().destroyForcibly();
                }
                stopped = true;
            }
            Files.delete(pidFile);
            return stopped;
        }
    }

    static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 15), lines.size()));
        } catch (IOException e) {
            return "(no log)";
        }
    }

    /**
     * Passes one HTTP request to the Ollama on 127.0.0.1:{@code port} of the node and writes the answer to
     * {@code out}: a line with the status, a line with the content type, then the body as it arrives, so that
     * streamed replies stay streamed.
     */
    static final class Forward extends MasterToSlaveCallable<Void, IOException> {
        private static final long serialVersionUID = 1L;
        private final int port;
        private final String method;
        private final String uri;
        @CheckForNull
        private final String contentType;
        private final byte[] body;
        private final OutputStream out;

        Forward(int port, String method, String uri, @CheckForNull String contentType, byte[] body, OutputStream out) {
            this.port = port;
            this.method = method;
            this.uri = uri;
            this.contentType = contentType;
            this.body = body.clone();
            this.out = out;
        }

        @Override
        public Void call() throws IOException {
            try (OutputStream o = out) {
                HttpURLConnection c;
                int status;
                try {
                    c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + uri).toURL().openConnection();
                    c.setRequestMethod(method);
                    c.setConnectTimeout(5000);
                    c.setReadTimeout(0); // a long answer on a CPU takes minutes
                    if (contentType != null) {
                        c.setRequestProperty("Content-Type", contentType);
                    }
                    if (body.length > 0) {
                        c.setDoOutput(true);
                        c.setFixedLengthStreamingMode(body.length);
                        try (OutputStream req = c.getOutputStream()) {
                            req.write(body);
                        }
                    }
                    status = c.getResponseCode();
                } catch (IOException e) {
                    o.write(("502\ntext/plain\nOllama does not answer on the node: " + e.getMessage())
                            .getBytes(StandardCharsets.UTF_8));
                    return null;
                }
                String type = c.getContentType();
                o.write((status + "\n" + (type == null ? "" : type) + "\n").getBytes(StandardCharsets.UTF_8));
                o.flush();
                try (InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
                    if (in != null) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            o.write(buf, 0, n);
                            o.flush();
                        }
                    }
                } finally {
                    c.disconnect();
                }
            }
            return null;
        }
    }
}
