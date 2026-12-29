package io.jenkins.plugins.majordome.local;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import hudson.FilePath;
import hudson.slaves.DumbSlave;
import io.jenkins.plugins.majordome.MajorDomeConfiguration;
import io.jenkins.plugins.majordome.audit.AuditLog;
import io.jenkins.plugins.majordome.llm.OpenAiCompatibleProvider;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * The engine MajorDome installs, end to end on an agent: a stand-in llama-server from a local "release", and
 * models already on the agent (sparse files of the real sizes, which the download keeps).
 */
@WithJenkins
class ManagedLlamaTest {

    private JenkinsRule j;
    private HttpServer release;
    private final AtomicInteger requests = new AtomicInteger();

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.ADMINISTER).everywhere().to("admin")
                .grant(Jenkins.READ).everywhere().to("dev"));
        byte[] archive = LlamaOnNodeTest.release(LlamaOnNodeTest.FAKE_SERVER, Map.of());
        release = LlamaOnNodeTest.serve(archive, requests);
        System.setProperty(ManagedLlama.class.getName() + ".url",
                "http://127.0.0.1:" + release.getAddress().getPort() + "/llama-server-{arch}.tar.gz");
        for (String build : BUILDS) {
            System.setProperty(ManagedLlama.class.getName() + ".sha256." + build, LlamaOnNodeTest.sha256(archive));
        }
        // Free ports: a real llama-server (a benchmark) may be on the default ones
        nodePort = freePort();
        proxyPort = freePort();
        System.setProperty(ManagedLlama.class.getName() + ".nodePort", Integer.toString(nodePort));
        System.setProperty(ManagedLlama.class.getName() + ".proxyPort", Integer.toString(proxyPort));
    }

    private int nodePort;
    private int proxyPort;

    private static int freePort() throws IOException {
        try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    private static final List<String> BUILDS = List.of("amd64", "amd64-avx", "amd64-compat", "arm64", "arm64-compat");

    @AfterEach
    void tearDown() throws Exception {
        try {
            ManagedLlama m = ManagedLlama.get();
            if (m.url() != null) {
                jenkinsAs(() -> {
                    m.remove();
                    return null;
                });
            }
        } finally {
            release.stop(0);
            System.clearProperty(ManagedLlama.class.getName() + ".url");
            for (String build : BUILDS) {
                System.clearProperty(ManagedLlama.class.getName() + ".sha256." + build);
            }
            System.clearProperty(ManagedLlama.class.getName() + ".nodePort");
            System.clearProperty(ManagedLlama.class.getName() + ".proxyPort");
        }
    }

    private interface Call<T> {
        T call() throws Exception;
    }

    private static <T> T jenkinsAs(Call<T> c) throws Exception {
        try (var ignored = hudson.security.ACL.as2(hudson.security.ACL.SYSTEM2)) {
            return c.call();
        }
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

    private static void awaitIdle() throws InterruptedException {
        for (int i = 0; i < 300 && ManagedLlama.get().status().isBusy(); i++) {
            Thread.sleep(100);
        }
        assertFalse(ManagedLlama.get().status().isBusy(), ManagedLlama.get().status().toString());
    }

    /** The models already on the node, as sparse files of their real sizes. */
    private static void modelsOn(FilePath node, LocalModelCatalog.Gguf... files) throws Exception {
        Path models = Path.of(node.child(ManagedLlama.DIR).child(LlamaOnNode.MODELS).getRemote());
        for (LocalModelCatalog.Gguf g : files) {
            LlamaOnNodeTest.sparse(models.resolve(g.fileName()), g.bytes());
        }
    }

    @Test
    void installsOnAnAgentAndSwitchesMajorDomeToIt() throws Exception {
        Assumptions.assumeTrue(LlamaOnNodeTest.hasPython(), "needs python3");
        DumbSlave agent = j.createOnlineSlave();
        LocalModelCatalog.Model qwen = LocalModelCatalog.find("qwen2.5:3b");
        LocalModelCatalog.Model llama = LocalModelCatalog.find("llama3.2:3b");
        modelsOn(agent.getRootPath(), qwen.gguf(), llama.gguf(), LocalModelCatalog.EMBEDDING_GGUF);

        JenkinsRule.WebClient wc = client("admin");
        HtmlPage page = wc.goTo("manage/majordome-admin/local/");
        assertNotNull(page.getElementById("majordome-engine-install"), page.getWebResponse().getContentAsString());
        post(wc, "installEngine?node=" + agent.getNodeName() + "&model=qwen2.5:3b");
        awaitIdle();
        ManagedLlama.Status s = ManagedLlama.get().status();
        assertEquals("running", s.phase(), String.valueOf(s.error()));
        assertEquals(List.of("qwen2.5:3b"), s.models());
        assertEquals(1, requests.get(), "only the engine was downloaded: the models were there");
        assertTrue(BUILDS.contains(s.build()), String.valueOf(s.build()));

        FilePath dir = agent.getRootPath().child(ManagedLlama.DIR);
        String presets = dir.child(LlamaOnNode.PRESETS).readToString();
        assertTrue(presets.contains("[qwen2.5-3b]\nmodel = " + dir.getRemote() + "/models/Qwen2.5-3B-Instruct-Q4_K_M.gguf"),
                presets);
        assertTrue(presets.contains("ctx-size = 16384\nparallel = 1\nflash-attn = on\njinja = true\n"
                + "chat-template-file = " + dir.getRemote() + "/templates/qwen2.5.jinja\n"
                + "temp = 0.7\ntop-p = 0.8\ntop-k = 20\nrepeat-penalty = 1.05\nn-predict = 1024\nload-on-startup = true"),
                presets);
        assertTrue(presets.contains("[granite-embedding-278m]\nmodel = " + dir.getRemote()
                + "/models/granite-embedding-278m-multilingual-f16.gguf\nembeddings = true\nctx-size = 512"), presets);
        assertTrue(dir.child("templates/qwen2.5.jinja").readToString().contains("<tool_call>"));

        String url = ManagedLlama.get().url();
        assertEquals("http://127.0.0.1:" + proxyPort, url);
        OpenAiCompatibleProvider provider = assertInstanceOf(OpenAiCompatibleProvider.class,
                MajorDomeConfiguration.get().getProvider());
        assertEquals(url + "/v1", provider.getBaseUrl());
        assertEquals("qwen2.5-3b", provider.getModel());
        assertEquals(LocalModelCatalog.MAX_REPLY_TOKENS, provider.getMaxTokens());
        assertEquals(LocalModelCatalog.EMBEDDING_SERVED, MajorDomeConfiguration.get().getEmbeddingModel());
        HttpResponse<String> health = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(url + "/health")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, health.statusCode(), "the agent's server, through the proxy");

        page = wc.goTo("manage/majordome-admin/local/");
        assertTrue(page.getElementById("majordome-engine-state").getTextContent().contains(agent.getNodeName()));
        assertTrue(page.getElementById("engine-model-qwen2.5:3b").getTextContent().contains("in use"),
                page.getElementById("engine-model-qwen2.5:3b").getTextContent());

        // Another model: downloaded (it was there), then used: the presets change and the server restarts.
        HtmlPage refused = (HtmlPage) post(wc, "engineUse?model=llama3.2:3b");
        assertTrue(refused.getElementById("majordome-local-notice").getTextContent().contains("Not downloaded"));
        post(wc, "engineDownload?model=llama3.2:3b");
        awaitIdle();
        assertEquals(List.of("qwen2.5:3b", "llama3.2:3b"), ManagedLlama.get().status().models());
        assertEquals("running", ManagedLlama.get().status().phase());
        post(wc, "engineUse?model=llama3.2:3b");
        presets = dir.child(LlamaOnNode.PRESETS).readToString();
        assertTrue(presets.contains("[llama3.2-3b]") && !presets.contains("[qwen2.5-3b]"), presets);
        assertFalse(presets.contains("chat-template-file"), "Llama keeps the file's own template");
        assertEquals("llama3.2-3b", ((OpenAiCompatibleProvider) MajorDomeConfiguration.get().getProvider()).getModel());

        // An engine the CPU stops at once (SIGILL, exit code 132): the page says why and offers Start and Remove,
        // instead of starting for ever.
        assertTrue(dir.act(new LlamaOnNode.Stop()), "stopped");
        assertFalse(LlamaOnNode.answers(nodePort), "no longer answers");
        dir.child("engine/llama-server").write("#!/bin/sh\nkill -ILL $$\n", "UTF-8");
        HtmlPage failed = (HtmlPage) post(wc, "engineUse?model=llama3.2:3b");
        assertTrue(failed.getElementById("majordome-local-notice").getTextContent().contains("illegal instruction"),
                failed.getWebResponse().getContentAsString());
        assertEquals("failed", ManagedLlama.get().status().phase());
        page = wc.goTo("manage/majordome-admin/local/");
        assertTrue(page.getElementById("majordome-engine-state").getTextContent().contains("illegal instruction"));
        assertNotNull(page.getFirstByXPath("//form[@action='removeEngine']"), "Remove is offered");

        post(wc, "engineDelete?model=qwen2.5:3b");
        assertEquals(List.of("llama3.2:3b"), ManagedLlama.get().status().models());
        assertFalse(dir.child("models/Qwen2.5-3B-Instruct-Q4_K_M.gguf").exists());

        List<String> events = AuditLog.get().tail(20).stream().map(e -> e.path("event").asText()).toList();
        assertTrue(events.contains("local_engine_install") && events.contains("local_engine_installed")
                && events.contains("local_model_deleted"), events.toString());

        post(wc, "removeEngine");
        assertNull(ManagedLlama.get().url());
        assertNull(MajorDomeConfiguration.get().getProvider(), "no longer pointing at a removed engine");
        assertEquals("", MajorDomeConfiguration.get().getEmbeddingModel());
        assertFalse(dir.exists(), "removed, models included");
    }

    @Test
    void onlyAdministratorsInstall() throws Exception {
        DumbSlave agent = j.createOnlineSlave();
        JenkinsRule.WebClient wc = client("dev");
        assertEquals(403, post(wc, "installEngine?node=" + agent.getNodeName() + "&model=qwen2.5:3b")
                .getWebResponse().getStatusCode());
        assertEquals("idle", ManagedLlama.get().status().phase());
        HtmlPage page = (HtmlPage) post(client("admin"), "installEngine?node=" + agent.getNodeName() + "&model=evil");
        assertTrue(page.getElementById("majordome-local-notice").getTextContent().contains("Not in MajorDome"));
        assertEquals(0, requests.get());
    }

    @Test
    void theOllamaOfAnEarlierVersionIsFoundAndRemoved() throws Exception {
        DumbSlave agent = j.createOnlineSlave();
        Files.writeString(new File(j.jenkins.getRootDir(), ManagedLlama.LEGACY_FILE).toPath(),
                "<?xml version='1.1' encoding='UTF-8'?>\n<io.jenkins.plugins.majordome.local.ManagedOllama_-Settings>\n"
                        + "  <node>" + agent.getNodeName() + "</node>\n  <nodePort>11435</nodePort>\n"
                        + "</io.jenkins.plugins.majordome.local.ManagedOllama_-Settings>", StandardCharsets.UTF_8);
        FilePath old = agent.getRootPath().child(ManagedLlama.LEGACY_DIR);
        old.child("models/blob").write("weights", "UTF-8");
        assertEquals(agent.getNodeName(), ManagedLlama.get().legacyOllamaNode());

        JenkinsRule.WebClient wc = client("admin");
        HtmlPage page = wc.goTo("manage/majordome-admin/local/");
        assertTrue(page.getElementById("majordome-legacy-ollama").getTextContent().contains(agent.getNodeName()));
        post(wc, "removeLegacyOllama");
        assertFalse(old.exists());
        assertNull(ManagedLlama.get().legacyOllamaNode());
        assertNull(wc.goTo("manage/majordome-admin/local/").getElementById("majordome-legacy-ollama"));
    }

    @Test
    void presetsServeTheModelInUseAndTheEmbeddingModel() {
        String p = ManagedLlama.presets("/a", LocalModelCatalog.find("qwen2.5:7b"), false);
        assertTrue(p.startsWith("; Written by MajorDome"), p);
        assertTrue(p.contains("[qwen2.5-7b]\nmodel = /a/models/Qwen2.5-7B-Instruct-Q4_K_M.gguf\n"), p);
        assertFalse(p.contains("granite"), p);
        assertEquals("; Written by MajorDome, again at every start: edit nothing here.\n",
                ManagedLlama.presets("/a", null, false));
        assertEquals("https://mirror.example/r/lmstudio-community/x.gguf", withMirror("https://mirror.example/r",
                "https://huggingface.co/lmstudio-community/x.gguf"));
    }

    private static String withMirror(String mirror, String url) {
        String key = ManagedLlama.class.getName() + ".modelMirror";
        System.setProperty(key, mirror);
        try {
            return ManagedLlama.modelUrl(url);
        } finally {
            System.clearProperty(key);
        }
    }
}
