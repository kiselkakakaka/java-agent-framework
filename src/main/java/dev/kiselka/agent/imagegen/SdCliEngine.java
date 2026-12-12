package dev.kiselka.agent.imagegen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Обёртка над sd-cli (stable-diffusion.cpp): собирает команду, запускает процесс
 * и в реальном времени разбирает его лог — шаги диффузии, время шага, ETA и
 * промежуточные превью (sd-cli обновляет preview.png по ходу шагов; мы отдаём
 * превью в чат, чтобы картинка «проявлялась» на глазах).
 * <p>
 * На Apple Silicon движок считает на Metal (GPU); --offload-to-cpu держит веса
 * в RAM — комплект Z-Image Turbo Q4_K влезает в 16 ГБ unified memory.
 */
@Component
public class SdCliEngine {

    private static final Logger log = LoggerFactory.getLogger(SdCliEngine.class);

    // Реальный формат лога sd-cli (проверено живым прогоном):
    //   |=========================>  | 1/2 -   6.09s/it[K          — шаг диффузии
    //   [I] sampling started: method=euler, steps=2                  — старт сэмплинга
    //   [I] encode_prompt completed in 601.59 ms                     — текстовый энкодер
    //   [I] vae_decode completed in 7.67 s                           — финальный декод
    //   [I] loading 686/1131 tensors ...  | 216/686 - 1.13GB/s[K     — загрузка весов
    private static final Pattern STEP_PAIR = Pattern.compile("(\\d+)\\s*/\\s*(\\d+)");
    private static final Pattern STEP_TIME = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*s/it|(?:(\\d+(?:\\.\\d+)?)\\s*it/s)|(\\d+(?:\\.\\d+)?)\\s*s/step");
    private static final int PREVIEW_MAX_SIDE = 640;

    public record EngineResult(Path image, long wallMs, double measuredSecondsPerStep) {
    }

    public EngineResult generate(Path cli, ModelKit kit, Path modelDir, String prompt,
                                 int width, int height, Long seed, Path workDir,
                                 int timeoutMinutes, ProgressListener progress)
            throws IOException, InterruptedException {

        Files.createDirectories(workDir);
        Path output = workDir.resolve("output.png");
        Path preview = workDir.resolve("preview.png");
        Files.deleteIfExists(output);
        Files.deleteIfExists(preview);

        ProcessBuilder pb = new ProcessBuilder(
                cli.toString(),
                "--diffusion-model", modelDir.resolve("diffusion.gguf").toString(),
                "--llm", modelDir.resolve("llm.gguf").toString(),
                "--vae", modelDir.resolve("vae.safetensors").toString(),
                "-p", prompt,
                "-W", String.valueOf(width),
                "-H", String.valueOf(height),
                "--steps", String.valueOf(kit.steps()),
                "--cfg-scale", String.valueOf(kit.cfgScale()),
                "--sampling-method", "euler",
                "--offload-to-cpu",
                // VAE-декод 1024×1024 без tiling просит ~6.6 ГБ под compute-буфер
                // (замерено: 1.66 ГБ даже на 512×512) — на 16 ГБ Mac это падение
                // Metal-аллокации на первом же декоде. Tiling режет буфер в десятки раз.
                "--vae-tiling",
                "--preview", "vae",
                "--preview-path", preview.toString(),
                "--preview-interval", "1",
                "-o", output.toString(),
                "-v");
        if (seed != null && seed > 0) {
            pb.command().add("--seed");
            pb.command().add(String.valueOf(seed));
        }
        pb.redirectErrorStream(false);
        log.info("Запуск движка: {} шагов, {}x{}, preview включён", kit.steps(), width, height);

        Process process = pb.start();
        StepTracker tracker = new StepTracker(kit.steps(), width, height, progress, preview);

        // stderr sd-cli — единственный источник диагноза при падении: пишем каждую
        // строку в лог бэкенда и держим «хвост» для сообщения об ошибке (прогресс-бары
        // при этом отбрасываем — в сообщении нужен смысл, а не полоски).
        Deque<String> stderrTail = new ArrayDeque<>();
        Object tailLock = new Object();
        Thread stderrReader = Thread.ofVirtual().name("sd-cli-stderr").unstarted(() -> {
            try (var reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    tracker.inspect(line);
                    log.debug("sd-cli: {}", line);
                    synchronized (tailLock) {
                        stderrTail.addLast(line);
                        if (stderrTail.size() > 40) {
                            stderrTail.removeFirst();
                        }
                    }
                }
            } catch (IOException ignored) {
                // процесс завершён — чтение потока на этом закончилось
            }
        });
        Thread stdoutDrainer = Thread.ofVirtual().name("sd-cli-stdout").unstarted(() -> {
            try (InputStream silent = process.getInputStream(); OutputStream sink = OutputStream.nullOutputStream()) {
                silent.transferTo(sink);
            } catch (IOException ignored) {
                // см. выше
            }
        });
        stderrReader.start();
        stdoutDrainer.start();

        long started = System.currentTimeMillis();
        boolean finished = process.waitFor(timeoutMinutes, TimeUnit.MINUTES);
        if (!finished) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw new IOException("Движок не уложился в " + timeoutMinutes + " мин — генерация прервана");
        }
        int code = process.exitValue();
        stderrReader.join(5000);
        tracker.finalEmit();
        if (code != 0 || !Files.isRegularFile(output)) {
            String reason;
            synchronized (tailLock) {
                java.util.List<String> meaningful = stderrTail.stream()
                        .map(line -> line.replaceAll("\\[K", "").trim())
                        .filter(line -> !line.isEmpty() && line.length() < 300)
                        .filter(line -> !STEP_TIME.matcher(line).find()
                                && !line.toLowerCase(Locale.ROOT).contains("gb/s"))
                        .toList();
                int from = Math.max(0, meaningful.size() - 3);
                reason = String.join(" | ", meaningful.subList(from, meaningful.size()));
            }
            log.warn("sd-cli завершился с кодом {}; последняя содержательная строка: {}", code, reason);
            throw new IOException("движок sd-cli упал (код " + code + ")"
                    + (reason.isBlank() ? "" : ": " + reason));
        }
        long wall = System.currentTimeMillis() - started;
        log.info("Генерация заняла {} мс, в среднем {} с/шаг", wall,
                String.format(Locale.ROOT, "%.1f", tracker.secondsPerStep()));
        return new EngineResult(output, wall, tracker.secondsPerStep());
    }

    /** Разбор строк лога в реальном времени: фазы, шаги, время шага, ETA. */
    static final class StepTracker {
        private final int steps;
        private final int width;
        private final int height;
        private final ProgressListener progress;
        private final Path preview;

        private int currentStep = 0;
        private String stage = "loading";
        private double emaStepSeconds = 0;
        private long lastStepAt = System.currentTimeMillis();
        private long lastPreviewMtime = 0;
        private boolean done = false;

        StepTracker(int steps, int width, int height, ProgressListener progress, Path preview) {
            this.steps = steps;
            this.width = width;
            this.height = height;
            this.progress = progress;
            this.preview = preview;
        }

        void inspect(String line) {
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains("sampling started")) {
                emit("generating", "Шаги диффузии на GPU…");
                return;
            }
            if (lower.contains("vae_decode") || (lower.contains("vae") && lower.contains("complet"))
                    || lower.contains("decod")) {
                emit("decoding", "Собираю финальную картинку (VAE)…");
                return;
            }
            if (lower.contains("encode_prompt")) {
                emit("generating", "Читаю промпт (текстовый энкодер)…");
                return;
            }
            if (lower.contains("loading") && (lower.contains("tensor") || lower.contains("weights"))) {
                emit("loading", "Загружаю веса в память…");
                return;
            }
            // строка шага: содержит s/it (или it/s) — груз-бары весов (GB/s) не проходят
            if (lower.contains("s/it") || lower.contains("it/s") || lower.contains("s/step")) {
                Matcher perIt = STEP_TIME.matcher(line);
                if (perIt.find()) {
                    String first = perIt.group(1);
                    String second = perIt.group(2);
                    double seconds;
                    if (first != null) {
                        seconds = Double.parseDouble(first);          // s/it или s/step
                    } else if (second != null) {
                        seconds = Double.parseDouble(second) <= 0     // it/s → обратная величина
                                ? 0 : 1 / Double.parseDouble(second);
                    } else {
                        seconds = Double.parseDouble(perIt.group(3)); // s/step
                    }
                    if (seconds > 0.01) {
                        emaStepSeconds = emaStepSeconds == 0
                                ? seconds
                                : emaStepSeconds * 0.6 + seconds * 0.4;
                    }
                }
                Matcher pair = STEP_PAIR.matcher(line);
                if (pair.find()) {
                    int step = Integer.parseInt(pair.group(1));
                    int total = Math.max(Integer.parseInt(pair.group(2)), steps);
                    long now = System.currentTimeMillis();
                    if (step > currentStep && currentStep > 0) {
                        double deltaSeconds = (now - lastStepAt) / 1000.0;
                        if (emaStepSeconds == 0 && deltaSeconds > 0.05) {
                            emaStepSeconds = deltaSeconds;
                        }
                    }
                    if (step > currentStep) {
                        lastStepAt = now;
                    }
                    currentStep = Math.max(step, currentStep);
                    emit("generating", "Шаг " + currentStep + " из " + total);
                }
            }
        }

        void finalEmit() {
            done = true;
            progress.accept(EngineInstaller.event("done", Map.of(
                    "stage", "done",
                    "step", currentStep,
                    "steps", steps,
                    "percent", 100,
                    "etaSec", 0,
                    "message", "Готово — сохраняю файл")));
        }

        double secondsPerStep() {
            return emaStepSeconds;
        }

        private void emit(String newStage, String message) {
            stage = newStage;
            Map<String, Object> event = EngineInstaller.event("progress", Map.of(
                    "stage", stage,
                    "step", currentStep,
                    "steps", steps,
                    "width", width,
                    "height", height,
                    "percent", percent(),
                    "etaSec", Math.round(etaSeconds()),
                    "secondsPerStep", Math.round(emaStepSeconds * 10.0) / 10.0,
                    "message", message));
            if ("generating".equals(stage) && currentStep > 0) {
                attachPreview(event);
            }
            progress.accept(event);
        }

        /** Превью «в прямом эфире»: sd-cli перезаписывает preview.png по ходу шагов. */
        private void attachPreview(Map<String, Object> event) {
            try {
                if (!Files.isRegularFile(preview)) {
                    return;
                }
                long mtime = Files.getLastModifiedTime(preview).toMillis();
                if (mtime == lastPreviewMtime) {
                    return;
                }
                lastPreviewMtime = mtime;
                BufferedImage image = ImageIO.read(preview.toFile());
                if (image == null) {
                    return; // файл ещё пишется — попробуем на следующем шаге
                }
                event.put("type", "preview");
                event.put("dataUrl", toDataUrl(image));
            } catch (Exception e) {
                log.debug("Превью пропущено: {}", e.getMessage());
            }
        }

        private int percent() {
            if (done) {
                return 100;
            }
            return switch (stage) {
                case "loading" -> 2;
                case "decoding" -> 96;
                default -> Math.min(95, 3 + currentStep * 92 / Math.max(1, steps));
            };
        }

        /** Динамический ETA: остаток шагов × сглаженное время шага + финальный декод. */
        private double etaSeconds() {
            if (done) {
                return 0;
            }
            double perStep = emaStepSeconds > 0 ? emaStepSeconds : 15.0;
            int remaining = Math.max(0, steps - currentStep);
            return remaining * perStep + 8;
        }
    }

    private static String toDataUrl(BufferedImage source) throws IOException {
        int w = source.getWidth();
        int h = source.getHeight();
        double scale = Math.min(1.0, (double) PREVIEW_MAX_SIDE / Math.max(w, h));
        BufferedImage scaled = new BufferedImage(
                Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale)),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        g.drawImage(source.getScaledInstance(scaled.getWidth(), scaled.getHeight(), Image.SCALE_FAST),
                0, 0, null);
        g.dispose();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(scaled, "jpg", bytes);
        return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
    }
}
