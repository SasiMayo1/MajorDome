package io.jenkins.plugins.majordome.local;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.majordome.Messages;
import java.util.List;
import org.jvnet.localizer.Localizable;

/**
 * The local models MajorDome offers to download, chosen and measured with the tool-calling benchmark
 * (docs/BENCHMARK.md). Each runs in Ollama on CPU; a GPU only makes it faster.
 */
public final class LocalModelCatalog {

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
     */
    public record Model(String id, String parameters, double downloadGb, int minRamGb, String license,
            String licenseUrl, Localizable note) {}

    public static final List<Model> MODELS = List.of(
            new Model("qwen2.5:3b", "3B", 1.9, 8, "Qwen Research License (non-commercial use only)",
                    "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct/blob/main/LICENSE",
                    Messages._LocalModel_Note_Qwen3b()),
            new Model("llama3.2:3b", "3B", 2.0, 8, "Llama 3.2 Community License",
                    "https://www.llama.com/llama3_2/license/",
                    Messages._LocalModel_Note_Llama3b()),
            new Model("qwen2.5:7b", "7B", 4.7, 12, "Apache 2.0",
                    "https://huggingface.co/Qwen/Qwen2.5-7B-Instruct/blob/main/LICENSE",
                    Messages._LocalModel_Note_Qwen7b()));

    /** Context length of the variants MajorDome creates: Ollama's CPU default (4096) is too small. */
    public static final int CONTEXT_LENGTH = 16_384;

    private LocalModelCatalog() {}

    @CheckForNull
    public static Model find(@CheckForNull String id) {
        return MODELS.stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
    }

    /** The Ollama name of the variant with MajorDome's context length, e.g. {@code qwen2.5:3b-majordome}. */
    public static String variantOf(String id) {
        return id.contains(":") ? id + "-majordome" : id + ":majordome";
    }

    /** The largest model that fits {@code totalRamGb}, or null when even the smallest does not. */
    @CheckForNull
    public static Model recommendedFor(double totalRamGb) {
        Model best = null;
        for (Model m : MODELS) {
            if (m.minRamGb() <= totalRamGb && (best == null || m.minRamGb() > best.minRamGb())) {
                best = m;
            }
        }
        return best;
    }
}
