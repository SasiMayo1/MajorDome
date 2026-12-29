package io.jenkins.plugins.majordome.local;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.remoting.VirtualChannel;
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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import jenkins.MasterToSlaveFileCallable;
import jenkins.security.MasterToSlaveCallable;
import org.apache.tools.tar.TarEntry;
import org.apache.tools.tar.TarInputStream;

/**
 * What runs on the node that hosts llama-server (an agent, or the controller): find the platform, download and
 * verify a file, extract the engine, start and stop llama-server, and pass an HTTP request to it. The files live
 * in the directory the callables are given: the engine under {@link #ENGINE}, the models under {@link #MODELS}.
 */
final class LlamaOnNode {

    private LlamaOnNode() {}

    /** Inside the node's directory. */
    static final String ENGINE = "engine";
    static final String MODELS = "models";
    static final String TEMPLATES = "templates";
    static final String PRESETS = "presets.ini";
    static final String LOG = "llama-server.log";
    static final String PID = "llama-server.pid";
    static final String PART = "download.part";
    static final String TOTAL = "download.total";

    /** The exit code of a process the kernel stopped with SIGILL (128 + 4): the CPU lacks an instruction it ran. */
    static final int ILLEGAL_INSTRUCTION = 132;

    /**
     * The build of llama-server for this node: "amd64" or "arm64" when its CPU has the instructions the fast build
     * uses; "amd64-avx" for an x86-64 CPU with AVX but not AVX2 (Intel Sandy Bridge and Ivy Bridge, 2011–2012);
     * else "amd64-compat" or "arm64-compat", which runs on any CPU of the architecture (several times slower).
     */
    static final class Platform extends MasterToSlaveCallable<String, IOException> {
        private static final long serialVersionUID = 1L;

        @Override
        public String call() throws IOException {
            String arch = platform(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
            String cpuinfo;
            try {
                cpuinfo = Files.readString(Path.of("/proc/cpuinfo"), StandardCharsets.ISO_8859_1);
            } catch (IOException e) {
                cpuinfo = ""; // cannot tell: the build that runs everywhere
            }
            return variant(arch, cpuinfo);
        }
    }

    /** "amd64" or "arm64" for a Linux node; anything else cannot run the llama-server MajorDome installs. */
    static String platform(String osName, String osArch) throws IOException {
        if (!osName.toLowerCase(Locale.ROOT).contains("linux")) {
            throw new IOException("MajorDome can install its local model engine only on Linux; this node runs "
                    + osName + ". Choose a Linux agent, or run Ollama there by hand and enter its address below.");
        }
        return switch (osArch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "amd64";
            case "aarch64", "arm64" -> "arm64";
            default -> throw new IOException("There is no llama-server for the CPU architecture " + osArch);
        };
    }

    /**
     * What the fast builds need. On x86-64, AVX2, FMA, F16C and BMI2 (Intel Haswell and AMD Excavator, 2013–2015,
     * and later): a virtual machine with a generic CPU model (kvm64, qemu64) hides them even when the host has
     * them. On arm64, the dot product and half precision of ARMv8.2.
     */
    static final List<String> FAST_AMD64 = List.of("avx2", "fma", "f16c", "bmi2");

    static final List<String> FAST_ARM64 = List.of("asimddp", "fphp", "asimdhp");

    /** What the amd64-avx build needs: the 256-bit floating point of Sandy Bridge, with Ivy Bridge's F16C. */
    static final List<String> AVX_AMD64 = List.of("avx", "f16c", "sse4_2");

    /** {@code arch}, or {@code arch}-compat when the CPU flags of {@code cpuinfo} (/proc/cpuinfo) lack one it needs. */
    static String variant(String arch, String cpuinfo) {
        List<String> needed = arch.equals("amd64") ? FAST_AMD64 : FAST_ARM64;
        // Every core lists the same flags: the first "flags" (x86) or "Features" (ARM) line is enough.
        Matcher m = Pattern.compile("(?m)^(?:flags|Features)\\s*:(.*)$").matcher(cpuinfo);
        if (!m.find()) {
            return arch + "-compat";
        }
        List<String> flags = List.of(m.group(1).trim().split("\\s+"));
        if (flags.containsAll(needed)) {
            return arch;
        }
        return arch.equals("amd64") && flags.containsAll(AVX_AMD64) ? "amd64-avx" : arch + "-compat";
    }

    /**
     * Downloads {@code url} to {@code target} (a path inside the directory), checking its size and SHA-256. The
     * bytes go to {@link #PART} first, whose size the controller reads as the progress; a target that is already
     * there is kept.
     */
    static final class Download extends MasterToSlaveFileCallable<Void> {
        private static final long serialVersionUID = 1L;
        private final String url;
        private final String sha256;
        private final long bytes;
        private final String target;
        @CheckForNull
        private final String proxyHost;
        private final int proxyPort;

        Download(String url, String sha256, long bytes, String target, @CheckForNull String proxyHost, int proxyPort) {
            this.url = url;
            this.sha256 = sha256;
            this.bytes = bytes;
            this.target = target;
            this.proxyHost = proxyHost;
            this.proxyPort = proxyPort;
        }

        @Override
        public Void invoke(File dir, VirtualChannel channel) throws IOException, InterruptedException {
            Path root = dir.toPath();
            Path to = inside(root, target);
            if (Files.exists(to) && (bytes <= 0 || Files.size(to) == bytes)) {
                return null;
            }
            download(root, url, sha256, bytes, to, proxyHost, proxyPort);
            return null;
        }
    }

    static void download(Path root, String url, String sha256, long bytes, Path to, @CheckForNull String proxyHost,
            int proxyPort) throws IOException, InterruptedException {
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
        long total = bytes > 0 ? bytes : rsp.headers().firstValueAsLong("Content-Length").orElse(-1);
        Files.writeString(root.resolve(TOTAL), Long.toString(total));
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
            Files.deleteIfExists(root.resolve(TOTAL));
            throw e;
        }
        String got = HexFormat.of().formatHex(digest.digest());
        if (!got.equalsIgnoreCase(sha256)) {
            Files.deleteIfExists(part);
            Files.deleteIfExists(root.resolve(TOTAL));
            throw new IOException("The download of " + url + " does not have the expected SHA-256 (expected "
                    + sha256 + ", got " + got + "): it was deleted and nothing was installed.");
        }
        Path parent = to.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.move(part, to, StandardCopyOption.REPLACE_EXISTING);
        Files.deleteIfExists(root.resolve(TOTAL));
    }

    /** Downloads the engine's {@code .tar.gz} and extracts it into {@link #ENGINE}, replacing what was there. */
    static final class InstallEngine extends MasterToSlaveFileCallable<Void> {
        private static final long serialVersionUID = 1L;
        private final String url;
        private final String sha256;
        @CheckForNull
        private final String proxyHost;
        private final int proxyPort;

        InstallEngine(String url, String sha256, @CheckForNull String proxyHost, int proxyPort) {
            this.url = url;
            this.sha256 = sha256;
            this.proxyHost = proxyHost;
            this.proxyPort = proxyPort;
        }

        @Override
        public Void invoke(File dir, VirtualChannel channel) throws IOException, InterruptedException {
            Path root = dir.toPath();
            Path archive = root.resolve("engine.tar.gz");
            download(root, url, sha256, -1, archive, proxyHost, proxyPort);
            Path fresh = root.resolve(ENGINE + ".new");
            deleteRecursively(fresh);
            try (InputStream in = Files.newInputStream(archive)) {
                extract(in, fresh);
            }
            if (!Files.isExecutable(fresh.resolve("llama-server"))) {
                deleteRecursively(fresh);
                throw new IOException("The archive " + url + " has no llama-server");
            }
            Path engine = root.resolve(ENGINE);
            deleteRecursively(engine);
            Files.move(fresh, engine);
            Files.delete(archive);
            return null;
        }
    }

    /**
     * Extracts a {@code .tar.gz} into {@code target}, without its top directory
     * ({@code llama-server-b13656-linux-amd64/llama-server} becomes {@code llama-server}). Entries that would land
     * outside {@code target}, and links, stop the extraction: the archive holds two plain files.
     */
    static void extract(InputStream tarGz, Path target) throws IOException {
        Path root = target.toAbsolutePath().normalize();
        Files.createDirectories(root);
        try (TarInputStream tar = new TarInputStream(new GZIPInputStream(new BufferedInputStream(tarGz, 1 << 16)))) {
            TarEntry e;
            while ((e = tar.getNextEntry()) != null) {
                String name = withoutTop(e.getName());
                if (name.isEmpty()) {
                    continue;
                }
                Path p = inside(root, name);
                if (e.isDirectory()) {
                    Files.createDirectories(p);
                    continue;
                }
                if (e.isSymbolicLink() || e.isLink()) {
                    throw new IOException("Unexpected link in the archive: " + e.getName());
                }
                Path parent = p.getParent();
                if (parent == null) {
                    throw new IOException("Unsafe path in the archive: " + e.getName());
                }
                Files.createDirectories(parent);
                Files.copy(tar, p, StandardCopyOption.REPLACE_EXISTING);
                if ((e.getMode() & 0111) != 0 && !p.toFile().setExecutable(true, false)) {
                    throw new IOException("Cannot make " + p + " executable");
                }
            }
        }
    }

    /** The entry's name without {@code ./} and without the archive's top directory. */
    static String withoutTop(String name) {
        String n = name;
        while (n.startsWith("./")) {
            n = n.substring(2);
        }
        int slash = n.indexOf('/');
        return slash < 0 ? "" : n.substring(slash + 1);
    }

    static Path inside(Path root, String name) throws IOException {
        Path r = root.toAbsolutePath().normalize();
        Path p = r.resolve(name).normalize();
        if (!p.startsWith(r) || p.equals(r)) {
            throw new IOException("Unsafe path: " + name);
        }
        return p;
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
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

    /** Whether a llama-server answers on 127.0.0.1:{@code port} of the machine this runs on. */
    static boolean answers(int port) {
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/health")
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

    /** The command that starts llama-server's router on 127.0.0.1:{@code port}, with the models of the presets. */
    static List<String> command(Path root, int port) {
        List<String> cmd = new ArrayList<>();
        // Through sh, which exec()s it (same pid) after turning off core files: a crash would leave one in the
        // directory, as large as the memory the model took.
        cmd.add("/bin/sh");
        cmd.add("-c");
        cmd.add("ulimit -c 0; exec \"$0\" \"$@\"");
        cmd.add(root.resolve(ENGINE).resolve("llama-server").toString());
        cmd.add("--host");
        cmd.add("127.0.0.1"); // never reachable from the network
        cmd.add("--port");
        cmd.add(Integer.toString(port));
        cmd.add("--models-preset");
        cmd.add(root.resolve(PRESETS).toString());
        cmd.add("--models-max");
        cmd.add("2"); // the chat model and the embedding model
        return cmd;
    }

    /**
     * Starts llama-server on 127.0.0.1:{@code port}, unless one answers there already, and waits until it
     * answers. Returns the process id, or -1 when it was already running. The process outlives the agent
     * connection: on reconnect it is found answering and reused.
     */
    static final class Start extends MasterToSlaveFileCallable<Long> {
        private static final long serialVersionUID = 1L;
        private final int port;
        private final int waitSeconds;

        Start(int port, int waitSeconds) {
            this.port = port;
            this.waitSeconds = waitSeconds;
        }

        @Override
        public Long invoke(File dir, VirtualChannel channel) throws IOException, InterruptedException {
            if (answers(port)) {
                return -1L;
            }
            Path root = dir.toPath();
            Path bin = root.resolve(ENGINE).resolve("llama-server");
            if (!Files.isExecutable(bin)) {
                throw new IOException("llama-server is not installed in " + root.resolve(ENGINE));
            }
            if (!Files.exists(root.resolve(PRESETS))) {
                Files.writeString(root.resolve(PRESETS), "", StandardCharsets.UTF_8);
            }
            ProcessBuilder pb = new ProcessBuilder(command(root, port));
            pb.directory(root.toFile());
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
                    if (p.exitValue() == ILLEGAL_INSTRUCTION) {
                        throw new IOException("llama-server stopped right after starting: this node's CPU lacks"
                                + " an instruction it uses (illegal instruction). Remove the engine and install it"
                                + " again: MajorDome picks the build for this CPU.");
                    }
                    throw new IOException("llama-server stopped right after starting (exit code " + p.exitValue()
                            + "): " + tail(root.resolve(LOG)));
                }
                Thread.sleep(250);
            }
            p.destroy();
            throw new IOException("llama-server did not answer on port " + port + " within " + waitSeconds + " s: "
                    + tail(root.resolve(LOG)));
        }
    }

    /**
     * Stops the process whose id and start time the file {@code pidFile} of the directory holds, with the
     * processes it started (llama-server's router runs a process per model), if it still runs. Returns whether
     * one was stopped.
     */
    static final class Stop extends MasterToSlaveFileCallable<Boolean> {
        private static final long serialVersionUID = 1L;
        private final String pidFile;

        Stop() {
            this(PID);
        }

        Stop(String pidFile) {
            this.pidFile = pidFile;
        }

        @Override
        public Boolean invoke(File dir, VirtualChannel channel) throws IOException, InterruptedException {
            Path file = dir.toPath().resolve(pidFile);
            if (!Files.exists(file)) {
                return false;
            }
            long pid;
            long started;
            try {
                String[] parts = Files.readString(file).strip().split("\\s+");
                pid = Long.parseLong(parts[0]);
                started = parts.length > 1 ? Long.parseLong(parts[1]) : -1;
            } catch (NumberFormatException e) {
                Files.delete(file);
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
                for (int i = 0; i < 40 && (h.get().isAlive() || children.stream().anyMatch(ProcessHandle::isAlive)); i++) {
                    Thread.sleep(250);
                }
                if (h.get().isAlive()) {
                    h.get().destroyForcibly();
                }
                children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                stopped = true;
            }
            Files.delete(file);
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
     * Passes one HTTP request to the server on 127.0.0.1:{@code port} of the node and writes the answer to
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
                    o.write(("502\ntext/plain\nThe local model server does not answer on the node: " + e.getMessage())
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
