package io.jenkins.plugins.majordome.local;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.remoting.RemoteOutputStream;
import hudson.remoting.VirtualChannel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * An HTTP server on the controller, on 127.0.0.1 only, that passes every request to the model server of an agent
 * through the agent's channel ({@link LlamaOnNode.Forward}). MajorDome's clients use it as if the server ran on the
 * controller; the agent needs no open port, and no firewall rule is needed.
 */
final class NodeProxy {

    private static final Logger LOGGER = Logger.getLogger(NodeProxy.class.getName());

    /** Larger requests are refused: MajorDome's requests are a conversation, at most a few hundred KB. */
    static final int MAX_REQUEST_BYTES = 16 << 20;

    @CheckForNull
    private HttpServer server;
    @CheckForNull
    private ExecutorService executor;

    /** Listens on 127.0.0.1:{@code listenPort}; requests go to 127.0.0.1:{@code targetPort} of the channel's node. */
    synchronized void start(int listenPort, Supplier<VirtualChannel> channel, int targetPort) throws IOException {
        stop();
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), listenPort), 0);
        ExecutorService ex = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "MajorDome model proxy");
            t.setDaemon(true);
            return t;
        });
        s.setExecutor(ex);
        s.createContext("/", exchange -> {
            try {
                handle(exchange, channel.get(), targetPort);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Model proxy request failed", e);
            } finally {
                exchange.close();
            }
        });
        s.start();
        server = s;
        executor = ex;
    }

    synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    synchronized boolean isRunning() {
        return server != null;
    }

    synchronized int port() {
        return server == null ? -1 : server.getAddress().getPort();
    }

    private static void handle(HttpExchange exchange, @CheckForNull VirtualChannel channel, int targetPort)
            throws Exception {
        if (channel == null) {
            reply(exchange, 503, "The agent that runs the local model is offline.");
            return;
        }
        byte[] body;
        try (InputStream in = exchange.getRequestBody()) {
            body = in.readNBytes(MAX_REQUEST_BYTES + 1);
        }
        if (body.length > MAX_REQUEST_BYTES) {
            reply(exchange, 413, "Request too large.");
            return;
        }
        String uri = exchange.getRequestURI().getRawPath()
                + (exchange.getRequestURI().getRawQuery() == null ? "" : "?" + exchange.getRequestURI().getRawQuery());
        // Not hudson.remoting.Pipe: it holds the writing end weakly, and an answer written and closed at once
        // by the agent was lost ("Unconnected pipe").
        ChunkStream pipe = new ChunkStream();
        Future<Void> call = channel.callAsync(new LlamaOnNode.Forward(targetPort, exchange.getRequestMethod(), uri,
                exchange.getRequestHeaders().getFirst("Content-Type"), body, new RemoteOutputStream(pipe.out)));
        try (InputStream in = pipe.in) {
            String status = line(in);
            String type = line(in);
            if (status == null || type == null) {
                call.get(); // the cause, if the call failed
                reply(exchange, 502, "No answer from the agent.");
                return;
            }
            if (!type.isEmpty()) {
                exchange.getResponseHeaders().set("Content-Type", type);
            }
            exchange.sendResponseHeaders(Integer.parseInt(status), 0);
            try (OutputStream out = exchange.getResponseBody()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    out.flush(); // streamed replies stay streamed
                }
            }
        }
        // Closing the pipe when the client went away makes the agent stop reading from the server.
    }

    /**
     * Bytes written on one thread (the channel's, for the agent's writes) and read on another, in chunks.
     * Closing the writing end ends the stream; closing the reading end makes further writes fail, which stops
     * the agent reading from the server when the client has gone.
     */
    static final class ChunkStream {
        private static final byte[] END = new byte[0];
        private final java.util.concurrent.BlockingQueue<byte[]> chunks = new java.util.concurrent.LinkedBlockingQueue<>();
        private volatile boolean readerClosed;

        final OutputStream out = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (readerClosed) {
                    throw new IOException("The client has gone");
                }
                if (len > 0) {
                    chunks.add(java.util.Arrays.copyOfRange(b, off, off + len));
                }
            }

            @Override
            public void close() {
                chunks.add(END);
            }
        };

        final InputStream in = new InputStream() {
            private byte[] current = new byte[0];
            private int pos;
            private boolean ended;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                while (pos >= current.length) {
                    if (ended) {
                        return -1;
                    }
                    try {
                        current = chunks.take();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException();
                    }
                    pos = 0;
                    if (current == END) {
                        ended = true;
                    }
                }
                int n = Math.min(len, current.length - pos);
                System.arraycopy(current, pos, b, off, n);
                pos += n;
                return n;
            }

            @Override
            public void close() {
                readerClosed = true;
            }
        };
    }

    /** One line of the header that {@link LlamaOnNode.Forward} writes, or null at the end of the stream. */
    @CheckForNull
    static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                return b.toString(StandardCharsets.UTF_8);
            }
            b.write(c);
            if (b.size() > 1000) {
                throw new IOException("Malformed answer from the agent");
            }
        }
        return null;
    }

    private static void reply(HttpExchange exchange, int status, String text) throws IOException {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, b.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(b);
        }
    }
}
