package dev.kiselka.agent.imagegen;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * Настройки навыка «генерация изображений».
 * <p>
 * Модель НЕ скачивается при старте приложения: бинарник движка (stable-diffusion.cpp,
 * Metal на Apple Silicon) и веса Z-Image Turbo докачиваются один раз при первом
 * запуске навыка. Все пути можно переопределить переменными окружения:
 * AGENT_IMAGEGEN_OUTPUT_DIR / AGENT_IMAGEGEN_MODELS_DIR / AGENT_IMAGEGEN_MOCK.
 *
 * @param enabled                 включён ли навык целиком
 * @param outputDir               папка для готовых файлов (по умолчанию ~/Pictures/KiselkaAgent)
 * @param modelsDir               папка движка и весов (по умолчанию внутри папки данных агента)
 * @param mock                    тестовый режим: вместо реальной модели рисуется заглушка
 *                                (для CI/отладки конвейера без 6 ГБ весов)
 * @param downloadRetries         сколько раз повторить скачивание файла весов
 * @param generationTimeoutMinutes потолок на одну генерацию (процесс движка убивается)
 * @param defaultSecondsPerStep   оценка времени одного шага диффузии до первых реальных
 *                                замеров на машине (по замерам на M4 уточняется после запуска)
 * @param maxSvgAttempts          попытки LLM написать корректный SVG до сдачи
 */
@ConfigurationProperties(prefix = "agent.imagegen")
public record ImageGenProperties(
        boolean enabled,
        String outputDir,
        String modelsDir,
        boolean mock,
        int downloadRetries,
        int generationTimeoutMinutes,
        double defaultSecondsPerStep,
        int maxSvgAttempts
) {

    public ImageGenProperties {
        if (downloadRetries <= 0) {
            downloadRetries = 2;
        }
        if (generationTimeoutMinutes <= 0) {
            generationTimeoutMinutes = 45;
        }
        if (defaultSecondsPerStep <= 0) {
            defaultSecondsPerStep = 15.0;
        }
        if (maxSvgAttempts <= 0) {
            maxSvgAttempts = 3;
        }
    }

    /** Папка готовых файлов: англоязычное имя, чтобы не зависеть от локали ФС. */
    public Path resolveOutputDir() {
        return expand(outputDir, defaultOutputDir());
    }

    /** Папка движка и весов: рядом с данными агента. */
    public Path resolveModelsDir() {
        return expand(modelsDir, defaultModelsDir());
    }

    static Path expand(String configured, Path fallback) {
        if (configured == null || configured.isBlank()) {
            return fallback;
        }
        String value = configured.strip();
        if (value.startsWith("~")) {
            value = System.getProperty("user.home") + value.substring(1);
        }
        return Path.of(value);
    }

    static Path defaultOutputDir() {
        return Path.of(System.getProperty("user.home"), "Pictures", "KiselkaAgent");
    }

    static Path defaultModelsDir() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("mac")) {
            return Path.of(System.getProperty("user.home"),
                    "Library", "Application Support", "KiselkaAgent", "models");
        }
        return Path.of(System.getProperty("user.home"), ".kiselka-agent", "models");
    }
}
