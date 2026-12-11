package dev.kiselka.agent.imagegen;

import dev.kiselka.agent.llm.ChatMessage;
import dev.kiselka.agent.llm.LlmClient;
import dev.kiselka.agent.llm.LlmOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Формирование промпта для генерации: идею пользователя превращает основная
 * модель агента в насыщенный англоязычный промпт, который понимает Z-Image
 * (текстовый энкодер — Qwen3-4B, обучен на богатых описаниях сцены).
 * При недоступности LLM идея пользователя уходит в движок как есть.
 */
@Component
public class ImageGenPromptService {

    private static final Logger log = LoggerFactory.getLogger(ImageGenPromptService.class);

    private static final String SYSTEM_PROMPT = """
            Ты — промпт-инженер модели генерации изображений Z-Image Turbo.
            Преврати идею пользователя в ОДИН насыщенный англоязычный промпт для диффузионной модели.

            Требования:
            - 40-80 слов: объект и его детали, окружение, свет, ракурс, настроение, техника/стиль.
            - Если пользователь указал стиль — точно отрази его.
            - Пиши естественно (natural language), без перечислений через запятую из тегов.
            - Только английский. Без кавычек, markdown, пояснений и переводов строки — ровно одна строка.""";

    private final LlmClient llm;

    public ImageGenPromptService(LlmClient llm) {
        this.llm = llm;
    }

    /**
     * @param subject идея пользователя (на любом языке)
     * @param style   пожелание по стилю или пустая строка
     */
    public String enrich(String subject, String style) {
        String userText = subject + (style == null || style.isBlank()
                ? ""
                : "\nСтиль: " + style);
        try {
            String raw = llm.complete(List.of(
                    ChatMessage.system(SYSTEM_PROMPT),
                    ChatMessage.user(userText)), LlmOptions.of(0.4));
            String prompt = sanitize(raw);
            if (!prompt.isEmpty()) {
                log.info("Промпт сформирован основной моделью: {}", prompt);
                return prompt;
            }
        } catch (Exception e) {
            log.warn("Основная модель недоступна, промпт = идея пользователя: {}", e.getMessage());
        }
        return fallback(subject);
    }

    private static String sanitize(String raw) {
        String line = raw == null ? "" : raw.strip()
                .replaceAll("```+\\w*", "")
                .replaceAll("[\\r\\n]+", " ")
                .replaceAll("^\"|\"$", "")
                .strip();
        if (line.startsWith("Here") || line.toLowerCase().startsWith("sure")) {
            // модель начала с пояснения — берём последнюю строку-промпт
            String[] parts = line.split("\\n|\\.");
            if (parts.length > 1) {
                line = parts[parts.length - 1].strip();
            }
        }
        return line.length() > 600 ? line.substring(0, 600) : line;
    }

    private static String fallback(String subject) {
        String base = subject == null || subject.isBlank()
                ? "a beautiful abstract composition"
                : subject.strip();
        return "a highly detailed, professional artwork of " + base
                + ", beautiful lighting, rich colors, cinematic composition, highly detailed";
    }
}
