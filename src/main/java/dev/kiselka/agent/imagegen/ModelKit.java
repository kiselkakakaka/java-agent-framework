package dev.kiselka.agent.imagegen;

import java.util.List;
import java.util.Optional;

/**
 * Каталог наборов весов для растровой генерации. Лучший открытый т2и-комплект,
 * влезающий в 16 ГБ unified memory MacBook M4, — Z-Image Turbo (Apache-2.0):
 * DiT 6B в GGUF + текстовый энкодер Qwen3-4B + VAE от FLUX. Дистиллированная
 * модель: 8 шагов диффузии при CFG 1.0.
 * <p>
 * Пресеты отличаются только квантизацией диффузионной модели:
 * стандарт — Q4_K (~3.9 ГБ, суммарно ~6.7 ГБ загрузки), максимум — Q6_K (~5.3 ГБ).
 * Всё считается на GPU (Metal) через sd-cli с --offload-to-cpu.
 */
public record ModelKit(
        String id,
        String label,
        String diffusionUrl,
        long diffusionBytes,
        String llmUrl,
        long llmBytes,
        String vaeUrl,
        long vaeBytes,
        int steps,
        double cfgScale,
        int width,
        int height
) {

    private static final String LLM_URL = "https://huggingface.co/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_K_M.gguf";
    private static final long LLM_BYTES = 2_500_000_000L;
    // Оригинальный black-forest-labs/FLUX.1-schnell стал gated (анонимные
    // запросы получают HTTP 401), поэтому VAE берём из незакрытой перепаковки
    // Comfy-Org — это тот же ae.safetensors (~335 МБ).
    private static final String VAE_URL = "https://huggingface.co/Comfy-Org/Z-Image-Turbo/resolve/main/split_files/vae/ae.safetensors";
    private static final long VAE_BYTES = 335_304_388L;

    private static final String DIFFUSION_BASE =
            "https://huggingface.co/leejet/Z-Image-Turbo-GGUF/resolve/main/";

    public static final ModelKit STANDARD = new ModelKit(
            "z-image-turbo-q4_k", "Z-Image Turbo (стандарт)",
            DIFFUSION_BASE + "z_image_turbo-Q4_K.gguf", 3_860_000_000L,
            LLM_URL, LLM_BYTES, VAE_URL, VAE_BYTES,
            8, 1.0, 1024, 1024);

    public static final ModelKit MAXIMUM = new ModelKit(
            "z-image-turbo-q6_k", "Z-Image Turbo Q6 (максимум)",
            DIFFUSION_BASE + "z_image_turbo-Q6_K.gguf", 5_260_000_000L,
            LLM_URL, LLM_BYTES, VAE_URL, VAE_BYTES,
            8, 1.0, 1024, 1024);

    public static List<ModelKit> all() {
        return List.of(STANDARD, MAXIMUM);
    }

    /** Пресет по качеству из запроса: «максимум» → Q6_K, остальное — Q4_K. */
    public static ModelKit byQuality(String quality) {
        String normalized = quality == null ? "" : quality.toLowerCase();
        if (normalized.contains("макс") || normalized.contains("max")
                || normalized.contains("высок") || normalized.contains("best")) {
            return MAXIMUM;
        }
        return STANDARD;
    }

    /** Суммарный объём докачки для первичной оценки времени в интерфейсе. */
    public long totalDownloadBytes() {
        return diffusionBytes + llmBytes + vaeBytes;
    }

    public Optional<String> urlFor(String fileName) {
        if (fileName.equals("diffusion.gguf")) {
            return Optional.of(diffusionUrl);
        }
        if (fileName.equals("llm.gguf")) {
            return Optional.of(llmUrl);
        }
        if (fileName.equals("vae.safetensors")) {
            return Optional.of(vaeUrl);
        }
        return Optional.empty();
    }
}
