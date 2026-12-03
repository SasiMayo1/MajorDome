package io.jenkins.plugins.majordome.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import hudson.slaves.DumbSlave;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** The controller reaches an Ollama on an agent's 127.0.0.1 through the agent's channel. */
@WithJenkins
class OllamaProxyTest {

    @Test
    void requestsGoThroughTheAgentAndStreamedAnswersStayStreamed(JenkinsRule j) throws Exception {
        DumbSlave agent = j.createOnlineSlave();
        // A stand-in Ollama. The agent of the test runs on this machine, so its 127.0.0.1 is ours.
        HttpServer ollama = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ollama.createContext("/api/version", x -> {
            byte[] b = "{\"version\":\"0.40.19\"}".getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(200, b.length);
            try (OutputStream o = x.getResponseBody()) {
                o.write(b);
            }
        });
        ollama.createContext("/v1/chat/completions", x -> {
            String request;
            try (InputStream in = x.getRequestBody()) {
                request = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            x.getResponseHeaders().set("Content-Type", "text/event-stream");
            x.sendResponseHeaders(200, 0);
            try (OutputStream o = x.getResponseBody()) {
                for (String part : List.of("data: one\n\n", "data: " + request + "\n\n", "data: [DONE]\n\n")) {
                    o.write(part.getBytes(StandardCharsets.UTF_8));
                    o.flush();
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        });
        ollama.start();
        OllamaProxy proxy = new OllamaProxy();
        try {
            proxy.start(0, () -> agent.toComputer().getChannel(), ollama.getAddress().getPort());
            String base = "http://127.0.0.1:" + proxy.port();

            assertEquals("0.40.19", new OllamaClient(base).version());

            HttpResponse<InputStream> rsp = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(base + "/v1/chat/completions"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"q\":1}")).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, rsp.statusCode());
            assertEquals("text/event-stream", rsp.headers().firstValue("Content-Type").orElse(""));
            List<Long> arrivals = new ArrayList<>();
            StringBuilder body = new StringBuilder();
            long t0 = System.nanoTime();
            try (InputStream in = rsp.body()) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    body.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                    arrivals.add((System.nanoTime() - t0) / 1_000_000);
                }
            }
            assertEquals("data: one\n\ndata: {\"q\":1}\n\ndata: [DONE]\n\n", body.toString());
            assertTrue(arrivals.size() >= 2 && arrivals.get(0) < 250, "the first part came before the rest: " + arrivals);

            assertEquals(404, HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(base + "/nothing")).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
        } finally {
            proxy.stop();
            ollama.stop(0);
        }
    }

    @Test
    void withNothingInstalledThereIsNoManagedAddress(JenkinsRule j) {
        assertNull(ManagedOllama.get().url());
        assertEquals("idle", ManagedOllama.get().status().phase());
    }
}
