package dev.kiselka.agent.imagegen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Ленивая установка растрового движка: ничего не качается при старте приложения.
 * При первом запуске навыка докачиваются:
 *  1) бинарник sd-cli (stable-diffusion.cpp, Metal на Apple Silicon) — ~46 МБ,
 *     имя архива берётся из последнего релиза GitHub API по платформе;
 *  2) веса Z-Image Turbo: диффузионная модель GGUF + текстовый энкодер Qwen3-4B + VAE.
 * <p>
 * Весь процесс транслируется в события живого прогресса: сколько мегабайт идёт,
 * скорость, расчётное время докачки.
 */
@Component
public class EngineInstaller {

    private static final Logger log = LoggerFactory.getLogger(EngineInstaller.class);
    private static final String SD_CPP_RELEASE_API =
            "https://api.github.com/repos/leejet/stable-diffusion.cpp/releases/latest";

    private final ImageGenProperties props;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public EngineInstaller(ImageGenProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** Путь к sd-cli; при отсутствии скачивает и распаковывает релиз. */
    public synchronized Path ensureEngine(ProgressListener progress) throws IOException, InterruptedException {
        Path engineDir = props.resolveModelsDir().resolve("engine");
        Path cli = engineDir.resolve(isWindows() ? "sd-cli.exe" : "sd-cli");
        if (Files.isRegularFile(cli)) {
            return cli;
        }
        Files.createDirectories(engineDir);
        progress.accept(event("stage", Map.of(
                "stage", "engine",
                "message", "Скачиваю движок генерации (stable-diffusion.cpp, Metal)…")));

        String assetUrl = resolveEngineAssetUrl();
        log.info("Движок sd-cli: {}", assetUrl);
        Path zip = engineDir.resolve("sd-cli-release.zip");
        download(assetUrl, zip, null);
        unzip(zip, engineDir);
        Files.deleteIfExists(zip);
        if (!Files.isRegularFile(cli)) {
            throw new IOException("В архиве движка не найден " + cli.getFileName());
        }
        if (!isWindows()) {
            Files.setPosixFilePermissions(cli, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        return cli;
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

    // ── Платформа и релиз ────────────────────────────────────────────────────

    private String resolveEngineAssetUrl() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(SD_CPP_RELEASE_API))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "KiselkaAgent/0.3")
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("GitHub API вернул " + response.statusCode());
        }
        JsonNode release = mapper.readTree(response.body());
        String tag = release.path("tag_name").asText("master");
        String osToken = isWindows() ? "win" : "Linux-Ubuntu";
        if (!isWindows() && isMac()) {
            osToken = "macOS";
        }
        String archToken = switch (platformKey()) {
            case "mac-arm64" -> "arm64";
            case "linux-x64" -> "x86_64";
            case "win-x64" -> "x64";
            default -> throw new IOException("Платформа " + platformKey() + " не поддерживается");
        };
        boolean winCpu = platformKey().equals("win-x64");
        for (JsonNode asset : release.path("assets")) {
            String name = asset.path("name").asText();
            String lower = name.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".zip") || !lower.contains(osToken.toLowerCase())) {
                continue;
            }
            if (!lower.contains(archToken)) {
                continue;
            }
            if (lower.contains("rocm") || lower.contains("cuda") || lower.contains("vulkan")) {
                continue;
            }
            if (winCpu && !lower.contains("cpu")) {
                continue;
            }
            if (isMac() && lower.contains("26.7.3")) {
                // сборка с macOS 26 SDK: запускается и на macOS 14/15 (back-deployment)
                log.info("Выбран релиз движка {} ({})", tag, name);
            }
            return asset.path("browser_download_url").asText();
        }
        throw new IOException("В релизе " + tag + " не нашёлся архив под " + platformKey());
    }

    private void unzip(Path zip, Path targetDir) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..")) {
                    continue; // защита от zip-slip
                }
                Path out = targetDir.resolve(name).normalize();
                if (!out.startsWith(targetDir)) {
                    continue;
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(zin, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        if (!isWindows()) {
            try (var files = Files.list(targetDir)) {
                files.filter(p -> !p.toString().endsWith(".txt")).forEach(p -> {
                    try {
                        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
                    } catch (IOException ignored) {
                        // не исполняемый файл — права не важны
                    }
                });
            }
        }
    }

    private static long guessSize(ModelKit kit, String fileName) {
        return switch (fileName) {
            case "diffusion.gguf" -> kit.diffusionBytes();
            case "llm.gguf" -> kit.llmBytes();
            default -> kit.vaeBytes();
        };
    }

    private static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static String platformKey() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            return arch.contains("aarch64") ? "mac-arm64" : "mac-x64";
        }
        if (os.contains("win")) {
            return arch.contains("aarch64") ? "win-arm64" : "win-x64";
        }
        return arch.contains("aarch64") ? "linux-arm64" : "linux-x64";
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
