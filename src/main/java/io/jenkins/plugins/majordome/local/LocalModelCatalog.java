package io.jenkins.plugins.majordome.local;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.Messages;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jvnet.localizer.Localizable;

/**
 * The local models MajorDome offers to download, chosen and measured with the tool-calling benchmark
 * (docs/BENCHMARK.md). Each runs on a CPU: in the llama-server that MajorDome installs ({@link ManagedLlama}),
 * as a GGUF file, or in an Ollama installed by hand, by its Ollama name.
 */
public final class LocalModelCatalog {

    /**
     * The file of a model for llama-server.
     *
     * @param url where to download it: a fixed revision of a Hugging Face repository, so that what is downloaded
     *     is what the benchmark measured
     * @param sha256 its SHA-256, checked after the download
     * @param bytes its size
     * @param template the chat template MajorDome uses instead of the file's own, a resource of this package, or
     *     null for the file's own
     */
    public record Gguf(String url, String sha256, long bytes, @CheckForNull String template) {

        /** The file name, the last part of the URL. */
        public String fileName() {
            return url.substring(url.lastIndexOf('/') + 1);
        }
    }

    /**
     * One model.
     *
     * @param id the Ollama name, e.g. {@code qwen2.5:3b}
     * @param parameters size of the model, e.g. "3B"
     * @param downloadGb size of the download
     * @param minRamGb total RAM of the machine below which we do not recommend it (model, its context, the
     *     operating system and Jenkins together)
     * @param license the model's license, which the administrator must accept
     * @param licenseUrl where to read it
     * @param note what to expect, from our benchmark
     * @param gguf its file for llama-server
     */
    public record Model(String id, String parameters, double downloadGb, int minRamGb, String license,
            String licenseUrl, Localizable note, Gguf gguf) {

        /**
         * Its name in llama-server, e.g. {@code qwen2.5-3b}: llama-server's router changes the part after a
         * colon ("qwen2.5:3B").
         */
        public String servedName() {
            return LocalModelCatalog.servedName(id);
        }
    }

    static String servedName(String id) {
        return id.replace(':', '-');
    }

    /**
     * The Qwen 2.5 template as Ollama renders it: the benchmark measured the models with it. With the GGUF's own
     * template (the tools as indented JSON) qwen2.5:3b failed more often.
     */
    static final String QWEN_TEMPLATE = "qwen2.5.jinja";

    private static final String HF = "https://huggingface.co/";

    public static final List<Model> MODELS = List.of(
            new Model("qwen2.5:3b", "3B", 1.9, 8, "Qwen Research License (non-commercial use only)",
                    "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct/blob/main/LICENSE",
                    Messages._LocalModel_Note_Qwen3b(),
                    new Gguf(HF + "lmstudio-community/Qwen2.5-3B-Instruct-GGUF/resolve/"
                                    + "ebeebe9e3a2aa1b4a72c1ccdc3edca731e3408bb/Qwen2.5-3B-Instruct-Q4_K_M.gguf",
                            "d44e2c5d1ec3cae1d5cf6a744bee528e46c65a1e66e741fa92730967e7d625bb", 1_929_903_008L,
                            QWEN_TEMPLATE)),
            new Model("llama3.2:3b", "3B", 2.0, 8, "Llama 3.2 Community License",
                    "https://www.llama.com/llama3_2/license/",
                    Messages._LocalModel_Note_Llama3b(),
                    new Gguf(HF + "lmstudio-community/Llama-3.2-3B-Instruct-GGUF/resolve/"
                                    + "c91307b5cf18c8106b1f8a6218c26ae4dbfee472/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
                            "e4f1a04d927b09ec18eb2f233d85ecd760fc2d35cec97e37f8604d3632210d9a", 2_019_377_440L,
                            null)),
            new Model("qwen2.5:7b", "7B", 4.7, 12, "Apache 2.0",
                    "https://huggingface.co/Qwen/Qwen2.5-7B-Instruct/blob/main/LICENSE",
                    Messages._LocalModel_Note_Qwen7b(),
                    new Gguf(HF + "lmstudio-community/Qwen2.5-7B-Instruct-GGUF/resolve/"
                                    + "a8bb3906b78b3009770d7ae7d116be2ea892802d/Qwen2.5-7B-Instruct-Q4_K_M.gguf",
                            "3e357ab3eda2c442f25c0080bb8998eedc05fd16ce1728eacff9ccc5c3d240c6", 4_683_073_952L,
                            QWEN_TEMPLATE)));

    /**
     * The embedding model of the search in the guides, downloaded with every model of the list: about 560 MB,
     * English and Italian, the best of the three that {@code SemanticSearchBenchmark} measured.
     */
    public static final String EMBEDDING_MODEL = "granite-embedding:278m";

    /**
     * Its file for llama-server: the same weights as Ollama's (the vectors agree to the seventh decimal), from
     * the multilingual model IBM published under Apache 2.0.
     */
    public static final Gguf EMBEDDING_GGUF = new Gguf(HF + "bartowski/granite-embedding-278m-multilingual-GGUF/resolve/"
                    + "61fba13303a369d52a088ccb745be93ecc2034f3/granite-embedding-278m-multilingual-f16.gguf",
            "dd17c0216f6afeb9bd7e5b578cc0b0c3dbd1b8df9da09dff76b5d990b9dd0011", 562_765_664L, null);

    /** Its name in llama-server. */
    public static final String EMBEDDING_SERVED = servedName(EMBEDDING_MODEL);

    /**
     * The longest reply of a local model, in tokens: a model stuck in a loop frees the CPU within a minute
     * (1024 tokens are about 55 s on a CPU; the longest benchmark answer was under 600). Sent as the request's
     * {@code max_tokens} too, which takes precedence over the server's own limit in Ollama and llama.cpp.
     */
    public static final int MAX_REPLY_TOKENS = 1024;

    /** Context length of the models MajorDome runs: Ollama's CPU default (4096) is too small. */
    public static final int CONTEXT_LENGTH = 16_384;

    /**
     * Sampling settings, besides the context length. These are Qwen's own recommended settings: cutting the
     * unlikely tokens (top-p, top-k) is what keeps a 3B model from slipping a Spanish word into an Italian
     * sentence. A low temperature does not: at 0.2 qwen2.5:3b fell into repeating itself. Without them Ollama's
     * defaults apply (temperature 0.8, no top-p cut).
     */
    private static Map<String, Number> sampling() {
        Map<String, Number> p = new LinkedHashMap<>();
        p.put("temperature", 0.7);
        p.put("top_p", 0.8);
        p.put("top_k", 20);
        p.put("repeat_penalty", 1.05);
        return p;
    }

    /** Ollama parameters of the variants MajorDome creates in an Ollama installed by hand. */
    public static Map<String, Number> variantParameters() {
        Map<String, Number> p = new LinkedHashMap<>();
        p.put("num_ctx", CONTEXT_LENGTH);
        p.putAll(sampling());
        p.put("num_predict", MAX_REPLY_TOKENS);
        return p;
    }

    /**
     * llama-server's options for {@code m}, as a preset of its router: the settings Ollama ran the benchmark
     * with. One conversation at a time (a second would halve the speed of both on a CPU), flash attention
     * (+10% reading the prompt), loaded at start so that the first question does not wait for it.
     *
     * @param modelPath the GGUF file on the node
     * @param templatePath the chat template on the node, or null for the file's own
     */
    static Map<String, String> presetOptions(String modelPath, @CheckForNull String templatePath) {
        Map<String, String> o = new LinkedHashMap<>();
        o.put("model", modelPath);
        o.put("ctx-size", Integer.toString(CONTEXT_LENGTH));
        o.put("parallel", "1");
        o.put("flash-attn", "on");
        o.put("jinja", "true");
        if (templatePath != null) {
            o.put("chat-template-file", templatePath);
        }
        Map<String, Number> s = sampling();
        o.put("temp", s.get("temperature").toString());
        o.put("top-p", s.get("top_p").toString());
        o.put("top-k", s.get("top_k").toString());
        o.put("repeat-penalty", s.get("repeat_penalty").toString());
        o.put("n-predict", Integer.toString(MAX_REPLY_TOKENS));
        o.put("load-on-startup", "true");
        return o;
    }

    /** llama-server's options for the embedding model: 512 tokens is granite's own context. */
    static Map<String, String> embeddingPresetOptions(String modelPath) {
        Map<String, String> o = new LinkedHashMap<>();
        o.put("model", modelPath);
        o.put("embeddings", "true");
        o.put("ctx-size", "512");
        o.put("parallel", "1");
        o.put("load-on-startup", "true");
        return o;
    }

    private LocalModelCatalog() {}

    @CheckForNull
    public static Model find(@CheckForNull String id) {
        return MODELS.stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
    }

    /** The model llama-server serves as {@code served}, e.g. {@code qwen2.5-3b}. */
    @CheckForNull
    public static Model findServed(@CheckForNull String served) {
        return MODELS.stream().filter(m -> m.servedName().equals(served)).findFirst().orElse(null);
    }

    /** The Ollama name of the variant with MajorDome's context length, e.g. {@code qwen2.5:3b-majordome}. */
    public static String variantOf(String id) {
        return id.contains(":") ? id + "-majordome" : id + ":majordome";
    }

    /** The memory of the smallest models: a machine "with this much" gets a 3B. */
    static final double SMALL_RAM_GB = 8;

    /**
     * The first model of the list that fits {@code totalRamGb} and is not a 7B, or null when none fits. The
     * 7B is offered, never recommended: on our benchmark (2026-12-29, llama-server, CPU) it passed 73 of 86
     * cases against 82 for qwen2.5:3b, and took 2.5 times as long.
     */
    @CheckForNull
    public static Model recommendedFor(double totalRamGb) {
        for (Model m : MODELS) {
            if (!m.parameters().equals("7B") && m.minRamGb() <= totalRamGb) {
                return m;
            }
        }
        return null;
    }
}
