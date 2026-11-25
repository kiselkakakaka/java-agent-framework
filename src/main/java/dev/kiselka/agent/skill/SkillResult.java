package dev.kiselka.agent.skill;

import java.util.Map;

/**
 * Результат выполнения навыка: текст ответа плюс необязательные метаданные.
 */
public record SkillResult(String text, Map<String, Object> meta) {

    public static SkillResult plain(String text) {
        return new SkillResult(text, Map.of());
    }

    public static SkillResult of(String text, Map<String, Object> meta) {
        return new SkillResult(text, meta == null ? Map.of() : meta);
    }
}
