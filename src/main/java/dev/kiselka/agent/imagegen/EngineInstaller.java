package dev.kiselka.agent.imagegen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Ленивая установка растрового движка: ничего не качается при старте приложения.
 * При первом запуске навыка докачиваются:
 *  1) бинарник sd-cli (stable-diffusion.cpp, Metal на Apple Silicon) — ~46 МБ,
 *     версия и SHA-256 по платформам закреплены в EngineRelease;
 *  2) веса Z-Image Turbo: диффузионная модель GGUF + текстовый энкодер Qwen3-4B + VAE.
 * <p>
 * Весь процесс транслируется в события живого прогресса: сколько мегабайт идёт,
 * скорость, расчётное время докачки.
 */
@Component
public class EngineInstaller {

    private static final Logger log = LoggerFactory.getLogger(EngineInstaller.class);
    private final ImageGenProperties props;
    private final HttpClient http;

    public EngineInstaller(ImageGenProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** Проверяем архив перед каждой генерацией, в том числе при работе без сети. */
    synchronized EngineRelease.Verified ensureEngine(ProgressListener progress)
            throws IOException, InterruptedException {
        EngineRelease release = EngineRelease.current();
        Path engineDir = props.resolveModelsDir().resolve("engine");
        Files.createDirectories(engineDir);
        Path cache = engineDir.resolve(release.filename());
        if (Files.isRegularFile(cache, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try (InputStream input = Files.newInputStream(cache)) {
                return release.verify(input);
            } catch (IOException e) {
                log.warn("Не удалось проверить кэш sd-cli, загружаю заново: {}", e.getMessage());
            }
        }

        progress.accept(event("stage", Map.of(
                "stage", "engine",
                "message", "Скачиваю и проверяю движок генерации (stable-diffusion.cpp)…")));
        HttpRequest request = HttpRequest.newBuilder(URI.create(release.url()))
                .timeout(Duration.ofMinutes(5))
                .GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream input = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("Ошибка загрузки sd-cli, HTTP " + response.statusCode());
            }
            var verified = release.verify(input);
            verified.cache(cache);
            return verified;
        }
    }

    /** Каталог весов пресета: diffusion.gguf / llm.gguf / vae.safetensors. */
    public synchronized Path ensureModelFiles(ModelKit kit, ProgressListener progress)
            throws IOException, InterruptedException {
        Path dir = props.resolveModelsDir().resolve(kit.id());
        Files.createDirectories(dir);
        List<String> files = List.of("diffusion.gguf", "llm.gguf", "vae.safetensors");

        List<String> missing = new ArrayList<>();
        for (String name : files) {
            if (!Files.isRegularFile(dir.resolve(name + ".ok"))) {
                missing.add(name);
            }
        }
        if (missing.isEmpty()) {
            return dir;
        }

        double totalGb = Math.round(kit.totalDownloadBytes() / 100_000_000.0) / 10.0;
        progress.accept(event("stage", Map.of(
                "stage", "download",
                "message", "Первый запуск: докачиваю модель Z-Image Turbo (~" + totalGb + " ГБ, один раз)…")));

        long started = System.currentTimeMillis();
        DownloadCounter counter = new DownloadCounter(kit.totalDownloadBytes(), progress);
        for (String name : files) {
            if (!missing.contains(name)) {
                continue;
            }
            String url = kit.urlFor(name).orElseThrow();
            Path target = dir.resolve(name);
            counter.beginFile(name, guessSize(kit, name));
            for (int attempt = 1; attempt <= props.downloadRetries(); attempt++) {
                try {
                    download(url, target, counter);
                    Files.writeString(dir.resolve(name + ".ok"), url, StandardCharsets.UTF_8);
                    break;
                } catch (IOException e) {
                    if (attempt == props.downloadRetries()) {
                        throw new IOException("Не удалось скачать " + name + ": " + e.getMessage(), e);
                    }
                    log.warn("Повторяю скачивание {} ({}): {}", name, attempt, e.getMessage());
                    Thread.sleep(2000);
                }
            }
        }
        progress.accept(event("stage", Map.of(
                "stage", "download_done",
                "message", "Веса загружены за " + formatSeconds((System.currentTimeMillis() - started) / 1000.0))));
        return dir;
    }

    // ── Скачивание ───────────────────────────────────────────────────────────

    private void download(String url, Path target, DownloadCounter counter) throws IOException, InterruptedException {
        Path temp = target.resolveSibling(target.getFileName() + ".part");
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", "KiselkaAgent/0.3 (+https://github.com/kiselkakakaka/java-agent-framework)")
                .GET()
                .build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            try (InputStream body = response.body()) {
                body.transferTo(java.io.OutputStream.nullOutputStream());
            }
            String hint = switch (response.statusCode()) {
                case 401, 403 -> " — источник закрыт авторизацией (gated-репозиторий), обнови агент: ссылка должна быть заменена на открытую";
                case 404 -> " — файл по ссылке не найден, обнови агент";
                case 416 -> "";
                default -> "";
            };
            throw new IOException("HTTP " + response.statusCode() + hint + " на " + url);
        }
        long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1);
        if (counter != null) {
            counter.declare(declared);
        }
        try (InputStream in = response.body();
             var out = Files.newOutputStream(temp,
                     java.nio.file.StandardOpenOption.CREATE,
                     java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[256 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                if (counter != null) {
                    counter.addBytes(read);
                }
            }
        }
        Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** Счётчик общего прогресса по всем файлам пресета с троттлингом событий. */
    private static final class DownloadCounter {
        private final ProgressListener progress;
        private final long totalBytes;
        private long declaredTotal = 0;
        private long downloadedTotal = 0;
        private String currentFile = "";
        private long lastEmit = 0;

        DownloadCounter(long totalBytes, ProgressListener progress) {
            this.totalBytes = totalBytes;
            this.progress = progress;
        }

        void beginFile(String name, long declared) {
            currentFile = name;
            progress.accept(event("progress", Map.of(
                    "stage", "download",
                    "percent", percent(),
                    "file", name,
                    "message", "Скачиваю " + name + "…")));
        }

        void declare(long contentLength) {
            if (contentLength > 0) {
                declaredTotal += contentLength;
            }
        }

        synchronized void addBytes(long bytes) {
            downloadedTotal += bytes;
            long now = System.currentTimeMillis();
            if (now - lastEmit > 800) {
                lastEmit = now;
                Map<String, Object> event = event("progress", Map.of(
                        "stage", "download",
                        "percent", percent(),
                        "file", currentFile,
                        "downloadedGb", Math.round(downloadedTotal / 100_000_000.0) / 10.0,
                        "totalGb", Math.round(totalBytes / 100_000_000.0) / 10.0,
                        "message", "Скачиваю веса: " + percent() + "%"));
                progress.accept(event);
            }
        }

        int percent() {
            long denominator = declaredTotal > totalBytes ? declaredTotal : totalBytes;
            return denominator <= 0 ? 0 : (int) Math.min(99, downloadedTotal * 100 / denominator);
        }
    }

    private static long guessSize(ModelKit kit, String fileName) {
        return switch (fileName) {
            case "diffusion.gguf" -> kit.diffusionBytes();
            case "llm.gguf" -> kit.llmBytes();
            default -> kit.vaeBytes();
        };
    }

    private static String formatSeconds(double sec) {
        return sec >= 60 ? String.format("%.0f мин %.0f с", sec / 60, sec % 60) : String.format("%.0f с", sec);
    }

    /** Единый вид событий: {type, ...поля}. */
    static Map<String, Object> event(String type, Map<String, Object> fields) {
        var out = new java.util.LinkedHashMap<String, Object>(fields);
        out.putIfAbsent("type", type);
        return out;
    }
}
