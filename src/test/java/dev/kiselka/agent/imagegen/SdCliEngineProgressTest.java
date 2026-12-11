package dev.kiselka.agent.imagegen;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Парсер прогресса SdCliEngine откалиброван на НАСТОЯЩИХ строках лога sd-cli
 * (живой прогон SD 1.5 в песочнице, commit 9e2415c). Форматы:
 * <pre>
 *   [I] sampling started: method=euler, steps=2
 *   |=========================>   | 1/2 -   6.09s/it[K
 *   [I] encode_prompt completed in 601.59 ms
 *   [I] vae_decode completed in 7.67 s
 *   [I] loading 686/1131 tensors ... | 216/686 - 1.13GB/s[K
 * </pre>
 */
class SdCliEngineProgressTest {

    @Test
    void parsesRealSdCliLog() {
        List<Map<String, Object>> events = new ArrayList<>();
        SdCliEngine.StepTracker tracker = new SdCliEngine.StepTracker(
                8, 1024, 1024, events::add, Path.of("/nonexistent/preview.png"));

        // загрузка весов: строки-бары не должны распознаваться как шаги диффузии
        tracker.inspect("[I] loading 1/1131 tensors from /models/diffusion.gguf --- model_loader.cpp:1226");
        tracker.inspect("  |##################################################| 196/196 - 328.43MB/s[K");
        tracker.inspect("[I] Diffusion model weights: 1270.04 MiB --- model_runtime.cpp:504");
        assertEquals("loading", events.get(events.size() - 1).get("stage"));
        assertEquals(0, events.stream().filter(e -> "generating".equals(e.get("stage")))
                .count(), "бары загрузки весов не шаги диффузии");

        // текстовый энкодер
        tracker.inspect("[I] encode_prompt completed in 601.59 ms --- executor.cpp:249");
        assertEquals("generating", events.get(events.size() - 1).get("stage"));

        // сэмплинг: старт + два шага реального формата
        tracker.inspect("[I] sampling started: method=euler, steps=2 --- sampling.cpp:59");
        tracker.inspect("  |=========================>                        | 1/2 -   6.09s/it[K");
        tracker.inspect("  |==================================================| 2/2 -   5.21s/it[K");

        Map<String, Object> last = events.get(events.size() - 1);
        assertEquals("generating", last.get("stage"));
        assertEquals(2, ((Number) last.get("step")).intValue());
        assertEquals(8, ((Number) last.get("steps")).intValue());
        // EMA времени шага: 6.09 и 5.21 → ~5.5 с
        assertEquals(5.5, ((Number) last.get("secondsPerStep")).doubleValue(), 0.3);
        // ETA = (8-2)*5.5 + 8 ≈ 41 с
        assertEquals(41.0, ((Number) last.get("etaSec")).doubleValue(), 3.0);
        int percent = ((Number) last.get("percent")).intValue();
        assertTrue(percent > 20 && percent < 95, "процент между шагами: " + percent);

        // VAE-фаза и финал
        tracker.inspect("[I] vae_decode completed in 7.67 s --- executor.cpp:249");
        assertEquals("decoding", events.get(events.size() - 1).get("stage"));
        tracker.finalEmit();
        last = events.get(events.size() - 1);
        assertEquals("done", last.get("type"));
        assertEquals(100, last.get("percent"));
    }

    @Test
    void attachesPreviewWhenFileUpdated() throws Exception {
        Path preview = Files.createTempFile("sd-preview", ".png");
        // 2x3 красное изображение — валидный PNG для ImageIO
        var image = new java.awt.image.BufferedImage(2, 3, java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF0000);
        javax.imageio.ImageIO.write(image, "png", preview.toFile());
        long mtime = Files.getLastModifiedTime(preview).toMillis();

        List<Map<String, Object>> events = new ArrayList<>();
        SdCliEngine.StepTracker tracker = new SdCliEngine.StepTracker(
                2, 512, 512, events::add, preview);
        tracker.inspect("[I] sampling started: method=euler, steps=2");
        tracker.inspect("  |=========================>   | 1/2 -   1.50s/it[K");

        Map<String, Object> last = events.get(events.size() - 1);
        assertEquals("preview", last.get("type"), "событие шага с готовым превью становится preview");
        assertTrue(String.valueOf(last.get("dataUrl")).startsWith("data:image/jpeg;base64,"));
        // повторное событие без обновления файла — превью не дублируется
        tracker.inspect("  |==================================================| 2/2 -   1.20s/it[K");
        last = events.get(events.size() - 1);
        assertEquals("progress", last.get("type"), "файл не обновлялся — обычное событие без превью");
        assertEquals("generating", last.get("stage"));

        Files.setLastModifiedTime(preview, java.nio.file.attribute.FileTime.fromMillis(mtime + 50_000));
        tracker.inspect("  |==================================================| 2/2 -   1.20s/it[K");
        assertEquals("preview", events.get(events.size() - 1).get("type"),
                "после обновления preview.png превью снова прикладывается");
    }
}
