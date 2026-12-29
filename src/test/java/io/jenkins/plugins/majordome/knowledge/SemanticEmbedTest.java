package io.jenkins.plugins.majordome.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.jenkins.plugins.majordome.util.Json;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** The embeddings request, against a stand-in for llama-server, which refuses a text longer than its context. */
class SemanticEmbedTest {

    /** One "token" per character, as far as this stand-in is concerned; its context is 512. */
    @Test
    void aTextLongerThanTheContextIsCutUntilItFits() throws Exception {
        List<Integer> lengths = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/embeddings", x -> {
            var body = Json.parse(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var out = Json.object();
            int status = 200;
            var data = out.putArray("data");
            int index = 0;
            for (var input : body.path("input")) {
                int n = input.asText().length();
                lengths.add(n);
                if (n > 512) {
                    status = 400;
                    out.putObject("error").put("code", 400).put("message", "input (" + n
                            + " tokens) is too large to process. increase the physical batch size (current batch size: 512)");
                    break;
                }
                // Listed last first: the vectors go by their index, not by their order.
                var d = Json.object().put("index", index++);
                d.putArray("embedding").add(n).add(1);
                data.insert(0, d);
            }
            if (status != 200) {
                out.remove("data");
            }
            byte[] b = Json.write(out).getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, b.length);
            try (OutputStream o = x.getResponseBody()) {
                o.write(b);
            }
        });
        server.start();
        try {
            Semantic s = new Semantic("http://127.0.0.1:" + server.getAddress().getPort(), "granite-embedding-278m");
            List<float[]> two = s.embed(List.of("short", "a little longer"), Duration.ofSeconds(5));
            assertEquals(5, two.get(0)[0], "in the order of the texts");
            assertEquals(15, two.get(1)[0]);

            lengths.clear();
            List<float[]> v = s.embed(List.of("short", "x".repeat(2000)), Duration.ofSeconds(5));
            assertEquals(5, v.get(0)[0]);
            assertTrue(v.get(1)[0] <= 512 && v.get(1)[0] > 400, "cut to a little less than the context: " + v.get(1)[0]);
        } finally {
            server.stop(0);
        }
        assertEquals("a", Semantic.cut("abcdefghij", 10_000), "never empty");
        assertTrue(Semantic.cut("x".repeat(1000), 1000).length() < 512);
    }

    /** The end of a long guide counts too: the embedding models stop at 512 tokens. */
    @Test
    void aLongGuideIsSearchedBlockByBlock() {
        assertEquals(List.of("A short guide\n\nwith two paragraphs"), Semantic.blocks("A short guide\n\nwith two paragraphs"),
                "a short guide stays whole, so its saved vector is still good");

        StringBuilder g = new StringBuilder("Credentials in pipelines\n\n");
        for (int i = 0; i < 30; i++) {
            g.append("Paragraph ").append(i).append(' ').append("word ".repeat(40)).append("\n\n");
        }
        g.append("The last paragraph names withCredentials.\n\n");
        g.append("y ".repeat(3000)); // one paragraph longer than a block
        List<String> blocks = Semantic.blocks(g.toString());
        assertTrue(blocks.size() > 3 && blocks.size() <= Semantic.MAX_BLOCKS, "blocks: " + blocks.size());
        for (String b : blocks) {
            assertTrue(b.length() <= Semantic.BLOCK_CHARS, "a block of " + b.length());
            assertTrue(b.startsWith("Credentials in pipelines"), "each block says what it is about: " + b.substring(0, 30));
        }
        assertTrue(blocks.stream().anyMatch(b -> b.contains("withCredentials")), "the end is searched");

        assertEquals(Semantic.MAX_BLOCKS, Semantic.blocks("T\n\n" + "z ".repeat(100_000)).size(), "a huge guide is capped");
    }
}
