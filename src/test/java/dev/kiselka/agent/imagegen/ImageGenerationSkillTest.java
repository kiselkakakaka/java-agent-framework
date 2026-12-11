package dev.kiselka.agent.imagegen;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.kiselka.agent.skill.SkillContext;
import dev.kiselka.agent.skill.SkillResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Полный конвейер навыка в mock-режиме: LLM формирует промпт, движок-заглушка
 * рисует по шагам с превью, файл кладётся в выходную папку, мета несёт вложения.
 * Ровно так же (без весов) прогоняется CI и проверка чата.
 */
class ImageGenerationSkillTest {

    @TempDir
    Path tempDir;

    @Test
    void mockPipelineProducesImageAttachmentsAndEvents() throws Exception {
        Path outputDir = tempDir.resolve("GeneratedImages");
        Path modelsDir = tempDir.resolve("models");
        ImageGenProperties props = new ImageGenProperties(
                true, outputDir.toString(), modelsDir.toString(), true, 2, 45, 15, 3);

        ImageGenEvents events = new ImageGenEvents(new ObjectMapper());
        // основная модель: промпт-инженер и SVG-писатель в одном лице
        dev.kiselka.agent.llm.LlmClient fakeLlm = (messages, options) ->
                "a red fox astronaut standing on the moon, cinematic lighting, highly detailed";
        ImageGenPromptService prompts = new ImageGenPromptService(fakeLlm);
        SvgArtService svgService = new SvgArtService(fakeLlm, props);
        ImageGenerationSkill skill = new ImageGenerationSkill(props, events, prompts, svgService,
                new EngineInstaller(props, new ObjectMapper()), new SdCliEngine(), new MockImageEngine());

        SkillContext context = new SkillContext("session-test",
                "нарисуй рыжего кота-космонавта",
                Map.of("subject", "рыжий кот-космонавт", "kind", "image",
                        "style", "", "size", "512x384", "quality", "", "seed", "42"),
                List.of());
        SkillResult result = skill.execute(context);

        String text = result.text();
        assertTrue(text.contains("Картинка готова"), "итог должен сообщать об успехе:\n" + text);
        assertTrue(text.contains("a red fox astronaut"), "в ответе должен быть промпт основной модели");
        assertTrue(text.contains(outputDir.toString()), "в ответе должен быть путь к папке файлов");

        List<Map<String, Object>> attachments = attachmentsOf(result);
        assertEquals(1, attachments.size(), "ровно одна картинка в вложениях");
        Path image = Path.of(String.valueOf(attachments.get(0).get("path")));
        assertTrue(Files.isRegularFile(image), "файл картинки должен существовать: " + image);
        assertTrue(image.startsWith(outputDir), "файл должен лежать в выходной папке");
        assertEquals("image", attachments.get(0).get("type"));

        // живые события долетели до шины: шаги + превью + финал
        assertTrue(eventsHad(events, "preview"), "события превью должны публиковаться в шину");
        assertTrue(eventsHad(events, "done"), "финальное событие должно публиковаться в шину");

        // seed и параметры отражены в ответе
        assertTrue(text.contains("42"), "seed должен попасть в ответ");
        assertTrue(text.contains("512×384"), "размер должен попасть в ответ");
    }

    @Test
    void outputDirDefaultsToEnglishFolder() {
        ImageGenProperties props = new ImageGenProperties(
                true, null, null, false, 2, 45, 15, 3);
        assertTrue(props.resolveOutputDir().toString().matches(".*Pictures.KiselkaAgent"),
                "выходная папка по умолчанию — Pictures/KiselkaAgent");
        assertTrue(props.resolveModelsDir().toString().toLowerCase().contains("kiselka"),
                "папка моделей — внутри данных агента");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> attachmentsOf(SkillResult result) {
        return (List<Map<String, Object>>) result.meta().get("attachments");
    }

    private static boolean eventsHad(ImageGenEvents events, String type) {
        // шина не раскрывает backlog наружу — воспроизводим подписку через событие reset
        return ImageGenEventsPeek.of(events, type);
    }

    /** Доступ к накопленным событиям для проверки — через тот же компонент. */
    static final class ImageGenEventsPeek {
        static boolean of(ImageGenEvents events, String type) {
            var backlogField = getImageGenEventsBacklog();
            try {
                Map<String, List<Map<String, Object>>> backlog =
                        (Map<String, List<Map<String, Object>>>) backlogField.get(events);
                List<Map<String, Object>> list = backlog.get("session-test");
                return list != null && list.stream().anyMatch(e -> type.equals(String.valueOf(e.get("type"))));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        private static java.lang.reflect.Field getImageGenEventsBacklog() {
            try {
                var field = ImageGenEvents.class.getDeclaredField("backlogs");
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
