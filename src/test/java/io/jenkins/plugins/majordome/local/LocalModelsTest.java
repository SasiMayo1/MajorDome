package io.jenkins.plugins.majordome.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider;
import io.jenkins.plugins.majordome.util.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** The local model page against a fake Ollama that "downloads" instantly. */
@WithJenkins
class LocalModelsTest {

    private JenkinsRule j;
    private HttpServer server;
    private String url;
    private final Set<String> installed = ConcurrentHashMap.newKeySet();
    private final List<String> created = new java.util.concurrent.CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ).everywhere().to("dev"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/version", ex -> send(ex, "{\"version\":\"0.9.0\"}"));
        server.createContext("/api/tags", ex -> {
            StringBuilder sb = new StringBuilder("{\"models\":[");
            installed.forEach(m -> sb.append(sb.charAt(sb.length() - 1) == '[' ? "" : ",").append("{\"name\":\"").append(m).append("\"}"));
            send(ex, sb.append("]}").toString());
        });
        server.createContext("/api/pull", ex -> {
            JsonNode body = Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String model = body.path("model").asText();
            installed.add(model);
            send(ex, "{\"status\":\"pulling manifest\"}\n"
                    + "{\"status\":\"pulling abc\",\"total\":1000,\"completed\":500}\n"
                    + "{\"status\":\"pulling abc\",\"total\":1000,\"completed\":1000}\n"
                    + "{\"status\":\"success\"}\n");
        });
        server.createContext("/api/create", ex -> {
            JsonNode body = Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            created.add(body.path("model").asText() + " from " + body.path("from").asText()
                    + " ctx " + body.path("parameters").path("num_ctx").asInt()
                    + " top_p " + body.path("parameters").path("top_p").asDouble()
                    + " predict " + body.path("parameters").path("num_predict").asInt());
            installed.add(body.path("model").asText());
            send(ex, "{\"status\":\"success\"}");
        });
        server.createContext("/api/delete", ex -> {
            JsonNode body = Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            installed.remove(body.path("model").asText());
            send(ex, "");
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void send(HttpExchange ex, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
        ex.close();
    }

    private JenkinsRule.WebClient client(String user) throws Exception {
        JenkinsRule.WebClient wc = j.createWebClient().withThrowExceptionOnFailingStatusCode(false);
        wc.getOptions().setJavaScriptEnabled(false);
        return wc.login(user);
    }

    private Page post(JenkinsRule.WebClient wc, String path) throws Exception {
        WebRequest req = new WebRequest(new URL(j.getURL(), "manage/majordome-admin/local/" + path), HttpMethod.POST);
        wc.addCrumb(req);
        return wc.getPage(req);
    }

    private void awaitDownload() throws InterruptedException {
        for (int i = 0; i < 100 && LocalModels.get().isDownloading(); i++) {
            Thread.sleep(100);
        }
        assertFalse(LocalModels.get().isDownloading());
    }

    @Test
    void downloadsAModelAndSwitchesMajorDomeToIt() throws Exception {
        JenkinsRule.WebClient wc = client("admin");
        HtmlPage page = wc.goTo("manage/majordome-admin/local/?url=" + url);
        assertNotNull(page.getElementById("majordome-ollama-ok"), page.getWebResponse().getContentAsString());
        assertNotNull(page.getElementById("model-qwen2.5:7b"));

        post(wc, "download?url=" + url + "&model=qwen2.5:3b");
        awaitDownload();
        LocalModels.Download d = LocalModels.get().getDownload();
        assertNull(d.error());
        assertEquals(100, d.getPercent());
        assertTrue(installed.contains("qwen2.5:3b"));
        assertEquals(List.of("qwen2.5:3b-majordome from qwen2.5:3b ctx 16384 top_p 0.8 predict 1024"), created,
                "a variant with a context large enough for the tools");
        assertTrue(installed.contains(LocalModelCatalog.EMBEDDING_MODEL), "the embedding model comes with it");

        assertEquals("", MajorDomeConfiguration.get().getEmbeddingModel());
        HtmlPage after = (HtmlPage) post(wc, "use?url=" + url + "&model=qwen2.5:3b");
        assertEquals(LocalModelCatalog.EMBEDDING_MODEL, MajorDomeConfiguration.get().getEmbeddingModel(),
                "Use switches the search by meaning on");
        assertTrue(after.getElementById("majordome-local-notice").getTextContent().contains("qwen2.5:3b"));
        OpenAiCompatibleProvider provider = assertInstanceOf(OpenAiCompatibleProvider.class,
                MajorDomeConfiguration.get().getProvider());
        assertEquals(url + "/v1", provider.getBaseUrl());
        assertEquals("qwen2.5:3b-majordome", provider.getModel());
        assertEquals(LocalModelCatalog.MAX_REPLY_TOKENS, provider.getMaxTokens(),
                "the request's max_tokens wins over the variant's num_predict: it must be the bound too");
        assertTrue(MajorDomeConfiguration.get().isReady());

        List<String> events = AuditLog.get().tail(10).stream().map(e -> e.path("event").asText()).toList();
        assertTrue(events.contains("local_model_download") && events.contains("local_model_selected"), events.toString());

        MajorDomeConfiguration.get().setEmbeddingModel("bge-m3");
        post(wc, "use?url=" + url + "&model=qwen2.5:3b");
        assertEquals("bge-m3", MajorDomeConfiguration.get().getEmbeddingModel(), "a model chosen by hand is kept");

        post(wc, "delete?url=" + url + "&model=qwen2.5:3b");
        assertFalse(installed.contains("qwen2.5:3b"));
        assertFalse(installed.contains("qwen2.5:3b-majordome"));
    }

    @Test
    void onlyModelsOfTheListCanBeDownloaded() throws Exception {
        JenkinsRule.WebClient wc = client("admin");
        HtmlPage page = (HtmlPage) post(wc, "download?url=" + url + "&model=evil:latest");
        assertTrue(page.getElementById("majordome-local-notice").getTextContent().contains("Not in MajorDome"));
        assertFalse(installed.contains("evil:latest"));
    }

    @Test
    void explainsHowToInstallOllamaWhenItIsMissing() throws Exception {
        server.stop(0);
        HtmlPage page = client("admin").goTo("manage/majordome-admin/local/?url=" + url);
        assertNotNull(page.getElementById("majordome-ollama-missing"));
        assertTrue(page.getWebResponse().getContentAsString().contains("ollama.com/install.sh"));
    }

    @Test
    void onlyAdministratorsUseThePage() throws Exception {
        JenkinsRule.WebClient wc = client("dev");
        assertEquals(403, wc.goTo("manage/majordome-admin/local/").getWebResponse().getStatusCode());
        assertEquals(403, post(wc, "download?url=" + url + "&model=qwen2.5:3b").getWebResponse().getStatusCode());
        assertTrue(installed.isEmpty());
    }

    @Test
    void recommendsTheLargestModelThatFits() {
        assertNull(LocalModelCatalog.recommendedFor(4));
        assertEquals("qwen2.5:3b", LocalModelCatalog.recommendedFor(8).id());
        assertEquals("qwen2.5:3b", LocalModelCatalog.recommendedFor(32).id(), "the 7B did worse on the benchmark");
        assertEquals("qwen2.5:3b-majordome", LocalModelCatalog.variantOf("qwen2.5:3b"));
        assertEquals("http://h:11434", new OllamaClient("http://h:11434/v1/").getBaseUrl(),
                "the OpenAI-compatible URL of the provider works too");
    }
}
