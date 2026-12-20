package dev.kiselka.agent.imagegen;

import dev.kiselka.agent.skill.Skill;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillParameter;
import dev.kiselka.agent.skill.SkillResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Навык «генерация изображений»: картинка, SVG-вектор и PDF локально на машине
 * пользователя.
 * <p>
 * Как это работает:
 * <ul>
 *   <li>основная модель агента превращает идею пользователя в насыщенный
 *       англоязычный промпт (ImageGenPromptService);</li>
 *   <li>растр: промпт уходит в Z-Image Turbo (sd-cli, Metal) — в чат стримится
 *       живой прогресс: шаги диффузии, ETA, промежуточные превью;</li>
 *   <li>вектор: основная модель пишет SVG-код, сервис валидирует, рендерит
 *       превью (Batik) и собирает PDF (PDFBox);</li>
 *   <li>движок и веса докачиваются один раз при первом запуске навыка —
 *       при старте приложения ничего не скачивается;</li>
 *   <li>все файлы складываются в ~/Pictures/KiselkaAgent (английское имя папки),
 *       картинка показывается в чате, путь к исходнику прикладывается.</li>
 * </ul>
 */
@Component
public class ImageGenerationSkill implements Skill {

    private static final Logger log = LoggerFactory.getLogger(ImageGenerationSkill.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final String TIMINGS_FILE = "imagegen-timings.properties";

    private final ImageGenProperties props;
    private final ImageGenEvents events;
    private final ImageGenPromptService prompts;
    private final SvgArtService svgService;
    private final EngineInstaller installer;
    private final SdCliEngine engine;
    private final MockImageEngine mockEngine;

    public ImageGenerationSkill(ImageGenProperties props, ImageGenEvents events,
                                ImageGenPromptService prompts, SvgArtService svgService,
                                EngineInstaller installer, SdCliEngine engine,
                                MockImageEngine mockEngine) {
        this.props = props;
        this.events = events;
        this.prompts = prompts;
        this.svgService = svgService;
        this.installer = installer;
        this.engine = engine;
        this.mockEngine = mockEngine;
    }

    @Override
    public String name() {
        return "image-generation";
    }

    @Override
    public String description() {
        return "Генерация изображений на этом компьютере: картинка по описанию (фотореализм, арт, "
                + "постеры — модель Z-Image Turbo на GPU), векторная графика SVG (логотипы, иконки, "
                + "схемы) и PDF. Первый запуск докачивает модель автоматически (~7 ГБ, один раз). "
                + "Ходы: «нарисуй…», «сделай логотип… в svg», «сгенерируй картинку… в pdf»";
    }

    @Override
    public List<SkillParameter> parameters() {
        return List.of(
                SkillParameter.required("subject", "string",
                        "Что нарисовать — идея пользователя свободным текстом, без изменений",
                        "рыжий кот-космонавт на Луне"),
                SkillParameter.optional("kind", "string",
                        "Вид графики: image — растровая картинка (по умолчанию), svg — векторная "
                                + "графика, pdf — вектор + PDF-файл",
                        "image"),
                SkillParameter.optional("style", "string",
                        "Стиль изображения свободным текстом",
                        "кинематографичный реализм, вечерний свет"),
                SkillParameter.optional("size", "string",
                        "Размер картинки в пикселях WxH: 1024x1024 (по умолчанию), 1200x630, 768x1024",
                        "1024x1024"),
                SkillParameter.optional("quality", "string",
                        "Качество модели: стандарт (быстрее) или максимум (детальнее)",
                        "стандарт"),
                SkillParameter.optional("seed", "number",
                        "Seed для повторяемого результата; пусто — случайный",
                        "42"));
    }

    @Override
    public SkillResult execute(SkillContext context) {
        if (!props.enabled()) {
            return SkillResult.plain("Навык генерации изображений выключен "
                    + "(agent.imagegen.enabled=false).");
        }
        String sessionId = context.sessionId();
        events.reset(sessionId);
        Consumer<Map<String, Object>> progress = event -> events.publish(sessionId, event);

        String subject = context.arg("subject");
        if (subject.isBlank()) {
            subject = context.userMessage();
        }
        String kind = normalizeKind(context.arg("kind"));
        try {
            return "svg".equals(kind) ? generateVector(subject, context.arg("style"), progress)
                    : generateRaster(subject, context, progress);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return SkillResult.plain("Генерация прервана.");
        } catch (Exception e) {
            log.error("Генерация не удалась: {}", e.getMessage(), e);
            progress.accept(EngineInstaller.event("stage", Map.of(
                    "stage", "error", "message", "Ошибка: " + e.getMessage())));
            return SkillResult.plain("Не получилось сгенерировать изображение: " + e.getMessage()
                    + "\nЕсли это был первый запуск — проверь интернет: модель докачивается один раз.");
        }
    }

    // ── Растр: Z-Image Turbo через sd-cli ───────────────────────────────────

    private SkillResult generateRaster(String subject, SkillContext context,
                                       Consumer<Map<String, Object>> progress) throws Exception {
        progress.accept(EngineInstaller.event("stage", Map.of(
                "stage", "prompt", "message", "Формирую промпт основной моделью…")));
        String prompt = prompts.enrich(subject, context.arg("style"));

        ModelKit kit = ModelKit.byQuality(context.arg("quality"));
        int[] size = parseSize(context.arg("size"), kit.width(), kit.height());
        boolean explicitSize = context.arg("size") != null
                && context.arg("size").toLowerCase(Locale.ROOT)
                        .matches("\\d{2,5}\\s*[x×]\\s*\\d{2,5}.*");
        Long seed = parseSeed(context.arg("seed"));

        boolean freshDownload = !props.mock() && !Files.isRegularFile(
                props.resolveModelsDir().resolve(kit.id()).resolve("vae.safetensors.ok"));

        double perStep = storedSecondsPerStep(kit, size);
        progress.accept(EngineInstaller.event("stage", Map.of(
                "stage", "plan",
                "etaSec", Math.round(freshDownload ? -1 : estimateTotalSeconds(perStep, size)),
                "message", freshDownload
                        ? "План: докачка весов (~7 ГБ) + генерация"
                        : "План: " + kit.steps() + " шагов на GPU, расчётное время "
                        + humanSeconds(estimateTotalSeconds(perStep, size)))));

        Path workDir = props.resolveModelsDir().resolve("work-" + UUID.randomUUID());
        long started = System.currentTimeMillis();
        Path image = null;
        double measuredPerStep = 0;
        if (props.mock()) {
            var result = mockEngine.generate(prompt, size[0], size[1], workDir, progress::accept);
            image = result.image();
            measuredPerStep = result.measuredSecondsPerStep();
        } else {
            var archive = installer.ensureEngine(progress::accept);
            Path modelDir = installer.ensureModelFiles(kit, progress::accept);
            // Лестница разрешения: Z-Image в sd.cpp умирает на крупных картинках
            // (leejet/stable-diffusion.cpp#2304 — чем больше размер, тем раньше падает
            // граф), поэтому при compute-сбое спускаемся 1024 → 768 → 576. Проверенный
            // рабочий размер запоминаем и следующий запуск начинаем сразу с него.
            int stored = explicitSize ? 0 : storedMaxSide(kit);
            IOException lastFailure = null;
            for (int attemptSide : resolutionLadder(Math.max(size[0], size[1]), stored)) {
                int[] attempt = fitSize(size, attemptSide);
                if (attempt[0] != size[0] || attempt[1] != size[1]) {
                    progress.accept(EngineInstaller.event("stage", Map.of(
                            "stage", "plan",
                            "message", size[0] + "×" + size[1] + " не потянула память этой машины"
                                    + " — пробую " + attempt[0] + "×" + attempt[1]
                                    + " (картинка будет чуть меньше)")));
                }
                try (var installed = archive.unpack(props.resolveModelsDir())) {
                    var result = engine.generate(installed.cli(), kit, modelDir, prompt,
                            attempt[0], attempt[1], seed, workDir, props.generationTimeoutMinutes(), progress::accept);
                    image = result.image();
                    measuredPerStep = result.measuredSecondsPerStep();
                    size = attempt;
                    storeMaxSide(kit, Math.max(attempt[0], attempt[1]));
                    if (measuredPerStep > 0) {
                        storeSecondsPerStep(kit, size, measuredPerStep);
                    }
                    lastFailure = null;
                    break;
                } catch (IOException e) {
                    if (!isCapacityFailure(e.getMessage())) {
                        throw e;
                    }
                    lastFailure = e;
                    log.warn("Граф не собрался на {}×{} ({}), спускаюсь по лестнице разрешения",
                            attempt[0], attempt[1], e.getMessage());
                }
            }
            if (lastFailure != null) {
                throw lastFailure;
            }
            if (image == null) {
                throw new IOException("Не удалось подобрать рабочий размер картинки");
            }
        }

        Path finalFile = deliver(image, "image-" + stamp() + ".png");
        long wallSec = Math.round((System.currentTimeMillis() - started) / 1000.0);

        List<Map<String, Object>> attachments = List.of(Map.of(
                "type", "image",
                "path", finalFile.toString(),
                "preview", finalFile.toString()));
        String text = "🎨 Картинка готова!\n"
                + "Промпт (сформирован основной моделью): \"" + prompt + "\"\n"
                + "Файл: " + finalFile + "\n"
                + "Параметры: " + size[0] + "×" + size[1]
                + (props.mock() ? " · [тестовый режим mock]" : " · " + kit.label())
                + " · шагов " + kit.steps()
                + " · " + humanSeconds(wallSec)
                + (seed != null ? " · seed " + seed : "")
                + "\nВсе файлы навыка складываются в " + props.resolveOutputDir();
        return SkillResult.of(text, Map.of(
                "attachments", attachments,
                "prompt", prompt,
                "seed", seed == null ? "auto" : String.valueOf(seed)));
    }

    // ── Вектор: SVG/PDF через основную модель ───────────────────────────────

    private SkillResult generateVector(String subject, String style,
                                       Consumer<Map<String, Object>> progress) throws Exception {
        progress.accept(EngineInstaller.event("stage", Map.of(
                "stage", "plan",
                "etaSec", 30,
                "message", "План: векторная графика, время зависит от основной модели")));
        Path workDir = Path.of(props.resolveOutputDir().toString(),
                "svg-" + stamp() + "-" + UUID.randomUUID().toString().substring(0, 4));
        SvgArtService.SvgArtResult art = svgService.generate(subject, style, workDir, progress::accept);

        List<Map<String, Object>> attachments = List.of(
                Map.of("type", "svg", "path", art.svg().toString(), "preview", art.previewPng().toString()),
                Map.of("type", "pdf", "path", art.pdf().toString(), "preview", art.previewPng().toString()));
        String text = "✏️ Вектор готов!\n"
                + "Файлы:\n"
                + "- SVG (исходник): " + art.svg() + "\n"
                + "- PDF: " + art.pdf() + "\n"
                + "- Превью PNG: " + art.previewPng() + "\n"
                + "Вектор написан основной моделью агента, проверен и отрисован (попыток: "
                + art.attempts() + ")";
        return SkillResult.of(text, Map.of("attachments", attachments));
    }

    // ── Вспомогательное ─────────────────────────────────────────────────────

    /** Копирует результат в выходную папку с читаемым именем. */
    private Path deliver(Path produced, String fileName) throws IOException {
        Path outputDir = props.resolveOutputDir();
        Files.createDirectories(outputDir);
        Path target = outputDir.resolve(fileName);
        Files.copy(produced, target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    private String normalizeKind(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("svg") || lower.contains("вектор") || lower.contains("логотип")
                || lower.contains("logo") || lower.contains("иконк") || lower.contains("схем")
                || lower.contains("pdf")) {
            return "svg";
        }
        return "image";
    }

    private int[] parseSize(String raw, int defaultW, int defaultH) {
        int w = defaultW;
        int h = defaultH;
        if (raw != null && raw.toLowerCase(Locale.ROOT).matches("\\d{2,5}\\s*[x×]\\s*\\d{2,5}.*")) {
            String[] parts = raw.toLowerCase(Locale.ROOT).split("[x×]");
            try {
                w = Math.min(2048, Integer.parseInt(parts[0].strip()));
                h = Math.min(2048, Integer.parseInt(parts[1].strip()));
            } catch (NumberFormatException ignored) {
                // оставляем дефолт
            }
        }
        return new int[]{w, h};
    }

    private Long parseSeed(String raw) {
        try {
            return Long.parseLong(raw.strip());
        } catch (Exception e) {
            return null;
        }
    }

    // ── Лестница разрешения ─────────────────────────────────────────────────
    // Z-Image в sd.cpp падает на крупных картинках даже с запасом памяти
    // (issue leejet/stable-diffusion.cpp#2304: «чем больше размер, тем раньше
    // умирает граф»). Лечится только спуском по размеру.

    /**
     * Кандидаты длинной стороны: запрошенный размер, затем 768 и 576. Если на
     * этой машине уже есть проверенный рабочий размер меньше запрошенного —
     * начинаем с него, не тратя минуты на заведомо падающие попытки.
     */
    static int[] resolutionLadder(int requestedSide, int storedMaxSide) {
        LinkedHashSet<Integer> sides = new LinkedHashSet<>();
        int start = storedMaxSide > 0 && storedMaxSide < requestedSide ? storedMaxSide : requestedSide;
        sides.add(start);
        for (int s : new int[]{768, 576}) {
            if (s < start) {
                sides.add(s);
            }
        }
        return sides.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Пропорционально ужимает размер до длинной стороны side, выравнивая по 16. */
    static int[] fitSize(int[] size, int side) {
        double scale = (double) side / Math.max(size[0], size[1]);
        int w = (int) Math.max(320, Math.round(size[0] * scale / 16.0) * 16);
        int h = (int) Math.max(320, Math.round(size[1] * scale / 16.0) * 16);
        return new int[]{w, h};
    }

    /** Сбой памяти/графа, при котором имеет смысл попробовать меньший размер. */
    static boolean isCapacityFailure(String message) {
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return m.contains("compute failed") || m.contains("operation failed")
                || m.contains("workspace") || m.contains("capacity")
                || m.contains("failed to allocate") || m.contains("out of memory");
    }

    private int storedMaxSide(ModelKit kit) {
        try {
            return Integer.parseInt(loadTimings().getProperty(kit.id() + "-maxside", "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void storeMaxSide(ModelKit kit, int side) {
        try {
            Properties timings = loadTimings();
            timings.setProperty(kit.id() + "-maxside", String.valueOf(side));
            try (var out = Files.newOutputStream(props.resolveModelsDir().resolve(TIMINGS_FILE))) {
                timings.store(out, "метрики imagegen: тайминги шагов и рабочий размер на этой машине");
            }
        } catch (IOException e) {
            log.debug("Не сохранил рабочий размер: {}", e.getMessage());
        }
    }

    private double estimateTotalSeconds(double perStep, int[] size) {
        double perStepFactor = Math.max(1.0, (size[0] / 1024.0) * (size[1] / 1024.0));
        double effPerStep = perStep > 0 ? perStep * Math.sqrt(perStepFactor)
                : props.defaultSecondsPerStep() * Math.sqrt(perStepFactor);
        return Math.round(effPerStep * ModelKit.STANDARD.steps() + 15);
    }

    private double storedSecondsPerStep(ModelKit kit, int[] size) {
        Properties timings = loadTimings();
        String value = timings.getProperty(kit.id() + "-" + size[0] + "x" + size[1]);
        try {
            return value == null ? 0 : Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void storeSecondsPerStep(ModelKit kit, int[] size, double seconds) {
        try {
            Properties timings = loadTimings();
            timings.setProperty(kit.id() + "-" + size[0] + "x" + size[1], String.valueOf(seconds));
            try (var out = Files.newOutputStream(props.resolveModelsDir().resolve(TIMINGS_FILE))) {
                timings.store(out, "измеренное время шага диффузии (с/шаг) на этой машине");
            }
        } catch (IOException e) {
            log.debug("Не сохранил тайминги: {}", e.getMessage());
        }
    }

    private Properties loadTimings() {
        Properties timings = new Properties();
        Path file = props.resolveModelsDir().resolve(TIMINGS_FILE);
        if (Files.isRegularFile(file)) {
            try (var in = Files.newInputStream(file)) {
                timings.load(in);
            } catch (IOException ignored) {
                // без таймингов посчитаем по дефолту
            }
        }
        return timings;
    }

    private static String stamp() {
        return LocalDateTime.now().format(STAMP);
    }

    private static String humanSeconds(double sec) {
        long rounded = Math.round(sec);
        if (rounded >= 60) {
            return (rounded / 60) + " мин " + (rounded % 60) + " с";
        }
        return rounded + " с";
    }
}
